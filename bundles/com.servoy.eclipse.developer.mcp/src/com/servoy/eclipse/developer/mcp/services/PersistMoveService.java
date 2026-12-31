package com.servoy.eclipse.developer.mcp.services;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.sablo.specification.PropertyDescription;
import org.sablo.specification.WebComponentSpecProvider;
import org.sablo.specification.WebObjectSpecification;

import com.servoy.eclipse.core.IDeveloperServoyModel;
import com.servoy.eclipse.core.ServoyModelManager;
import com.servoy.eclipse.cypress.services.FormSpecGenerator;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.model.repository.DataModelManager;
import com.servoy.eclipse.model.repository.EclipseRepository;
import com.servoy.eclipse.model.repository.SolutionSerializer;
import com.servoy.eclipse.model.util.IFileAccess;
import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.eclipse.model.util.WorkspaceFileAccess;
import com.servoy.eclipse.ui.views.solutionexplorer.actions.PersistCloner;
import com.servoy.j2db.FlattenedSolution;
import com.servoy.j2db.persistence.AbstractBase;
import com.servoy.j2db.persistence.AbstractPersistFactory;
import com.servoy.j2db.persistence.ContentSpec;
import com.servoy.j2db.persistence.DummyValidator;
import com.servoy.j2db.persistence.Form;
import com.servoy.j2db.persistence.IPersist;
import com.servoy.j2db.persistence.IPersistVisitor;
import com.servoy.j2db.persistence.IRepository;
import com.servoy.j2db.persistence.ISupportName;
import com.servoy.j2db.persistence.Media;
import com.servoy.j2db.persistence.RepositoryException;
import com.servoy.j2db.persistence.ScriptMethod;
import com.servoy.j2db.persistence.ScriptVariable;
import com.servoy.j2db.persistence.Solution;
import com.servoy.j2db.persistence.WebComponent;
import com.servoy.j2db.persistence.WebCustomType;
import com.servoy.j2db.server.shared.ApplicationServerRegistry;
import com.servoy.j2db.util.Pair;
import com.servoy.j2db.util.UUID;
import com.servoy.j2db.util.Utils;

/**
 * Moves a form, relation, valuelist, scope or media to another module of the active solution (SVY-21866).
 * <p>
 * UI-free and synchronous replica of the Solution Explorer move actions in servoy-eclipse
 * ({@code com.servoy.eclipse.ui.views.solutionexplorer.actions}):
 * {@code MovePersistAction} (UUID reset + reference rewrite in every module, then file move and re-parent) for forms,
 * relations, valuelists and media, and {@code MoveScopeAction} (one atomic {@code .js} move, method UUIDs kept) for
 * scopes. A change to those actions must be mirrored here until the logic is extracted into the core.
 * </p>
 * <p>
 * Every platform touchpoint (workspace, editors, build jobs, repository, Cypress spec files) sits in a seam,
 * so plain-JUnit tests run without OSGi.
 * </p>
 */
public class PersistMoveService {
	static final int MAX_REFERRERS_PER_SOLUTION = 5;
	static final int MAX_REFERRERS_TOTAL = 20;
	static final int MAX_REPORTED_MARKERS = 50;

	public String movePersist(String persistType, String name, String solutionName, String destinationSolution) {
		if (persistType == null || persistType.isBlank())
			return "Error: persistType is required.";
		if (name == null || name.isBlank())
			return "Error: name is required.";
		if (destinationSolution == null || destinationSolution.isBlank())
			return "Error: destinationSolution is required.";
		String type = persistType.trim().toLowerCase();
		if (!List.of("form", "relation", "valuelist", "scope", "media").contains(type))
			return "Error: Unsupported persistType '" + persistType + "'. Supported: form, relation, valuelist, scope, media.";
		try {
			return doMove(type, name.trim(), destinationSolution.trim(),
					solutionName == null || solutionName.isBlank() ? null : solutionName.trim());
		} catch (RepositoryException e) {
			return "Error: " + e.getMessage();
		}
	}

	private String doMove(String type, String name, String destinationSolution, String solutionName)
			throws RepositoryException {
		ServoyArtifactCreationService targets = getArtifactCreationService();
		ServoyProject destProject = targets.resolveTargetProject(destinationSolution);
		if (solutionName != null)
			targets.resolveTargetProject(solutionName); // same validation (and messages) for the source
		ServoyProject activeProject = getServoyModel().getActiveProject();
		String dest = destProject.getProject().getName();

		MoveSource source = "scope".equals(type) ? resolveScope(name, solutionName)
				: resolvePersist(type, name, solutionName, activeProject.getEditingFlattenedSolution());
		if (source.error != null)
			return source.error;

		String src = source.project.getProject().getName();
		if (src.equals(dest))
			return "Error: " + typeLabel(type) + " '" + name + "' is already in solution '" + dest + "'.";
		String clash = checkDestinationClash(type, name, source, destProject);
		if (clash != null)
			return clash;

		Map<String, List<String>> invisible = findInvisibleReferrers(type, name, source, dest);
		if (!invisible.isEmpty())
			return invisibleCallersMessage(type, name, src, dest, invisible);

		return move(type, name, source, destProject);
	}

	/** Where the item to move lives; {@code persist} is null for a scope. */
	static final class MoveSource {
		ServoyProject project;
		IPersist persist;
		String scriptPath;
		String error;

		static MoveSource error(String message) {
			MoveSource s = new MoveSource();
			s.error = message;
			return s;
		}
	}

	/** Looks the item up in the active editing flattened solution (AGENTS.md 1c): modules included. */
	private MoveSource resolvePersist(String type, String name, String solutionName, FlattenedSolution fs) {
		IPersist persist = switch (type) {
		case "form" -> fs.getForm(name);
		case "relation" -> fs.getRelation(name);
		case "valuelist" -> fs.getValueList(name);
		default -> fs.getMedia(name);
		};
		if (persist == null)
			return MoveSource.error(notFound(type, name, solutionName));
		String owner = persist.getRootObject().getName();
		if (solutionName != null && !solutionName.equals(owner))
			return MoveSource.error(notFound(type, name, solutionName));
		ServoyProject project = getServoyModel().getServoyProject(owner);
		IPersist editingNode = project == null ? null : project.getEditingPersist(persist.getUUID());
		if (editingNode == null)
			return MoveSource.error(notFound(type, name, solutionName));
		MoveSource source = new MoveSource();
		source.project = project;
		source.persist = editingNode;
		return source;
	}

	/** A scope is a {@code <solution>/<scope>.js} file, possibly in several modules (MoveScopeAction). */
	private MoveSource resolveScope(String name, String solutionName) {
		IFileAccess files = getFileAccess();
		List<ServoyProject> hits = new ArrayList<>();
		for (ServoyProject project : getServoyModel().getModulesOfActiveProject()) {
			if (solutionName != null && !solutionName.equals(project.getProject().getName()))
				continue;
			if (project.getEditingSolution() != null && files.exists(scopePath(project, name)))
				hits.add(project);
		}
		if (hits.isEmpty())
			return MoveSource.error(notFound("scope", name, solutionName));
		if (hits.size() > 1) {
			List<String> names = new ArrayList<>();
			for (ServoyProject hit : hits)
				names.add(hit.getProject().getName());
			return MoveSource.error("Error: Scope '" + name + "' exists in more than one module (" + String.join(", ", names)
					+ "). Pass solutionName to choose one.");
		}
		MoveSource source = new MoveSource();
		source.project = hits.get(0);
		source.scriptPath = scopePath(source.project, name);
		return source;
	}

	private String checkDestinationClash(String type, String name, MoveSource source, ServoyProject destProject) {
		String dest = destProject.getProject().getName();
		if ("scope".equals(type)) {
			String target = scopePath(destProject, name);
			return getFileAccess().exists(target) ? "Error: Scope '" + name + "' already exists in solution '" + dest + "' ("
					+ target + ")." : null;
		}
		Solution destSolution = destProject.getEditingSolution();
		IPersist existing = destSolution == null ? null : switch (type) {
		case "form" -> destSolution.getForm(name);
		case "relation" -> destSolution.getRelation(name);
		case "valuelist" -> destSolution.getValueList(name);
		default -> findMedia(destSolution, name);
		};
		if (existing != null && !existing.getUUID().equals(source.persist.getUUID()))
			return "Error: A " + type + " named '" + name + "' already exists in solution '" + dest + "'.";
		return null;
	}

	/**
	 * Seam over {@link SolutionSerializer#getRelativePath}, which needs the OSGi runtime, so a plain-JUnit test
	 * can override it. Behaviour-preserving default.
	 */
	String scopePath(ServoyProject project, String scopeName) {
		return SolutionSerializer.getRelativePath(project.getEditingSolution(), false) + scopeName
				+ SolutionSerializer.JS_FILE_EXTENSION;
	}

	/** Seam over {@link SolutionSerializer#getFilePath}, with the old names. Behaviour-preserving default. */
	Pair<String, String> getFilePath(IPersist persist) {
		return SolutionSerializer.getFilePath(persist, true);
	}

	/** Seam over {@link SolutionSerializer#getScriptPaths}, with the old names. Behaviour-preserving default. */
	String[] getScriptPaths(IPersist persist) {
		return SolutionSerializer.getScriptPaths(persist, true);
	}

	private static Media findMedia(Solution solution, String name) {
		Iterator<Media> it = solution.getMedias(false);
		while (it.hasNext()) {
			Media m = it.next();
			if (name.equals(m.getName()))
				return m;
		}
		return null;
	}

	private static String notFound(String type, String name, String solutionName) {
		return solutionName == null
				? "Error: " + typeLabel(type) + " '" + name + "' not found in the active solution or its modules."
				: "Error: " + typeLabel(type) + " '" + name + "' not found in solution '" + solutionName + "'.";
	}

	static String typeLabel(String type) {
		return switch (type) {
		case "form" -> "Form";
		case "relation" -> "Relation";
		case "valuelist" -> "ValueList";
		case "scope" -> "Scope";
		default -> "Media";
		};
	}


	// -------------------------------------------------------------------------
	// Module-visibility pre-check (criterion 3): persist references only
	// -------------------------------------------------------------------------

	/**
	 * Returns, per referencing solution that does NOT have {@code dest} in its module tree, descriptions of the persists
	 * that reference the item (by UUID, or by name for relations/scopes/spec properties). Side-effect free.
	 */
	private Map<String, List<String>> findInvisibleReferrers(String type, String name, MoveSource source, String dest)
			throws RepositoryException {
		Set<String> targets = targetUuids(type, name, source);
		ContentSpec contentSpec = getContentSpec();
		Map<String, List<String>> invisible = new LinkedHashMap<>();
		Map<String, Boolean> canSee = new HashMap<>();
		for (ServoyProject project : getServoyModel().getModulesOfActiveProject()) {
			Solution solution = project.getEditingSolution();
			if (solution == null)
				continue;
			String referrer = project.getProject().getName();
			solution.acceptVisitor(o -> {
				if (targets.contains(o.getUUID().toString()))
					return IPersistVisitor.CONTINUE_TRAVERSAL; // the item itself or one of its descendants
				String property = referencingProperty(o, type, name, targets, contentSpec);
				if (property != null && !canSee.computeIfAbsent(referrer, r -> Boolean.valueOf(seesDestination(r, dest))).booleanValue())
					invisible.computeIfAbsent(referrer, r -> new ArrayList<>()).add(describe(o, property));
				return IPersistVisitor.CONTINUE_TRAVERSAL;
			});
		}
		return invisible;
	}

	private Set<String> targetUuids(String type, String name, MoveSource source) {
		Set<String> uuids = new HashSet<>();
		if ("scope".equals(type)) {
			FlattenedSolution fs = getServoyModel().getActiveProject().getEditingFlattenedSolution();
			String owner = source.project.getProject().getName();
			for (Iterator<ScriptMethod> it = fs.getScriptMethods(name, false); it.hasNext();) {
				ScriptMethod m = it.next();
				if (owner.equals(m.getRootObject().getName()))
					uuids.add(m.getUUID().toString());
			}
			for (Iterator<ScriptVariable> it = fs.getScriptVariables(name, false); it.hasNext();) {
				ScriptVariable v = it.next();
				if (owner.equals(v.getRootObject().getName()))
					uuids.add(v.getUUID().toString());
			}
		} else {
			source.persist.acceptVisitor(o -> {
				uuids.add(o.getUUID().toString());
				return IPersistVisitor.CONTINUE_TRAVERSAL;
			});
		}
		return uuids;
	}

	/** The name of the property of {@code o} that references the item, or null (same traversal as updateReferences). */
	private static String referencingProperty(IPersist o, String type, String name, Set<String> targets,
			ContentSpec contentSpec) {
		if (o instanceof WebComponent wc) {
			PropertyDescription pd = specOf(wc);
			if (pd instanceof WebObjectSpecification spec) {
				for (String handler : spec.getHandlers().keySet()) {
					if (isTarget(wc.getProperty(handler), targets))
						return handler;
				}
			}
			if (pd != null) {
				for (String key : pd.getProperties().keySet()) {
					Object value = wc.getProperty(key);
					if (isTarget(value, targets) || referencesByName(pd.getProperty(key), value, type, name))
						return key;
				}
			}
			return null;
		}
		if (o instanceof WebCustomType custom) {
			PropertyDescription pd = custom.getPropertyDescription();
			if (pd != null) {
				for (String key : pd.getProperties().keySet()) {
					if (isTarget(custom.getProperty(key), targets))
						return key;
				}
			}
			return null;
		}
		if (!(o instanceof AbstractBase base))
			return null;
		for (Iterator<ContentSpec.Element> it = contentSpec.getPropertiesForObjectType(o.getTypeID()); it.hasNext();) {
			ContentSpec.Element element = it.next();
			if (element.isMetaData() || element.isDeprecated())
				continue;
			Object value = base.getProperty(element.getName());
			if (value == null)
				continue;
			if (element.getTypeID() == IRepository.ELEMENTS && isTarget(value, targets))
				return element.getName();
			if (value instanceof String s && referencesByNameInProperty(element.getName(), s, type, name))
				return element.getName();
		}
		return null;
	}

	private static boolean isTarget(Object value, Set<String> targets) {
		if (value == null)
			return false;
		UUID uuid = Utils.getAsUUID(value, false);
		return targets.contains(uuid != null ? uuid.toString() : value.toString());
	}

	/** Spec-typed WebComponent properties that store a form/valuelist/media/relation by name. */
	private static boolean referencesByName(PropertyDescription property, Object value, String type, String name) {
		if (!(value instanceof String s) || property == null || property.getType() == null)
			return false;
		String specType = property.getType().getName();
		return switch (type) {
		case "form" -> "form".equals(specType) && s.equals(name);
		case "valuelist" -> "valuelist".equals(specType) && s.equals(name);
		case "media" -> "media".equals(specType) && s.equals(name);
		case "relation" -> ("relation".equals(specType) && s.equals(name))
				|| ("dataprovider".equals(specType) && dataProviderUsesRelation(s, name));
		case "scope" -> "dataprovider".equals(specType) && s.startsWith("scopes." + name + ".");
		default -> false;
		};
	}

	/** Legacy (non-WebComponent) persists: relationName and dataProviderID hold relation/scope names. */
	private static boolean referencesByNameInProperty(String property, String value, String type, String name) {
		if ("relation".equals(type)) {
			if ("relationName".equals(property))
				return value.equals(name) || dataProviderUsesRelation(value + ".x", name);
			return "dataProviderID".equals(property) && dataProviderUsesRelation(value, name);
		}
		return "scope".equals(type) && "dataProviderID".equals(property) && value.startsWith("scopes." + name + ".");
	}

	/** {@code rel.col} or {@code a.rel.col}: the relation is any segment but the last. */
	private static boolean dataProviderUsesRelation(String dataProvider, String relation) {
		String[] parts = dataProvider.split("\\.");
		for (int i = 0; i < parts.length - 1; i++) {
			if (parts[i].equals(relation))
				return true;
		}
		return false;
	}

	/** True when {@code dest} is in the module closure of solution {@code referrer} (which includes itself). */
	private boolean seesDestination(String referrer, String dest) {
		ServoyProject project = getServoyModel().getServoyProject(referrer);
		if (project == null)
			return false;
		for (Solution module : project.getModules()) {
			if (dest.equals(module.getName()))
				return true;
		}
		return false;
	}

	private static String describe(IPersist o, String property) {
		String what = kindOf(o) + (o instanceof ISupportName named && named.getName() != null ? " '" + named.getName() + "'"
				: "");
		Form form = o instanceof Form ? null : (Form)o.getAncestor(IRepository.FORMS);
		return what + (form != null ? " of form '" + form.getName() + "'" : "") + " (" + property + ")";
	}

	private static String kindOf(IPersist o) {
		return switch (o.getTypeID()) {
		case IRepository.SOLUTIONS -> "solution";
		case IRepository.FORMS -> "form";
		case IRepository.RELATIONS -> "relation";
		case IRepository.VALUELISTS -> "valuelist";
		default -> "element";
		};
	}

	static String invisibleCallersMessage(String type, String name, String src, String dest,
			Map<String, List<String>> invisible) {
		StringBuilder sb = new StringBuilder("Error: Cannot move ").append(type).append(" '").append(name)
				.append("' from '").append(src).append("' to '").append(dest)
				.append("': it is referenced from solutions that do not have '").append(dest)
				.append("' in their module tree: ");
		int shown = 0, total = 0;
		List<String> parts = new ArrayList<>();
		for (Map.Entry<String, List<String>> entry : invisible.entrySet()) {
			total += entry.getValue().size();
			List<String> descs = new ArrayList<>();
			for (String desc : entry.getValue()) {
				if (descs.size() < MAX_REFERRERS_PER_SOLUTION && shown < MAX_REFERRERS_TOTAL) {
					descs.add(desc);
					shown++;
				}
			}
			parts.add(entry.getKey() + (descs.isEmpty() ? "" : " (" + String.join(", ", descs) + ")"));
		}
		sb.append(String.join("; ", parts));
		if (total > shown)
			sb.append(" ... and ").append(total - shown).append(" more");
		return sb.append(". Add '").append(dest).append("' as a module of those solutions, or choose another destination.")
				.toString();
	}

	private String move(String type, String name, MoveSource source, ServoyProject destProject) {
		String src = source.project.getProject().getName();
		String dest = destProject.getProject().getName();
		List<ServoyProject> modules = List.of(getServoyModel().getModulesOfActiveProject());

		joinAutoBuild();
		Map<String, Integer> markersBefore = collectMarkers(modules);
		if (!closeOpenEditors(source.persist, source.scriptPath))
			return "Error: " + typeLabel(type) + " '" + name
					+ "' has unsaved changes in an open editor. Save or close the editor first.";

		MoveResult result = new MoveResult();
		try {
			runInWorkspace(monitor -> {
				try {
					if ("scope".equals(type))
						moveScope(name, source, destProject, result);
					else if ("media".equals(type))
						moveMedia((Media)source.persist, source.project, destProject, result);
					else
						movePersistAndFiles(source.persist, source.project, destProject, "form".equals(type), result);
				} catch (RepositoryException | java.io.IOException e) {
					throw new CoreException(new org.eclipse.core.runtime.Status(org.eclipse.core.runtime.IStatus.ERROR,
							"com.servoy.eclipse.developer.mcp", e.getMessage(), e));
				}
			});
		} catch (CoreException e) {
			ServoyLog.logError("movePersist failed", e);
			return "Error: Moving " + type + " '" + name + "' from '" + src + "' to '" + dest + "' failed: " + e.getMessage()
					+ ". The workspace may be partially changed; check solutions '" + src + "' and '" + dest + "'.";
		}

		if ("form".equals(type)) {
			try {
				result.movedFiles.addAll(moveCypressSpecFiles(name, src, dest));
			} catch (Exception e) {
				ServoyLog.logWarning("movePersist: Cypress spec files of form '" + name + "' not moved", e);
				result.cypressWarning = "Cypress spec files of form '" + name + "' were not moved: " + e.getMessage();
			}
		}

		joinAutoBuild();
		List<String[]> newMarkers = newMarkers(markersBefore, modules);
		return resultJson(type, name, src, dest, result, newMarkers);
	}

	/** What a move did, for the result. */
	static final class MoveResult {
		final List<String> movedFiles = new ArrayList<>();
		final Map<String, Integer> updatedReferences = new LinkedHashMap<>();
		String cypressWarning;
	}

	/**
	 * MovePersistAction for a form/relation/valuelist: reset the UUIDs, rewrite the references in every module, move the
	 * object and script files (plus a form's .less/.sec), then re-parent the editing node.
	 */
	private void movePersistAndFiles(IPersist editingNode, ServoyProject sourceProject, ServoyProject destProject,
			boolean isForm, MoveResult result) throws RepositoryException, java.io.IOException {
		// paths from the old names/location, before anything changes (getFilePath/getScriptPaths with useOldName)
		Pair<String, String> fileFrom = getFilePath(editingNode);
		String[] scriptsFrom = getScriptPaths(editingNode);

		Map<String, String> uuidMap = resetUUIDs(editingNode);
		updateReferences(editingNode, sourceProject, uuidMap, result);

		IFileAccess files = getFileAccess();
		String relativeFrom = sourceProject.getProject().getName() + '/';
		String relativeTo = destProject.getProject().getName() + '/';
		if (fileFrom.getLeft().startsWith(relativeFrom)) {
			String fileTo = relativeTo + fileFrom.getLeft().substring(relativeFrom.length()) + fileFrom.getRight();
			files.delete(fileTo);
			if (files.move(fileFrom.getLeft() + fileFrom.getRight(), fileTo)) {
				result.movedFiles.add(fileFrom.getLeft() + fileFrom.getRight() + " -> " + fileTo);
				if (scriptsFrom != null) {
					for (String script : scriptsFrom) {
						if (script.startsWith(relativeFrom))
							moveIfPresent(files, script, relativeTo + script.substring(relativeFrom.length()), result);
					}
				}
				if (isForm) {
					String dirTo = relativeTo + fileFrom.getLeft().substring(relativeFrom.length());
					String formName = ((Form)editingNode).getName();
					for (String ext : List.of(SolutionSerializer.FORM_LESS_FILE_EXTENSION,
							DataModelManager.SECURITY_FILE_EXTENSION_WITH_DOT)) {
						moveIfPresent(files, fileFrom.getLeft() + formName + ext, dirTo + formName + ext, result);
					}
				}
			}
		}
		editingNode.getParent().removeChild(editingNode);
		destProject.getEditingSolution().addChild(editingNode);
	}

	/**
	 * MovePersistAction.updateReferences: rewrite handler / custom-type / ELEMENTS properties holding a mapped UUID in the
	 * editing solution of every module, save each changed module (non-waiting), and the moved node when its own project
	 * did not change.
	 */
	private void updateReferences(IPersist editingNode, ServoyProject editingProject, Map<String, String> uuidMap,
			MoveResult result) throws RepositoryException {
		ContentSpec contentSpec = getContentSpec();
		boolean saveEditingNode = true;
		for (ServoyProject project : getServoyModel().getModulesOfActiveProject()) {
			Solution solution = project.getEditingSolution();
			if (solution == null)
				continue;
			int[] changed = { 0 };
			solution.acceptVisitor(o -> {
				changed[0] += rewriteReferences(o, uuidMap, contentSpec);
				return IPersistVisitor.CONTINUE_TRAVERSAL;
			});
			if (changed[0] > 0) {
				String projectName = project.getProject().getName();
				if (projectName.equals(editingProject.getProject().getName()))
					saveEditingNode = false;
				project.saveEditingSolutionNodes(new IPersist[] { solution }, true, false);
				result.updatedReferences.merge(projectName, Integer.valueOf(changed[0]), Integer::sum);
			}
		}
		if (saveEditingNode)
			editingProject.saveEditingSolutionNodes(new IPersist[] { editingNode }, true, false);
	}

	/** One persist of updateReferences; returns the number of properties rewritten. */
	private static int rewriteReferences(IPersist o, Map<String, String> uuidMap, ContentSpec contentSpec) {
		int changed = 0;
		if (o instanceof WebComponent wc) {
			PropertyDescription pd = specOf(wc);
			if (pd instanceof WebObjectSpecification spec) {
				for (String handler : spec.getHandlers().keySet()) {
					String newUUID = mapped(wc.getProperty(handler), uuidMap);
					if (newUUID != null) {
						wc.setProperty(handler, newUUID);
						changed++;
					}
				}
			}
			for (Iterator<IPersist> it = wc.getAllObjects(); it.hasNext();) {
				if (it.next() instanceof WebCustomType child && child.getPropertyDescription() != null) {
					for (String property : child.getPropertyDescription().getProperties().keySet()) {
						String newUUID = mapped(child.getProperty(property), uuidMap);
						if (newUUID != null) {
							child.setProperty(property, newUUID);
							changed++;
						}
					}
				}
			}
			return changed;
		}
		if (!(o instanceof AbstractBase base))
			return 0;
		for (Iterator<ContentSpec.Element> it = contentSpec.getPropertiesForObjectType(o.getTypeID()); it.hasNext();) {
			ContentSpec.Element element = it.next();
			if (element.isMetaData() || element.isDeprecated() || element.getTypeID() != IRepository.ELEMENTS)
				continue;
			Object value = base.getProperty(element.getName());
			String newUUID = value == null ? null : uuidMap.get(value.toString());
			if (newUUID != null) {
				base.setProperty(element.getName(), newUUID);
				changed++;
			}
		}
		return changed;
	}

	private static String mapped(Object value, Map<String, String> uuidMap) {
		UUID uuid = Utils.getAsUUID(value, false);
		return uuid == null ? null : uuidMap.get(uuid.toString());
	}

	/**
	 * The spec of a web component, looked up by its type name. WebComponent.getPropertyDescription() only exists on master,
	 * and getImplementation() (with WebObjectImpl) only on 2026.3; the provider lookup is what both do internally and is
	 * available on every branch this bundle is built against. Null while the specs are not loaded.
	 */
	private static PropertyDescription specOf(WebComponent wc) {
		String typeName = wc.getTypeName();
		if (typeName == null || !WebComponentSpecProvider.isLoaded())
			return null;
		return WebComponentSpecProvider.getSpecProviderState().getWebObjectSpecification(typeName);
	}

	/** Moves a companion only when it is still at the source and not yet at the target (existence decides). */
	private static void moveIfPresent(IFileAccess files, String from, String to, MoveResult result) throws java.io.IOException {
		if (files.exists(from) && !files.exists(to) && files.move(from, to))
			result.movedFiles.add(from + " -> " + to);
	}

	/** MovePersistAction, media branch: duplicate into the destination, rewrite references, delete the source. */
	private void moveMedia(Media editingNode, ServoyProject sourceProject, ServoyProject destProject, MoveResult result)
			throws RepositoryException {
		IPersist duplicate = duplicateMedia(editingNode, destProject);
		if (duplicate == null)
			throw new RepositoryException("Media '" + editingNode.getName() + "' could not be duplicated into '"
					+ destProject.getProject().getName() + "'.");
		// MovePersistAction saves the duplicate through the source project, with the non-waiting variant
		sourceProject.saveEditingSolutionNodes(new IPersist[] { duplicate }, true, false);
		updateReferences(editingNode, sourceProject,
				Collections.singletonMap(editingNode.getUUID().toString(), duplicate.getUUID().toString()), result);
		deleteSourceMedia(editingNode, sourceProject);
		result.movedFiles.add(sourceProject.getProject().getName() + "/medias/" + editingNode.getName() + " -> "
				+ destProject.getProject().getName() + "/medias/" + editingNode.getName());
	}

	/** MoveScopeAction: one atomic move of the .js file; method UUIDs travel in it, nothing else changes. */
	private void moveScope(String scopeName, MoveSource source, ServoyProject destProject, MoveResult result)
			throws java.io.IOException {
		String target = scopePath(destProject, scopeName);
		if (!getFileAccess().move(source.scriptPath, target))
			throw new java.io.IOException("could not move " + source.scriptPath + " to " + target);
		result.movedFiles.add(source.scriptPath + " -> " + target);
	}

	// -------------------------------------------------------------------------
	// Marker diff (criterion 4) and result
	// -------------------------------------------------------------------------

	/** ERROR/WARNING problem markers of the modules, as a multiset keyed by a solution-relative identity. */
	private Map<String, Integer> collectMarkers(List<ServoyProject> modules) {
		Map<String, Integer> keys = new HashMap<>();
		for (String[] marker : markers(modules))
			keys.merge(markerKey(marker), Integer.valueOf(1), Integer::sum);
		return keys;
	}

	/** Each marker as {solution, path, line, severity, message, type}; path is project-relative. */
	private List<String[]> markers(List<ServoyProject> modules) {
		List<String[]> result = new ArrayList<>();
		for (ServoyProject module : modules) {
			IProject project = module.getProject();
			try {
				for (IMarker m : findProblemMarkers(project)) {
					int severity = m.getAttribute(IMarker.SEVERITY, -1);
					if (severity != IMarker.SEVERITY_ERROR && severity != IMarker.SEVERITY_WARNING)
						continue;
					IResource resource = m.getResource();
					String path = resource == null ? "" : resource.getProjectRelativePath().toString();
					result.add(new String[] { project.getName(), path, String.valueOf(m.getAttribute(IMarker.LINE_NUMBER, -1)),
							severity == IMarker.SEVERITY_ERROR ? "ERROR" : "WARNING", m.getAttribute(IMarker.MESSAGE, ""),
							m.getType() });
				}
			} catch (CoreException e) {
				ServoyLog.logWarning("movePersist: markers of " + project.getName() + " not read", e);
			}
		}
		return result;
	}

	/** The solution is left out, so a marker that moved with its file to the destination is not new. */
	private static String markerKey(String[] marker) {
		return marker[5] + '|' + marker[3] + '|' + marker[4] + '|' + marker[1] + '|' + marker[2];
	}

	private List<String[]> newMarkers(Map<String, Integer> before, List<ServoyProject> modules) {
		Map<String, Integer> remaining = new HashMap<>(before);
		List<String[]> added = new ArrayList<>();
		for (String[] marker : markers(modules)) {
			String key = markerKey(marker);
			Integer count = remaining.get(key);
			if (count != null && count.intValue() > 0)
				remaining.put(key, Integer.valueOf(count.intValue() - 1));
			else
				added.add(marker);
		}
		return added;
	}

	private static String resultJson(String type, String name, String src, String dest, MoveResult result,
			List<String[]> newMarkers) {
		StringBuilder sb = new StringBuilder("{\"status\":\"ok\",\"moved\":\"").append(escapeJson(name))
				.append("\",\"persistType\":\"").append(type).append("\",\"from\":\"").append(escapeJson(src))
				.append("\",\"to\":\"").append(escapeJson(dest)).append("\",\"movedFiles\":[");
		for (int i = 0; i < result.movedFiles.size(); i++)
			sb.append(i > 0 ? "," : "").append('"').append(escapeJson(result.movedFiles.get(i))).append('"');
		sb.append("],\"updatedReferences\":[");
		int i = 0;
		for (Map.Entry<String, Integer> entry : result.updatedReferences.entrySet())
			sb.append(i++ > 0 ? "," : "").append("{\"solution\":\"").append(escapeJson(entry.getKey()))
					.append("\",\"properties\":").append(entry.getValue()).append('}');
		sb.append(']');
		if (!newMarkers.isEmpty()) {
			sb.append(",\"newMarkers\":[");
			for (int m = 0; m < Math.min(newMarkers.size(), MAX_REPORTED_MARKERS); m++) {
				String[] marker = newMarkers.get(m);
				sb.append(m > 0 ? "," : "").append("{\"solution\":\"").append(escapeJson(marker[0]))
						.append("\",\"path\":\"").append(escapeJson(marker[1])).append("\",\"line\":").append(marker[2])
						.append(",\"severity\":\"").append(marker[3]).append("\",\"message\":\"").append(escapeJson(marker[4]))
						.append("\"}");
			}
			sb.append("],\"newMarkerCount\":").append(newMarkers.size()).append(",\"warning\":\"The move introduced ")
					.append(newMarkers.size()).append(" new problem marker(s); see newMarkers.\"");
		}
		if (result.cypressWarning != null)
			sb.append(",\"cypressWarning\":\"").append(escapeJson(result.cypressWarning)).append('"');
		return sb.append('}').toString();
	}

	private static String escapeJson(String s) {
		if (s == null)
			return "";
		StringBuilder sb = new StringBuilder(s.length() + 8);
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
			case '"' -> sb.append("\\\"");
			case '\\' -> sb.append("\\\\");
			case '\n' -> sb.append("\\n");
			case '\r' -> sb.append("\\r");
			case '\t' -> sb.append("\\t");
			default -> {
				if (c < 0x20)
					sb.append(String.format("\\u%04x", Integer.valueOf(c)));
				else
					sb.append(c);
			}
			}
		}
		return sb.toString();
	}

	// -------------------------------------------------------------------------
	// Seams: every platform touchpoint, overridable in plain-JUnit tests
	// -------------------------------------------------------------------------

	/** Model lookup seam, as on the other services. */
	IDeveloperServoyModel getServoyModel() {
		return ServoyModelManager.getServoyModelManager().getServoyModel();
	}

	/** Destination resolution reuses the SVY-21842 rules; its model delegates to {@link #getServoyModel()}. */
	ServoyArtifactCreationService getArtifactCreationService() {
		return new ServoyArtifactCreationService() {
			@Override
			IDeveloperServoyModel getServoyModel() {
				return PersistMoveService.this.getServoyModel();
			}
		};
	}

	IFileAccess getFileAccess() {
		return new WorkspaceFileAccess(ResourcesPlugin.getWorkspace());
	}

	ContentSpec getContentSpec() throws RepositoryException {
		return ((EclipseRepository)ApplicationServerRegistry.get().getDeveloperRepository()).getContentSpec();
	}

	/** {@code AbstractPersistFactory.resetUUIDSRecursively}, as MovePersistAction pass 1 (SVY-17131). */
	Map<String, String> resetUUIDs(IPersist node) {
		return AbstractPersistFactory.resetUUIDSRecursively(node, (EclipseRepository)node.getRootObject().getRepository(), true);
	}

	/** {@code PersistCloner.duplicatePersist} of a media into the destination, as MovePersistAction does. */
	IPersist duplicateMedia(Media media, ServoyProject destProject) throws RepositoryException {
		// duplicatePersist is protected; intelligentClonePersist only adds form-method relinking, and save=false
		// so the caller saves with the non-waiting variant inside the runnable (SVY-20655)
		return PersistCloner.intelligentClonePersist(media, media.getName(), destProject, DummyValidator.INSTANCE, false);
	}

	/** Deletes the source media after it was duplicated (MovePersistAction.moveFiles, media branch). */
	void deleteSourceMedia(IPersist media, ServoyProject sourceProject) throws RepositoryException {
		((EclipseRepository)media.getRootObject().getRepository()).deleteObject(media);
		sourceProject.saveEditingSolutionNodes(new IPersist[] { media }, true, false);
	}

	/** Runs the move synchronously under the workspace root rule (not a RunInWorkspaceJob as the action does). */
	void runInWorkspace(IWorkspaceRunnable runnable) throws CoreException {
		IWorkspace ws = ResourcesPlugin.getWorkspace();
		ws.run(runnable, ws.getRoot(), IWorkspace.AVOID_UPDATE, null);
	}

	/**
	 * Closes the editors of the item on the SWT thread. Returns false, closing nothing, when one of them is dirty
	 * (unlike MovePersistAction, which discards unsaved changes).
	 */
	boolean closeOpenEditors(IPersist persist, String workspaceRelativeScriptPath) {
		boolean[] result = { true };
		Display.getDefault().syncExec(() -> {
			IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
			if (window == null) return;
			List<Pair<IWorkbenchPage, IEditorPart>> matches = new ArrayList<>();
			for (IWorkbenchPage page : window.getPages()) {
				for (IEditorReference ref : page.getEditorReferences()) {
					IEditorPart editor = ref.getEditor(false);
					if (editor != null && isEditorOf(editor, persist, workspaceRelativeScriptPath)) {
						if (editor.isDirty()) {
							result[0] = false;
							return;
						}
						matches.add(new Pair<>(page, editor));
					}
				}
			}
			for (Pair<IWorkbenchPage, IEditorPart> match : matches) {
				if (!match.getLeft().closeEditor(match.getRight(), false))
					ServoyLog.logInfo("movePersist: could not close editor " + match.getRight().getTitle());
			}
		});
		return result[0];
	}

	private static boolean isEditorOf(IEditorPart editor, IPersist persist, String workspaceRelativeScriptPath) {
		// same match as EditorUtil.closeEditor for a persist; a scope has no persist, so its editor is found by file
		if (persist != null && persist.equals(editor.getAdapter(IPersist.class)))
			return true;
		if (workspaceRelativeScriptPath == null || editor.getEditorInput() == null)
			return false;
		IFile file = editor.getEditorInput().getAdapter(IFile.class);
		return file != null && workspaceRelativeScriptPath.equals(file.getFullPath().makeRelative().toString());
	}

	IMarker[] findProblemMarkers(IProject project) throws CoreException {
		return project.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE);
	}

	/** Waits for the auto-build, as IdeStateService does. */
	void joinAutoBuild() {
		try {
			Job.getJobManager().join(ResourcesPlugin.FAMILY_AUTO_BUILD, null);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/** Renames the solution-prefixed Cypress spec/setup files of a moved form; returns the moves done. */
	List<String> moveCypressSpecFiles(String formName, String sourceSolution, String destSolution) throws Exception {
		List<String> moved = new ArrayList<>();
		FormSpecGenerator specGenerator = new FormSpecGenerator();
		moveSpecFile(specGenerator.findExistingSetupFile(formName, sourceSolution), FormSpecGenerator.SPEC_SETUP_EXTENSIONS,
				sourceSolution, destSolution, formName, moved);
		moveSpecFile(specGenerator.findExistingSpecFile(formName, sourceSolution), FormSpecGenerator.SPEC_CY_EXTENSIONS,
				sourceSolution, destSolution, formName, moved);
		return moved;
	}

	/** Renames {@code <source>.<form><ext>} to {@code <dest>.<form><ext>} in the same folder, as PersistRenameService does. */
	private static void moveSpecFile(java.nio.file.Path oldFile, List<String> extensions, String sourceSolution,
			String destSolution, String formName, List<String> moved) throws java.io.IOException {
		if (oldFile == null || oldFile.getParent() == null || !java.nio.file.Files.exists(oldFile))
			return;
		String oldName = oldFile.getFileName().toString();
		for (String extension : extensions) {
			// unprefixed legacy spec files (<form><ext>) are left alone
			if (oldName.equals(sourceSolution + "." + formName + extension)) {
				java.nio.file.Path newFile = oldFile.getParent().resolve(destSolution + "." + formName + extension);
				if (!java.nio.file.Files.exists(newFile)) {
					java.nio.file.Files.move(oldFile, newFile);
					moved.add(oldFile + " -> " + newFile);
				}
				return;
			}
		}
	}
}
