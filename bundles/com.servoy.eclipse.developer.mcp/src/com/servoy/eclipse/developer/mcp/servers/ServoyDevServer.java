/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 2026 Servoy BV

 This program is free software; you can redistribute it and/or modify it under
 the terms of the GNU Affero General Public License as published by the Free
 Software Foundation; either version 3 of the License, or (at your option) any
 later version.

 This program is distributed in the hope that it will be useful, but WITHOUT
 ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License along
 with this program; if not, see http://www.gnu.org/licenses or write to the Free
 Software Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
*/
package com.servoy.eclipse.developer.mcp.servers;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.core.resources.ICommand;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.swt.widgets.Display;

import com.servoy.base.persistence.IBaseColumn;
import com.servoy.eclipse.core.IDeveloperServoyModel;
import com.servoy.eclipse.core.ServoyModelManager;
import com.servoy.eclipse.core.util.EclipseDatabaseUtils;
import com.servoy.eclipse.developer.mcp.annotations.McpServer;
import com.servoy.eclipse.developer.mcp.annotations.Tool;
import com.servoy.eclipse.developer.mcp.annotations.ToolParam;
import com.servoy.eclipse.developer.mcp.dto.DocumentationItem;
import com.servoy.eclipse.developer.mcp.dto.IdentifierContext;
import com.servoy.eclipse.developer.mcp.services.CodeContextService;
import com.servoy.eclipse.developer.mcp.services.DocumentationValidatorService;
import com.servoy.eclipse.developer.mcp.services.FilePathResolver;
import com.servoy.eclipse.developer.mcp.services.FormatValidatorService;
import com.servoy.eclipse.developer.mcp.services.GitService;
import com.servoy.eclipse.developer.mcp.services.JsCodeValidatorService;
import com.servoy.eclipse.developer.mcp.services.MenuService;
import com.servoy.eclipse.developer.mcp.services.PersistDuplicateService;
import com.servoy.eclipse.developer.mcp.services.PersistMoveService;
import com.servoy.eclipse.developer.mcp.services.PersistRenameService;
import com.servoy.eclipse.developer.mcp.services.ScriptContextService;
import com.servoy.eclipse.developer.mcp.services.ServoyArtifactCreationService;
import com.servoy.eclipse.developer.mcp.services.ServoyDocumentationService;
import com.servoy.eclipse.developer.mcp.services.ServoyScriptResolver;
import com.servoy.eclipse.developer.mcp.services.ServoySolutionService;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.model.repository.DataModelManager;
import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.eclipse.ui.preferences.PrimaryKeyType;
import com.servoy.eclipse.ui.views.solutionexplorer.actions.CreateMediaWebAppManifest;
import com.servoy.j2db.persistence.Column;
import com.servoy.j2db.persistence.ColumnInfo;
import com.servoy.j2db.persistence.Form;
import com.servoy.j2db.persistence.IPersist;
import com.servoy.j2db.persistence.IRepository;
import com.servoy.j2db.persistence.IServerInternal;
import com.servoy.j2db.persistence.ITable;
import com.servoy.j2db.persistence.IValidateName;
import com.servoy.j2db.persistence.Media;
import com.servoy.j2db.persistence.RepositoryException;
import com.servoy.j2db.persistence.ScriptNameValidator;
import com.servoy.j2db.persistence.Solution;
import com.servoy.j2db.persistence.SolutionMetaData;
import com.servoy.j2db.persistence.TableChangeHandler;
import com.servoy.j2db.persistence.ValidatorSearchContext;
import com.servoy.j2db.query.ColumnType;
import com.servoy.j2db.server.ngclient.less.resources.ThemeResourceLoader;
import com.servoy.j2db.server.shared.ApplicationServerRegistry;
import com.servoy.j2db.util.DatabaseUtils;
import com.servoy.j2db.util.UUID;
import com.servoy.j2db.util.Utils;
import com.servoy.j2db.util.xmlxport.ColumnInfoDef;
import com.servoy.j2db.util.xmlxport.TableDef;

/**
 * MCP server for Servoy Developer tools (stub for future development).
 */
@Creatable
@McpServer(name = "servoy-dev")
public class ServoyDevServer {
	private static final String[] NG_PACKAGES = { "12grid", "bootstrapcomponents", "fontawesome", "servoyextra" };

	private static final long ACTIVATE_SETTLE_MS = 5000;

	private final ScriptContextService scriptContextService;
	private final ServoyScriptResolver scriptResolver;
	private final FilePathResolver filePathResolver;
	private final ServoyDocumentationService docService;
	private final CodeContextService codeContextService;
	private final DocumentationValidatorService docValidator;
	private final JsCodeValidatorService jsCodeValidator;
	private final ServoySolutionService solutionService;
	private final ServoyArtifactCreationService artifactService;
	private final FormatValidatorService formatValidatorService;
	private final MenuService menuService;
	private final GitService gitService;

	public ServoyDevServer() {
		this(new ScriptContextService(), new ServoyScriptResolver(), new FilePathResolver(), new ServoyDocumentationService(), new CodeContextService(), new DocumentationValidatorService(), new JsCodeValidatorService(), new ServoySolutionService(), new ServoyArtifactCreationService(), new FormatValidatorService(), new MenuService(), new GitService(), new PersistRenameService(), new PersistDuplicateService(), new PersistMoveService());
	}

	/**
	 * Testing constructor: all the collaborators are supplied, so a plain-JUnit test replaces the ones it needs with mocks
	 * (the other ones are real objects, see ServoyDevServerBuilder in the tests).
	 */
	ServoyDevServer(ScriptContextService scriptContextService,
		ServoyScriptResolver scriptResolver,
		FilePathResolver filePathResolver,
		ServoyDocumentationService docService,
		CodeContextService codeContextService,
		DocumentationValidatorService docValidator,
		JsCodeValidatorService jsCodeValidator,
		ServoySolutionService solutionService,
		ServoyArtifactCreationService artifactService,
		FormatValidatorService formatValidatorService,
		MenuService menuService,
		GitService gitService,
		PersistRenameService persistRenameService,
		PersistDuplicateService persistDuplicateService,
		PersistMoveService persistMoveService) {
		this.scriptContextService = scriptContextService;
		this.scriptResolver = scriptResolver;
		this.filePathResolver = filePathResolver;
		this.docService = docService;
		this.codeContextService = codeContextService;
		this.docValidator = docValidator;
		this.jsCodeValidator = jsCodeValidator;
		this.solutionService = solutionService;
		this.artifactService = artifactService;
		this.formatValidatorService = formatValidatorService;
		this.menuService = menuService;
		this.gitService = gitService;
		this.persistRenameService = persistRenameService;
		this.persistDuplicateService = persistDuplicateService;
		this.persistMoveService = persistMoveService;
	}

	/**
	 * Seam over the active Servoy developer model. Every tool body reaches the model through
	 * this method instead of the static {@code ServoyModelManager.getServoyModelManager().getServoyModel()},
	 * so a plain-JUnit test can subclass this server and override it to return a Mockito-mocked
	 * {@link IDeveloperServoyModel} - driving the model-side tool branches (createRelation,
	 * createValueList, security and menu model walks, ...) without a running workbench. The
	 * default implementation is behaviour-preserving (it returns the real active model), so the
	 * integration tests and runtime are unaffected.
	 */
	IDeveloperServoyModel getServoyModel() {
		return ServoyModelManager.getServoyModelManager().getServoyModel();
	}

	/**
	 * Seam over the application server registry's server manager. The database tool bodies
	 * (createTable/addColumn database path, createServer, listTables, getTableInfo, executeSQL,
	 * syncDbiWithDatabase) and the relation server lookups reach it through this method instead
	 * of the static {@code ApplicationServerRegistry.get().getServerManager()}, so a plain-JUnit
	 * test can override it with a Mockito-mocked {@code IServerManagerInternal} (whose
	 * {@code getServer(...)} returns a mocked {@code IServerInternal}) and drive those branches
	 * without a running application server. Behaviour-preserving default.
	 */
	com.servoy.j2db.persistence.IServerManagerInternal getServerManager() {
		return ApplicationServerRegistry.get().getServerManager();
	}

	com.servoy.eclipse.model.repository.EclipseRepository getRepository() {
		return (com.servoy.eclipse.model.repository.EclipseRepository) ApplicationServerRegistry.get()
				.getDeveloperRepository();
	}

	IWorkspace getWorkspace() {
		return ResourcesPlugin.getWorkspace();
	}

	/**
	 * Seam over {@link CreateMediaWebAppManifest#createManifest(String)}, so a plain-JUnit test can
	 * override it instead of mocking the static method. Behaviour-preserving default.
	 */
	byte[] createWebAppManifest(String solutionName) {
		return CreateMediaWebAppManifest.createManifest(solutionName);
	}

	/**
	 * Seam over {@link CreateMediaWebAppManifest#getIcon()}, which reads the icon through the UI bundle
	 * activator (null without OSGi), so a plain-JUnit test can override it. Behaviour-preserving default.
	 */
	byte[] getWebAppIcon() throws IOException {
		return CreateMediaWebAppManifest.getIcon();
	}

	/**
	 * Seam over the artifact creation service used by createForm, createRelation and createValueList, so a
	 * plain-JUnit test can override it with a Mockito-mocked service. Behaviour-preserving default (SVY-21842).
	 */
	ServoyArtifactCreationService getArtifactService() {
		return artifactService;
	}

	@Tool(name = "ping", description = "Returns a simple pong response to verify the servoy-dev endpoint is alive.", type = "object")
	public String ping() {
		return "pong";
	}

	// -------------------------------------------------------------------------
	// Step 1: Create Eclipse projects + non-Servoy files
	// -------------------------------------------------------------------------

	private void createEclipseProjects(String solutionName, int solutionType) throws Exception {
		// Resolve resources project - same logic as NewSolutionWizard:
		// 1. Use active resources project if available
		// 2. Find existing project named "resources"
		// 3. Create a new one with name "resources" (or "resources1", "resources2",
		// ...)
		IDeveloperServoyModel model = getServoyModel();
		IProject resourcesProject = resolveOrCreateResourcesProject(model);

		getWorkspace().run((IWorkspaceRunnable) monitor -> {

			if (!resourcesProject.isOpen())
				resourcesProject.open(monitor);

			// Solution project - natures + builders only, no Servoy structural files
			IProject sol = getWorkspace().getRoot().getProject(solutionName);
			if (!sol.exists()) {
				IProjectDescription d = getWorkspace().newProjectDescription(solutionName);
				d.setNatureIds(new String[] { "com.servoy.eclipse.core.ServoyProject",
						"org.eclipse.dltk.javascript.core.nature" });
				ICommand sc = d.newCommand();
				sc.setBuilderName("org.eclipse.dltk.core.scriptbuilder");
				ICommand sb = d.newCommand();
				sb.setBuilderName("com.servoy.eclipse.core.servoyBuilder");
				d.setBuildSpec(new ICommand[] { sc, sb });
				d.setReferencedProjects(new IProject[] { resourcesProject });
				sol.create(d, monitor);
			}
			if (!sol.isOpen())
				sol.open(monitor);

			// .buildpath - not a Servoy structural file, safe to write directly
			writeTextFile(sol, ".buildpath",
					"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + "<buildpath>\n"
							+ "\t<buildpathentry excluding=\".stp/|medias/\" kind=\"src\" path=\"\"/>\n"
							+ "</buildpath>\n",
					monitor);

			// ng_web_packages/
			IFolder ngFolder = sol.getFolder("ng_web_packages");
			if (!ngFolder.exists())
				ngFolder.create(true, true, monitor);
			// like the New Solution wizard, modules get no default web packages (SVY-21842)
			if (shouldCopyNgPackages(solutionType))
				copyNgPackages(ngFolder, monitor);

		}, new NullProgressMonitor());

		// Pump SWT events for 1s to let workspace jobs settle
		pumpEvents(1000);
	}

	private IProject resolveOrCreateResourcesProject(IDeveloperServoyModel model) throws Exception {
		// 1. Use active resources project
		com.servoy.eclipse.model.nature.ServoyResourcesProject activeRes = model.getActiveResourcesProject();
		if (activeRes != null)
			return activeRes.getProject();

		// 2. Find any existing resources project
		com.servoy.eclipse.model.nature.ServoyResourcesProject[] allRes = model.getResourceProjects();
		if (allRes != null && allRes.length > 0) {
			// prefer one named "resources"
			for (com.servoy.eclipse.model.nature.ServoyResourcesProject r : allRes) {
				if ("resources".equals(r.getProject().getName()))
					return r.getProject();
			}
			return allRes[0].getProject();
		}

		// 3. Create a new resources project
		String resName = "resources";
		int counter = 1;
		while (getWorkspace().getRoot().getProject(resName).exists()) {
			resName = "resources" + counter++;
		}
		final String finalResName = resName;
		IProject[] created = new IProject[1];
		getWorkspace().run((IWorkspaceRunnable) monitor -> {
			IProject res = getWorkspace().getRoot().getProject(finalResName);
			IProjectDescription d = getWorkspace().newProjectDescription(finalResName);
			res.create(d, monitor);
			res.open(monitor);
			IProjectDescription d2 = res.getDescription();
			d2.setNatureIds(new String[] { "com.servoy.eclipse.core.ServoyResources" });
			res.setDescription(d2, monitor);
			created[0] = res;
		}, new NullProgressMonitor());
		return created[0];
	}

	// -------------------------------------------------------------------------
	// Step 2: Activate solution (shared implementation)
	// -------------------------------------------------------------------------

	private String doActivateSolution(String solutionName, boolean refreshAndWait) throws InterruptedException {
		IDeveloperServoyModel model = getServoyModel();

		if (refreshAndWait) {
			model.refreshServoyProjects();
			pumpEvents(1000);
		}

		ServoyProject project = model.getServoyProject(solutionName);
		if (project == null) {
			return "Error: Solution '" + solutionName + "' not found in the workspace.";
		}

		ServoyProject activeProject = model.getActiveProject();
		if (activeProject != null && activeProject.getProject().getName().equals(solutionName)) {
			return "Solution '" + solutionName + "' is already the active solution.";
		}

		String previousName = activeProject != null ? activeProject.getProject().getName() : "(none)";

		model.setActiveProject(project, true);

		if (refreshAndWait) {
			long activateEnd = System.currentTimeMillis() + ACTIVATE_SETTLE_MS;
			Display display = Display.getDefault();
			if (display != null && display.getThread() == Thread.currentThread()) {
				while (System.currentTimeMillis() < activateEnd && model.getActiveProject() == null)
					display.readAndDispatch();
			} else {
				while (System.currentTimeMillis() < activateEnd && model.getActiveProject() == null)
					Thread.sleep(200);
			}
		}

		return "Solution '" + solutionName + "' activated successfully. Previous active solution: " + previousName
				+ ".";
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	private void pumpEvents(long ms) throws InterruptedException {
		Display display = Display.getDefault();
		long end = System.currentTimeMillis() + ms;
		if (display != null && display.getThread() == Thread.currentThread()) {
			while (System.currentTimeMillis() < end)
				display.readAndDispatch();
		} else {
			Thread.sleep(ms);
		}
	}

	/**
	 * Copies the default NG web packages into the new solution's ng_web_packages folder. Seam so a
	 * plain-JUnit test can observe whether it is invoked without touching the ui Activator state on disk.
	 */
	void copyNgPackages(IFolder ngFolder, org.eclipse.core.runtime.IProgressMonitor monitor)
			throws CoreException {
		// Read directly from wizardpackages/ on disk - the source of truth populated at
		// Servoy Developer startup.
		File wizardPackagesDir = new File(com.servoy.eclipse.ui.Activator.getDefault().getStateLocation().toFile(),
				"wizardpackages");

		if (!wizardPackagesDir.exists()) {
			ServoyLog.logWarning("createEclipseProjects: wizardpackages folder not found at " + wizardPackagesDir, null);
			return;
		}

		for (String name : NG_PACKAGES) {
			File packageFile = null;
			for (File f : wizardPackagesDir.listFiles()) {
				if (f.isFile() && f.getName().startsWith(name + "_")) {
					packageFile = f;
					break;
				}
			}

			if (packageFile == null) {
				ServoyLog.logWarning("createEclipseProjects: package not found in wizardpackages: " + name, null);
				continue;
			}

			IFile destFile = ngFolder.getFile(name + ".zip");
			if (!destFile.exists()) {
				try (InputStream is = new FileInputStream(packageFile)) {
					destFile.create(is, true, monitor);
				} catch (IOException e) {
					ServoyLog.logError("createEclipseProjects: failed to copy " + name + ".zip", e);
				}
			}
		}
	}

	private void writeTextFile(IProject project, String relativePath, String content,
			org.eclipse.core.runtime.IProgressMonitor monitor) throws CoreException {
		IFile file = project.getFile(relativePath);
		byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
		if (file.exists()) {
			file.setContents(new ByteArrayInputStream(bytes), true, false, monitor);
		} else {
			file.create(new ByteArrayInputStream(bytes), true, monitor);
		}
	}

	// -------------------------------------------------------------------------
	// syncDbiWithDatabase tool
	// -------------------------------------------------------------------------

	@Tool(name = "syncDbiWithDatabase", description = "Synchronizes the database schema of ONE table with its .dbi file definition. tableName is required: pass the one table whose .dbi changed; only that table is touched, no other table, .dbi file or column is changed. Creates the table if only the .dbi exists, and adds columns that are in the .dbi but missing in the DB. It never drops data by default: DB columns that are not in the .dbi (columnsNotInDbi) and real column type conflicts (typeConflicts) are only reported, and are removed/re-created only when allowDrop=true (data in those columns is lost). dryRun=true reports what would change without changing anything. allTables=true (instead of tableName) is a report-only scan of the whole server: it never changes anything and cannot be combined with allowDrop. If the call times out the operation may still be running. Returns: JSON text, also as structuredContent (the same object).", type = "object")
	public String syncDbiWithDatabase(
			@ToolParam(name = "serverName", description = "Name of the database server to synchronize.", required = true) String serverName,
			@ToolParam(name = "tableName", description = "The one table to sync. Required unless allTables=true.", required = false) String tableName,
			@ToolParam(name = "allTables", description = "When true (instead of tableName) scans the whole server and only reports what would change (always a dry run). Default false.", required = false, type = "boolean") Boolean allTables,
			@ToolParam(name = "dryRun", description = "When true, reports what would change and changes nothing. Default false.", required = false, type = "boolean") Boolean dryRun,
			@ToolParam(name = "allowDrop", description = "When true, DB columns not in the .dbi are dropped and columns with a real type conflict are dropped and re-created (data loss). Only allowed with tableName. Default false.", required = false, type = "boolean") Boolean allowDrop) {
		if (serverName == null || serverName.isBlank()) {
			return "{\"errors\":[\"serverName is required\"]}";
		}
		String filterTableName = (tableName != null && !tableName.isBlank()) ? tableName : null;
		boolean scanAll = Boolean.TRUE.equals(allTables);
		boolean drop = Boolean.TRUE.equals(allowDrop);
		if (filterTableName == null && !scanAll) {
			return "{\"errors\":[\"tableName is required. Pass the one table whose .dbi changed. A server-wide scan needs allTables=true and is report-only.\"]}";
		}
		if (filterTableName != null && scanAll) {
			return "{\"errors\":[\"Pass either tableName or allTables=true, not both.\"]}";
		}
		if (scanAll && drop) {
			return "{\"errors\":[\"allowDrop is only allowed for a single table (tableName).\"]}";
		}
		if (scanAll && Boolean.FALSE.equals(dryRun)) {
			return "{\"errors\":[\"allTables=true is report-only; dryRun=false is not allowed. Sync each table separately with tableName.\"]}";
		}
		boolean dry = scanAll || Boolean.TRUE.equals(dryRun);

		IServerInternal server = (IServerInternal) getServerManager()
				.getServer(serverName, false, false);
		if (server == null) {
			return "{\"errors\":[\"Server not found: " + escapeJson(serverName) + "\"]}";
		}

		DataModelManager dmm = getServoyModel().getDataModelManager();
		if (dmm == null) {
			return "{\"errors\":[\"DataModelManager not available\"]}";
		}

		SyncResult result = new SyncResult();
		try {
			IFolder serverInfoFolder = dmm.getServerInformationFolder(server.getName());
			Collection<String> existingTables = server.getTableAndViewNames(true);
			if (scanAll) {
				List<String> names = new ArrayList<>();
				if (serverInfoFolder != null && serverInfoFolder.exists()) {
					for (IResource member : serverInfoFolder.members()) {
						String fileName = member.getName();
						if (member.getType() == IResource.FILE && fileName.endsWith(DataModelManager.COLUMN_INFO_FILE_EXTENSION_WITH_DOT)) {
							names.add(fileName.substring(0, fileName.length() - DataModelManager.COLUMN_INFO_FILE_EXTENSION_WITH_DOT.length()));
						}
					}
				}
				for (String name : existingTables) {
					if (!names.contains(name))
						names.add(name);
				}
				for (String name : names) {
					syncOneTable(server, dmm, serverInfoFolder, existingTables, name, true, false, result);
				}
			} else {
				syncOneTable(server, dmm, serverInfoFolder, existingTables, filterTableName, dry, drop, result);
			}
		} catch (Exception e) {
			result.errors.add("Unexpected error: " + e.getMessage());
			ServoyLog.logError("syncDbiWithDatabase failed", e);
		}

		if (!drop && (!result.columnsNotInDbi.isEmpty() || !result.typeConflicts.isEmpty())) {
			result.notes.add(
					"Columns were reported, not changed. Re-run with allowDrop=true for this table only if losing the column data is intended.");
		}

		StringBuilder sb = new StringBuilder();
		sb.append("{\"serverName\":\"").append(escapeJson(serverName)).append("\"");
		sb.append(",\"tableName\":").append(filterTableName == null ? "null" : "\"" + escapeJson(filterTableName) + "\"");
		sb.append(",\"dryRun\":").append(dry);
		sb.append(",\"allowDrop\":").append(drop);
		sb.append(",\"tablesCreated\":").append(toJsonArray(result.tablesCreated));
		sb.append(",\"orphanTables\":").append(toJsonArray(result.orphanTables));
		sb.append(",\"tablesModified\":").append(toJsonModifiedArray(result.tablesModified));
		sb.append(",\"plannedChanges\":").append(toJsonPlannedArray(result.plannedChanges));
		sb.append(",\"columnsNotInDbi\":").append(toJsonObjectArray(result.columnsNotInDbi,
				new String[] { "table", "column", "dbType" }));
		sb.append(",\"typeConflicts\":").append(toJsonObjectArray(result.typeConflicts,
				new String[] { "table", "column", "dbType", "dbiType" }));
		sb.append(",\"notes\":").append(toJsonArray(result.notes));
		sb.append(",\"errors\":").append(toJsonArray(result.errors));
		sb.append("}");
		return sb.toString();
	}

	/** Collected output of one syncDbiWithDatabase call. */
	private static final class SyncResult {
		final List<String> tablesCreated = new ArrayList<>();
		final List<String> orphanTables = new ArrayList<>();
		final List<Map<String, Object>> tablesModified = new ArrayList<>();
		final List<Map<String, Object>> plannedChanges = new ArrayList<>();
		final List<String[]> columnsNotInDbi = new ArrayList<>();
		final List<String[]> typeConflicts = new ArrayList<>();
		final List<String> notes = new ArrayList<>();
		final List<String> errors = new ArrayList<>();
	}

	/**
	 * Plans (and when not dryRun, applies) the sync of exactly one table. Never touches any other table.
	 */
	private void syncOneTable(IServerInternal server, DataModelManager dmm, IFolder serverInfoFolder,
			Collection<String> existingTables, String tName, boolean dryRun, boolean allowDrop, SyncResult result) {
		try {
			boolean inDb = existingTables.contains(tName);
			IFile dbiFile = inDb
					? (serverInfoFolder != null ? serverInfoFolder
							.getFile(tName + DataModelManager.COLUMN_INFO_FILE_EXTENSION_WITH_DOT) : null)
					: dmm.getDBIFile(server.getName(), tName);
			boolean hasDbi = dbiFile != null && dbiFile.exists();

			if (!hasDbi) {
				if (inDb) {
					result.orphanTables.add(tName);
				} else {
					result.errors.add("Table not found in the database and no .dbi file exists: " + tName);
				}
				return;
			}
			if (!inDb && (tName.startsWith(DataModelManager.TEMP_UPPERCASE_PREFIX) || !tName.equals(tName.toLowerCase()))) {
				return;
			}

			String dbiContent;
			try (InputStream is = dbiFile.getContents()) {
				dbiContent = Utils.getTXTFileContent(is, Charset.forName("UTF8"));
			}
			if (dbiContent == null || dbiContent.isBlank())
				return;

			TableDef tableDef = inDb ? DatabaseUtils.deserializeTableInfo(dbiContent) : null;
			ITable table = inDb ? server.getTable(tName) : null;
			if (inDb && (tableDef == null || table == null))
				return;

			DbiSyncPlanner.TableSyncPlan plan = DbiSyncPlanner.planTableSync(table, tableDef);

			for (Column c : plan.columnsNotInDbi) {
				result.columnsNotInDbi.add(new String[] { tName, c.getName(), String.valueOf(c.getColumnType()) });
			}
			for (DbiSyncPlanner.TypeConflict tc : plan.typeConflicts) {
				result.typeConflicts.add(
						new String[] { tName, tc.dbColumn().getName(), String.valueOf(tc.dbColumn().getColumnType()), String.valueOf(tc.dbiDef().columnType) });
			}

			if (dryRun) {
				if (plan.hasAdditiveChanges()) {
					Map<String, Object> planned = new HashMap<>();
					planned.put("name", tName);
					planned.put("createTable", plan.createTable);
					List<String> toAdd = new ArrayList<>();
					for (ColumnInfoDef cid : plan.columnsToAdd)
						toAdd.add(cid.name);
					planned.put("columnsToAdd", toAdd);
					result.plannedChanges.add(planned);
				}
				return;
			}

			if (plan.createTable) {
				dmm.setWritesEnabled(false);
				try {
					EclipseDatabaseUtils.createNewTableFromColumnInfo(server, tName, dbiContent,
							EclipseDatabaseUtils.UPDATE_NOW, false);
					result.tablesCreated.add(tName);
				} finally {
					dmm.setWritesEnabled(true);
				}
				TableChangeHandler.getInstance().fireTablesAdded(server, new String[] { tName });
				return;
			}

			boolean willChange = !plan.columnsToAdd.isEmpty() || (allowDrop && (!plan.columnsNotInDbi.isEmpty() || !plan.typeConflicts.isEmpty()));
			if (!willChange)
				return; // in sync (or only reported): no DDL, no suppression, no reload

			Map<String, Object> tableInfo = applyPlan(server, dmm, table, plan, allowDrop, result.errors);
			if (tableInfo != null) {
				result.tablesModified.add(tableInfo);
			}
		} catch (Exception e) {
			result.errors.add("Failed to sync '" + tName + "': " + e.getMessage());
			ServoyLog.logWarning("syncDbiWithDatabase: failed to sync " + tName, e);
		}
	}

	@SuppressWarnings("restriction")
	private Map<String, Object> applyPlan(IServerInternal server, DataModelManager dmm, ITable table,
			DbiSyncPlanner.TableSyncPlan plan, boolean allowDrop, List<String> errors) {
		List<String> columnsAdded = new ArrayList<>();
		List<String> columnsRemoved = new ArrayList<>();
		List<String> columnsUpdated = new ArrayList<>();
		IValidateName validator = createLenientValidator();

		dmm.setWritesEnabled(false);
		try {
			for (ColumnInfoDef cid : plan.columnsToAdd) {
				if (createColumnFromDef(server, table, validator, cid))
					columnsAdded.add(cid.name);
			}
			if (allowDrop) {
				for (DbiSyncPlanner.TypeConflict tc : plan.typeConflicts) {
					table.removeColumn(tc.dbColumn());
					if (createColumnFromDef(server, table, validator, tc.dbiDef()))
						columnsUpdated.add(tc.dbiDef().name);
				}
				for (Column c : plan.columnsNotInDbi) {
					table.removeColumn(c);
					columnsRemoved.add(c.getName());
				}
			}

			if (!columnsAdded.isEmpty() || !columnsRemoved.isEmpty() || !columnsUpdated.isEmpty()) {
				server.syncTableObjWithDB(table, false, true);
				dmm.loadAllColumnInfo(table);

				Map<String, Object> result = new HashMap<>();
				result.put("name", table.getName());
				result.put("columnsAdded", columnsAdded);
				result.put("columnsRemoved", columnsRemoved);
				result.put("columnsUpdated", columnsUpdated);
				return result;
			}
		} catch (Exception e) {
			errors.add("Error syncing columns for '" + table.getName() + "': " + e.getMessage());
			ServoyLog.logWarning("syncDbiWithDatabase: applyPlan failed for " + table.getName(), e);
		} finally {
			dmm.setWritesEnabled(true);
		}
		return null;
	}

	private boolean createColumnFromDef(IServerInternal server, ITable table, IValidateName validator,
			ColumnInfoDef cid) throws Exception {
		Column newCol = table.createNewColumn(validator, cid.name, cid.columnType);
		if (newCol == null)
			return false;
		if ((cid.flags & IBaseColumn.PK_COLUMN) != 0)
			newCol.setDatabasePK(true);
		newCol.setFlags(cid.flags);
		newCol.setAllowNull(cid.allowNull);
		int seqType = cid.autoEnterSubType;
		if (seqType > 0 && !server.supportsSequenceType(seqType, null)) {
			seqType = ColumnInfo.SERVOY_SEQUENCE;
		}
		newCol.setSequenceType(seqType);
		return true;
	}

	@SuppressWarnings("unchecked")
	private String toJsonPlannedArray(List<Map<String, Object>> list) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < list.size(); i++) {
			if (i > 0)
				sb.append(",");
			Map<String, Object> entry = list.get(i);
			sb.append("{\"name\":\"").append(escapeJson((String) entry.get("name"))).append("\"");
			sb.append(",\"createTable\":").append(entry.get("createTable"));
			sb.append(",\"columnsToAdd\":").append(toJsonArray((List<String>) entry.get("columnsToAdd")));
			sb.append("}");
		}
		sb.append("]");
		return sb.toString();
	}

	private String toJsonObjectArray(List<String[]> list, String[] keys) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < list.size(); i++) {
			if (i > 0)
				sb.append(",");
			sb.append("{");
			for (int k = 0; k < keys.length; k++) {
				if (k > 0)
					sb.append(",");
				sb.append("\"").append(keys[k]).append("\":\"").append(escapeJson(list.get(i)[k])).append("\"");
			}
			sb.append("}");
		}
		sb.append("]");
		return sb.toString();
	}

	private IValidateName createLenientValidator() {
		return new IValidateName() {
			@Override
			public void checkName(String nameToCheck, UUID skip_element_uuid, ValidatorSearchContext searchContext,
					boolean sqlRelated) throws RepositoryException {
				try {
					new ScriptNameValidator().checkName(nameToCheck, skip_element_uuid, searchContext, sqlRelated);
				} catch (RepositoryException e) {
					ServoyLog.logWarning(
							"syncDbiWithDatabase: name validation warning for '" + nameToCheck + "': " + e.getMessage(),
							null);
				}
			}
		};
	}

	String toJsonArray(List<String> list) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < list.size(); i++) {
			if (i > 0)
				sb.append(",");
			sb.append("\"").append(escapeJson(list.get(i))).append("\"");
		}
		sb.append("]");
		return sb.toString();
	}

	@SuppressWarnings("unchecked")
	private String toJsonModifiedArray(List<Map<String, Object>> list) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < list.size(); i++) {
			if (i > 0)
				sb.append(",");
			Map<String, Object> entry = list.get(i);
			sb.append("{\"name\":\"").append(escapeJson((String) entry.get("name"))).append("\"");
			sb.append(",\"columnsAdded\":").append(toJsonArray((List<String>) entry.get("columnsAdded")));
			sb.append(",\"columnsRemoved\":").append(toJsonArray((List<String>) entry.get("columnsRemoved")));
			sb.append(",\"columnsUpdated\":").append(toJsonArray((List<String>) entry.get("columnsUpdated")));
			sb.append("}");
		}
		sb.append("]");
		return sb.toString();
	}

	String escapeJson(String s) {
		if (s == null)
			return "";
		return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t",
				"\\t");
	}

	// -------------------------------------------------------------------------
	// getTarget / setTarget MCP tools
	// -------------------------------------------------------------------------

	@Tool(name = "getTarget", description = "Returns the currently active Servoy solution (target) in the Developer IDE. "
			+ "Also lists all available solutions in the workspace. Returns: text, also as structuredContent {activeSolution,availableSolutions:[name]} (activeSolution null when none).", type = "object")
	public Object getTarget() {
		IDeveloperServoyModel model = getServoyModel();
		ServoyProject activeProject = model.getActiveProject();

		StringBuilder sb = new StringBuilder();
		if (activeProject != null) {
			sb.append("Active solution: ").append(activeProject.getProject().getName()).append("\n");
		} else {
			sb.append("No active solution.\n");
		}

		ServoyProject[] allProjects = model.getServoyProjects();
		java.util.List<String> available = new java.util.ArrayList<>();
		if (allProjects != null && allProjects.length > 0) {
			sb.append("\nAvailable solutions:\n");
			for (ServoyProject p : allProjects) {
				sb.append("- ").append(p.getProject().getName()).append("\n");
				available.add(p.getProject().getName());
			}
		}

		return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(sb.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("activeSolution",
				activeProject != null ? activeProject.getProject().getName() : null, "availableSolutions", available));
	}

	@Tool(name = "setTarget", description = "Sets the active Servoy solution (target) in the Developer IDE. "
			+ "Equivalent to activateSolution - loads the solution and its modules, and triggers a workspace build.", type = "object")
	public String setTarget(
			@ToolParam(name = "solutionName", description = "The name of the solution to activate", required = true) String solutionName) {
		return activateSolution(solutionName);
	}

	// -------------------------------------------------------------------------
	// activateSolution MCP tool
	// -------------------------------------------------------------------------

	@Tool(name = "activateSolution", description = "Activates a Servoy solution as the active solution in the Developer IDE. "
			+ "This loads the solution and its modules, and triggers a workspace build.", type = "object")
	public String activateSolution(
			@ToolParam(name = "solutionName", description = "The name of the solution to activate", required = true) String solutionName) {
		try {
			return doActivateSolution(solutionName, false);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return "Error: activation interrupted.";
		}
	}

	// -------------------------------------------------------------------------
	// resolveIdentifierType MCP tool
	// -------------------------------------------------------------------------

	@Tool(name = "resolveIdentifierType", description = "Resolves the type of an identifier in a Servoy JavaScript file. "
			+ "Uses DLTK type inference to determine the Servoy type: foundset, JSForm, application, databaseManager, "
			+ "plugins.*, RuntimeWebComponent<name>, WebService<name>, or user-defined function. "
			+ "Returns type name, source (local variable / Servoy API / method declaration), parameters for functions, "
			+ "and JSDoc @type annotation if available. "
			+ "Accepts a form name, scope name, or project-relative path.", type = "object")
	public String resolveIdentifierType(
			@ToolParam(name = "identifier", description = "Identifier name to resolve (e.g. 'foundset', 'databaseManager', 'myVar')", required = true) String identifier,
			@ToolParam(name = "name", description = "Form name, scope name, or project-relative path (e.g. 'customers', 'utils', 'forms/customers.js')", required = true) String name,
			@ToolParam(name = "moduleName", description = "Module/project name to search in. If omitted, searches in the active solution.", required = false) String moduleName) {
		IFile file = scriptResolver.resolveScript(name, moduleName);
		if (file == null)
			return scriptResolver.buildNotFoundMessage(name, moduleName);

		return scriptContextService.resolveIdentifierType(identifier, file);
	}

	// -------------------------------------------------------------------------
	// SVY-21179: renameFile MCP tool
	// -------------------------------------------------------------------------

	private final PersistRenameService persistRenameService;

	@Tool(name = "renameFile",
			description = "Renames a Servoy artifact (form, relation, valuelist, scope, media, "
					+ "menu, menuitem, or solution) or any raw workspace file. "
					+ "Automatically detects the artifact type \u2014 no need to specify it. "
					+ "oldName may be a simple artifact name ('myForm'), "
					+ "a workspace-relative path ('mySolution/forms/myForm.frm'), "
					+ "a solution-relative path ('forms/myForm'), "
					+ "or an absolute filesystem path inside the workspace. "
					+ "For forms, also renames associated .spec.cy.js/.spec.cy.ts and .spec.js/.spec.ts test files if present. "
					+ "newName must be a bare name (no path separators). Renames in-place \u2014 never moves.",
			type = "object")
	public String renameFile(
			@ToolParam(name = "oldName", description = "Current name or path of the artifact or file to rename.", required = true) String oldName,
			@ToolParam(name = "newName", description = "Desired new name (bare name only, no path separators).", required = true) String newName)
	{
		return persistRenameService.renameByName(oldName, newName);
	}

	// -------------------------------------------------------------------------
	// SVY-21138: duplicatePersist MCP tool
	// -------------------------------------------------------------------------

	private final PersistDuplicateService persistDuplicateService;

	@Tool(name = "duplicatePersist", description = "Duplicates a Servoy persist (form, relation, valuelist, or media) "
			+ "creating a copy with a new name. Optionally places the copy in a different solution/module. "
			+ "For forms, also copies associated .less and .sec files and relinks event handlers.", type = "object")
	public String duplicatePersist(
			@ToolParam(name = "persistType", description = "Type of persist to duplicate: 'form', 'relation', 'valuelist', 'media'.", required = true) String persistType,
			@ToolParam(name = "name", description = "Name of the existing persist to duplicate.", required = true) String name,
			@ToolParam(name = "newName", description = "Name for the duplicated persist. If omitted, defaults to '<name>_copy' (or '<name>_copy2', etc. if that exists).", required = false) String newName,
			@ToolParam(name = "solutionName", description = "Solution containing the source persist. If omitted, uses the active solution.", required = false) String solutionName,
			@ToolParam(name = "destinationSolution", description = "Target solution for the duplicate. If omitted, uses the same solution as the source.", required = false) String destinationSolution) {
		return persistDuplicateService.duplicatePersist(persistType, name, newName, solutionName, destinationSolution);
	}

	// -------------------------------------------------------------------------
	// SVY-21866: movePersist MCP tool
	// -------------------------------------------------------------------------

	private final PersistMoveService persistMoveService;

	@Tool(name = "movePersist", description = "Moves a form, relation, valuelist, scope or media to another module of the active solution, "
			+ "the way the Solution Explorer's Move actions do: references to it in every module are kept working "
			+ "(forms/relations/valuelists/media get new UUIDs and every reference is rewritten; a scope's .js file is moved atomically, "
			+ "so its method UUIDs and form event bindings stay valid). A form's .less/.sec files and its Cypress spec files move with it. "
			+ "Refuses the move when a solution that references the item does not have the destination in its module tree, and names those solutions. "
			+ "Waits for the build and reports problem markers that are new after the move. Never use moveResource or file writes to move these objects.", type = "object")
	public String movePersist(
			@ToolParam(name = "persistType", description = "Type to move: 'form', 'relation', 'valuelist', 'scope' or 'media'.", required = true) String persistType,
			@ToolParam(name = "name", description = "Name of the form, relation, valuelist, scope (e.g. 'pricing') or media (e.g. 'logo.png').", required = true) String name,
			@ToolParam(name = "solutionName", description = "Solution that currently holds the item. Optional; needed only when a scope name exists in more than one module.", required = false) String solutionName,
			@ToolParam(name = "destinationSolution", description = "Solution to move it to: the active solution or one of its modules.", required = true) String destinationSolution) {
		return persistMoveService.movePersist(persistType, name, solutionName, destinationSolution);
	}

	// -------------------------------------------------------------------------
	// SVY-21083: createSolution MCP tool - creates a new Servoy solution like the
	// wizard
	// -------------------------------------------------------------------------

	@Tool(name = "createSolution", description = "Creates a new Servoy solution or module in the workspace, similar to the New Solution wizard. "
			+ "Creates the Eclipse project with Servoy natures, a resources project reference, "
			+ "and activates a main solution ('ng_client'/'service') unless activate=false. A module or import hook is added to its parent and is never activated, "
			+ "and the active solution does not change (only with no active solution at all is a new module activated, as in the New Solution wizard). "
			+ "Default NG web packages are copied for every type except 'module'/'ng_module'. The default theme (.less, variants) and web app manifest are added only to a main 'ng_client' solution; "
			+ "modules, services and hooks get none of them (so attaching a module to a parent does not duplicate media). "
			+ "When creating a module, use addToSolution to attach it to a parent solution. "
			+ "Unlike createTestSolution, this creates a clean empty solution without test forms or scopes.", type = "object")
	public String createSolution(
			@ToolParam(name = "solutionName", description = "Name of the solution to create (e.g. 'my_app', 'customer_portal')", required = true) String solutionName,
			@ToolParam(name = "solutionType", description = "Solution type: 'ng_client' (default), 'ng_module', 'service', 'pre_import_hook', 'post_import_hook', 'module'. Maps to SolutionMetaData constants.", required = false) String solutionType,
			@ToolParam(name = "activate", description = "Whether to activate the new solution after creation. Only applies to 'ng_client' and 'service'. Modules ('module', 'ng_module') and import hooks are never activated when there is an active solution: they are added to the parent solution (addToSolution, default the active solution) and load with it. Only when there is no active solution and no addToSolution is the new module activated (as the New Solution wizard does). Default: true.", required = false) String activate,
			@ToolParam(name = "addDefaultTheme", description = "Whether to add the default theme (.less, solution_properties.less, variants.json) and the web app manifest/icon. Only applies when solutionType is 'ng_client'; ignored (nothing added) for 'ng_module', 'module', 'service' and the import hooks, as in the New Solution wizard. Default: true.", required = false) String addDefaultTheme,
			@ToolParam(name = "addToSolution", description = "Parent solution to add this module or import hook to (default: the active solution). The active solution is never changed, even if this parent is not the active solution.", required = false) String addToSolution) {
		if (solutionName == null || solutionName.isBlank()) {
			return "Error: solutionName is required.";
		}

		boolean doActivate = Optional.ofNullable(activate).map(Boolean::parseBoolean).orElse(true);
		boolean doAddTheme = Optional.ofNullable(addDefaultTheme).map(Boolean::parseBoolean).orElse(true);
		int type = parseSolutionType(solutionType);

		boolean moduleLike = isModuleLike(type);

		try {
			IProject existing = getWorkspace().getRoot().getProject(solutionName);
			if (existing.exists()) {
				if (moduleLike) {
					// decided on the requested type: a module (or import hook) is never activated (SVY-21842)
					return "Solution '" + solutionName + "' already exists. Not activated: a module (or import hook) is never activated; it loads with the active solution ("
							+ activeSolutionName() + ").";
				}
				if (doActivate) {
					doActivateSolution(solutionName, true);
					return "Solution '" + solutionName + "' already exists. Activated.";
				}
				return "Solution '" + solutionName + "' already exists.";
			}

			createEclipseProjects(solutionName, type);
			createSolutionArtifacts(solutionName, type, doAddTheme);

			String gitResult = null;
			try {
				gitResult = gitService.initRepository(solutionName);
			} catch (Exception gitEx) {
				ServoyLog.logError("Git init after createSolution failed", gitEx);
			}

			if (moduleLike) {
				return createModuleResult(solutionName, type, activate, doActivate, addToSolution, gitResult);
			}

			StringBuilder result = new StringBuilder();

			String parentSolution = addToSolution;
			boolean isModule = (type == SolutionMetaData.MODULE || type == SolutionMetaData.NG_MODULE);
			if (isModule && (parentSolution == null || parentSolution.isBlank())) {
				ServoyProject activeProject = getServoyModel()
						.getActiveProject();
				if (activeProject != null) {
					parentSolution = activeProject.getProject().getName();
				}
			}

			if (parentSolution != null && !parentSolution.isBlank()) {
				String addModuleResult = addModuleToSolution(solutionName, parentSolution);
				result.append(addModuleResult).append("\n");
			}

			if (doActivate) {
				doActivateSolution(parentSolution != null && !parentSolution.isBlank() ? parentSolution : solutionName,
						true);
				result.insert(0, "Created and activated solution '" + solutionName + "' (type: "
						+ getSolutionTypeName(type) + "). ");
			} else {
				result.insert(0, "Created solution '" + solutionName + "' (type: " + getSolutionTypeName(type)
						+ ", not activated). ");
			}
			if (gitResult != null) {
				result.append(" ").append(gitResult);
			}
			return result.toString().trim();
		} catch (Exception e) {
			ServoyLog.logError("createSolution failed", e);
			return "Error creating solution: " + e.getMessage();
		}
	}

	/**
	 * Adds a just-created module or import hook to its parent and builds the result text. Never changes the
	 * active solution; only with no active solution and no addToSolution is the new module activated, like the
	 * New Solution wizard does (SVY-21842).
	 */
	private String createModuleResult(String solutionName, int type, String activate, boolean doActivate,
			String addToSolution, String gitResult) throws InterruptedException {
		String typeName = getSolutionTypeName(type);
		ServoyProject activeBefore = getServoyModel().getActiveProject();
		String parentSolution = addToSolution != null && !addToSolution.isBlank() ? addToSolution.trim()
				: (activeBefore != null ? activeBefore.getProject().getName() : null);

		StringBuilder result = new StringBuilder();
		if (parentSolution == null) {
			// no active solution and no addToSolution: activate it like the wizard does, unless activate=false
			if (doActivate) {
				String activation = doActivateSolution(solutionName, true);
				if (activation != null && activation.startsWith("Error")) {
					result.append("Created module '").append(solutionName).append("' (type: ").append(typeName)
							.append("); there was no active solution, but activating it failed:\n").append(activation);
				} else {
					result.append("Created and activated module '").append(solutionName).append("' (type: ").append(typeName)
							.append("); there was no active solution, so it was activated like the New Solution wizard does.");
				}
			} else {
				result.append("Created module '").append(solutionName).append("' (type: ").append(typeName)
						.append("); not added to any solution and not activated (no active solution).");
			}
		} else {
			String addModuleResult = addModuleToSolution(solutionName, parentSolution);
			boolean added = addModuleResult != null && !addModuleResult.startsWith("Warning:");
			// read the active solution after adding, so the text reflects the real state
			ServoyProject activeAfter = getServoyModel().getActiveProject();
			String activeName = activeAfter != null ? activeAfter.getProject().getName() : "(none)";
			if (added) {
				result.append("Created module '").append(solutionName).append("' (type: ").append(typeName)
						.append(") and added it to solution '").append(parentSolution).append("'");
				if (activeAfter != null && parentSolution.equals(activeName)) {
					result.append("; active solution unchanged (").append(activeName).append(").");
				} else {
					result.append(", which is not the active solution; active solution unchanged (").append(activeName)
							.append("). The module loads only when '").append(parentSolution)
							.append("' is (part of) the active solution.");
				}
				if (addModuleResult.contains("already in")) {
					result.append("\n").append(addModuleResult);
				}
			} else {
				result.append("Created module '").append(solutionName).append("' (type: ").append(typeName)
						.append("); active solution unchanged (").append(activeName).append(").");
				result.append("\n").append(addModuleResult);
			}
			if (activeAfter != null && activate != null && Boolean.parseBoolean(activate)) {
				result.append(
						"\nNote: 'activate' is ignored for modules and import hooks; they are never activated while a solution is active.");
			}
		}
		if (gitResult != null) {
			result.append(" ").append(gitResult);
		}
		return result.toString().trim();
	}

	/** The name of the active solution, or "(none)". */
	private String activeSolutionName() {
		ServoyProject activeProject = getServoyModel().getActiveProject();
		return activeProject != null ? activeProject.getProject().getName() : "(none)";
	}

	private String addModuleToSolution(String moduleName, String parentSolutionName) {
		try {
			IDeveloperServoyModel model = getServoyModel();
			model.refreshServoyProjects();
			ServoyProject parentProject = model.getServoyProject(parentSolutionName);
			if (parentProject == null) {
				return "Warning: Parent solution '" + parentSolutionName + "' not found. Module created but not added.";
			}

			Solution parentSolution = parentProject.getEditingSolution();
			if (parentSolution == null) {
				return "Warning: Cannot get editing solution for '" + parentSolutionName
						+ "'. Module created but not added.";
			}

			String existingModules = parentSolution.getModulesNames();
			if (existingModules != null && !existingModules.isBlank()) {
				for (String existing : existingModules.split(",")) {
					if (existing.trim().equals(moduleName)) {
						return "Module '" + moduleName + "' already in '" + parentSolutionName + "' modules list.";
					}
				}
				parentSolution.setModulesNames(existingModules + "," + moduleName);
			} else {
				parentSolution.setModulesNames(moduleName);
			}

			com.servoy.eclipse.model.repository.EclipseRepository repository = getRepository();
			parentProject.saveEditingSolutionNodes(new IPersist[] { parentSolution }, true);
			repository.updateRootObject(parentSolution);

			return "Added module '" + moduleName + "' to solution '" + parentSolutionName + "'.";
		} catch (Exception e) {
			ServoyLog.logError("addModuleToSolution failed", e);
			return "Warning: Failed to add module to solution: " + e.getMessage();
		}
	}

	/** Mirrors GenerateSolutionWizardPage.shouldAddDefaultTheme()/shouldAddDefaultWAM() (SVY-21898). */
	static boolean shouldAddDefaultTheme(int solutionType, boolean requested) {
		return requested && solutionType == SolutionMetaData.NG_CLIENT_ONLY;
	}

	/**
	 * Whether a solution type is added to a parent solution instead of being activated. Mirrors
	 * NewSolutionWizard.shouldAddAsModule() without its active-solution part (SVY-21842).
	 */
	static boolean isModuleLike(int solutionType) {
		return solutionType == SolutionMetaData.MODULE || solutionType == SolutionMetaData.NG_MODULE
				|| solutionType == SolutionMetaData.PRE_IMPORT_HOOK || solutionType == SolutionMetaData.POST_IMPORT_HOOK;
	}

	/**
	 * Whether the default NG web packages are copied into a new solution. Mirrors NewSolutionWizard (line 390):
	 * only 'module' and 'ng_module' get none; import hooks, services and ng_client do (SVY-21842).
	 */
	static boolean shouldCopyNgPackages(int solutionType) {
		return solutionType != SolutionMetaData.MODULE && solutionType != SolutionMetaData.NG_MODULE;
	}

	private void createSolutionArtifacts(String solutionName, int solutionType, boolean addDefaultTheme)
			throws RepositoryException {
		com.servoy.eclipse.model.repository.EclipseRepository repository = getRepository();

		Solution solution = (Solution) repository.createNewRootObject(solutionName, IRepository.SOLUTIONS);
		solution.setSolutionType(solutionType);
		solution.setVersion("1.0");
		repository.updateRootObject(solution);

		// theme + manifest only for the main ng_client solution, like the wizard (SVY-21898)
		if (shouldAddDefaultTheme(solutionType, addDefaultTheme)) {
			IDeveloperServoyModel model = getServoyModel();
			model.refreshServoyProjects();
			ServoyProject servoyProject = model.getServoyProject(solutionName);
			if (servoyProject != null) {
				Solution editingSolution = servoyProject.getEditingSolution();
				if (editingSolution != null) {
					ScriptNameValidator scriptValidator = new ScriptNameValidator();

					Media solutionLess = editingSolution.createNewMedia(scriptValidator, solutionName + ".less");
					solutionLess.setMimeType("text/css");
					solutionLess.setPermMediaData(ThemeResourceLoader.getDefaultSolutionLess());

					Media solutionPropsLess = editingSolution.createNewMedia(scriptValidator,
							ThemeResourceLoader.SOLUTION_PROPERTIES_LESS);
					solutionPropsLess.setMimeType("text/css");
					solutionPropsLess.setPermMediaData(ThemeResourceLoader.getCustomProperties());

					Media variantsJson = editingSolution.createNewMedia(scriptValidator,
							ThemeResourceLoader.VARIANTS_JSON);
					variantsJson.setMimeType("application/json");
					variantsJson.setPermMediaData(ThemeResourceLoader.getVariantsFile());

					try {
						Media manifestJson = editingSolution.createNewMedia(scriptValidator,
								CreateMediaWebAppManifest.FILE_NAME);
						manifestJson.setMimeType("application/json");
						manifestJson.setPermMediaData(createWebAppManifest(solutionName));

						Media webappIcon = editingSolution.createNewMedia(scriptValidator,
								CreateMediaWebAppManifest.ICON_NAME);
						webappIcon.setMimeType("image/png");
						webappIcon.setPermMediaData(getWebAppIcon());
					} catch (IOException e) {
						ServoyLog.logWarning("createSolution: could not create manifest/icon", e);
					}

					editingSolution.setStyleSheetID(solutionLess.getUUID().toString());
					servoyProject.saveEditingSolutionNodes(new IPersist[] { editingSolution }, true);
					repository.updateRootObject(editingSolution);
				}
			}
		}
	}

	int parseSolutionType(String solutionType) {
		if (solutionType == null || solutionType.isBlank())
			return SolutionMetaData.NG_CLIENT_ONLY;
		switch (solutionType.toLowerCase().trim()) {
		case "ng_client":
		case "ng_client_only":
			return SolutionMetaData.NG_CLIENT_ONLY;
		case "ng_module":
			return SolutionMetaData.NG_MODULE;
		case "service":
			return SolutionMetaData.SERVICE;
		case "pre_import_hook":
		case "pre-import hook module":
			return SolutionMetaData.PRE_IMPORT_HOOK;
		case "post_import_hook":
		case "post-import hook module":
			return SolutionMetaData.POST_IMPORT_HOOK;
		case "module":
			return SolutionMetaData.MODULE;
		default:
			return SolutionMetaData.NG_CLIENT_ONLY;
		}
	}

	String getSolutionTypeName(int type) {
		switch (type) {
		case SolutionMetaData.MODULE:
			return "module";
		case SolutionMetaData.NG_MODULE:
			return "ng_module";
		case SolutionMetaData.NG_CLIENT_ONLY:
			return "ng_client";
		case SolutionMetaData.SERVICE:
			return "service";
		case SolutionMetaData.PRE_IMPORT_HOOK:
			return "pre_import_hook";
		case SolutionMetaData.POST_IMPORT_HOOK:
			return "post_import_hook";
		default:
			return "ng_client";
		}
	}

	// -------------------------------------------------------------------------
	// Documentation MCP tools (Faza 1a/1b/1c)
	// -------------------------------------------------------------------------

	private static final int MEMBERS_THRESHOLD = 50;

	@Tool(name = "getDocumentationForTypeMember", description = "Returns full documentation for one specific method or property of a Servoy API type - description, all parameters, return type, and overloads. "
			+ "Works without any file or editor context.", type = "object")
	public String getDocumentationForTypeMember(
			@ToolParam(name = "typeName", description = "Servoy API type name (e.g. 'application', 'databaseManager', 'JSFoundSet')", required = true) String typeName,
			@ToolParam(name = "memberName", description = "Member name to look up - case-insensitive (e.g. 'getFoundSet', 'loadAllRecords', 'showInfoDialog')", required = true) String memberName) {
		if (typeName == null || typeName.trim().isEmpty())
			return "Error: typeName parameter is required";
		if (memberName == null || memberName.trim().isEmpty())
			return "Error: memberName parameter is required";

		try {
			com.servoy.eclipse.debug.script.TypeCreator typeCreator = com.servoy.eclipse.debug.script.TypeProviderFactory
					.getTypeProvider().getTypeCreator();
			if (typeCreator == null)
				return "Error: TypeCreator not available";

			org.eclipse.dltk.javascript.typeinfo.model.Type type = typeCreator.findType(null, typeName);
			if (type == null) {
				String scriptingName = docService.mapClassNameToScriptingName(typeName);
				if (scriptingName != null && !scriptingName.equals(typeName))
					type = typeCreator.findType(null, scriptingName);
			}
			if (type == null)
				return "Error: Type '" + typeName + "' not found";

			List<org.eclipse.dltk.javascript.typeinfo.model.Member> matchingMembers = new ArrayList<>();
			for (org.eclipse.dltk.javascript.typeinfo.model.Member member : ServoyDocumentationService.collectMembers(type)) {
				if (member.getName().equalsIgnoreCase(memberName))
					matchingMembers.add(member);
			}

			if (matchingMembers.isEmpty())
				return "Error: Member '" + memberName + "' not found in type '" + type.getName() + "'";

			StringBuilder response = new StringBuilder();
			response.append("=== DOCUMENTATION FOR: ").append(type.getName()).append(".").append(memberName)
					.append(" ===\n\n");
			if (matchingMembers.size() > 1)
				response.append("[Note: ").append(matchingMembers.size()).append(" overloads found]\n\n");

			int overloadNum = 1;
			for (org.eclipse.dltk.javascript.typeinfo.model.Member member : matchingMembers) {
				if (matchingMembers.size() > 1)
					response.append("--- OVERLOAD ").append(overloadNum).append(" of ").append(matchingMembers.size())
							.append(" ---\n");
				response.append(docService.formatMemberDocumentation(member, type.getName()));
				response.append("\n");
				overloadNum++;
			}
			return response.toString();
		} catch (Exception e) {
			ServoyLog.logError("Error getting documentation for member: " + typeName + "." + memberName, e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "getAvailableMembersForType", description = "Returns lightweight method and property signatures for a Servoy API type. "
			+ "Returns signatures like 'getFoundSet(query): JSFoundSet', 'loadAllRecords(): Boolean'. "
			+ "Truncates at 50 members - use memberFilter regex to narrow results: 'get.*' for getters, 'show.*|hide.*' for show/hide. "
			+ "Includes members inherited from supertypes; constants are listed first.", type = "object")
	public String getAvailableMembersForType(
			@ToolParam(name = "typeName", description = "Servoy API type name (e.g. 'application', 'databaseManager', 'JSFoundSet', 'controller')", required = true) String typeName,
			@ToolParam(name = "memberFilter", description = "Regex filter for member names. Examples: 'get.*', 'is.*', 'show.*|hide.*'. Default: all members.", required = false) String memberFilter) {
		if (typeName == null || typeName.trim().isEmpty())
			return "Error: typeName parameter is required";

		try {
			com.servoy.eclipse.debug.script.TypeCreator typeCreator = com.servoy.eclipse.debug.script.TypeProviderFactory
					.getTypeProvider().getTypeCreator();
			if (typeCreator == null)
				return "Error: TypeCreator not available";

			org.eclipse.dltk.javascript.typeinfo.model.Type type = typeCreator.findType(null, typeName);
			if (type == null) {
				String scriptingName = docService.mapClassNameToScriptingName(typeName);
				if (scriptingName != null && !scriptingName.equals(typeName))
					type = typeCreator.findType(null, scriptingName);
			}
			if (type == null)
				return "Error: Type '" + typeName
						+ "' not found. Try using scriptingName like 'application' instead of 'JSApplication'.";

			String filter = (memberFilter != null && !memberFilter.trim().isEmpty()) ? memberFilter.trim() : "*";
			java.util.regex.Pattern pattern = filter.equals("*") ? null
					: java.util.regex.Pattern.compile(filter, java.util.regex.Pattern.CASE_INSENSITIVE);

			List<org.eclipse.dltk.javascript.typeinfo.model.Member> methods = new ArrayList<>();
			List<org.eclipse.dltk.javascript.typeinfo.model.Member> constants = new ArrayList<>();
			List<org.eclipse.dltk.javascript.typeinfo.model.Member> properties = new ArrayList<>();

			for (org.eclipse.dltk.javascript.typeinfo.model.Member member : ServoyDocumentationService.collectMembers(type)) {
				if (pattern != null && !pattern.matcher(member.getName()).matches())
					continue;
				if (member instanceof org.eclipse.dltk.javascript.typeinfo.model.Method)
					methods.add(member);
				else if (ServoyDocumentationService.isConstant(member))
					constants.add(member);
				else if (member instanceof org.eclipse.dltk.javascript.typeinfo.model.Property)
					properties.add(member);
			}
			// constants first, then the other properties
			properties.addAll(0, constants);

			// one budget, in the priority order constants, other properties, methods
			int propertyBudget = Math.min(properties.size(), MEMBERS_THRESHOLD);
			int methodBudget = MEMBERS_THRESHOLD - propertyBudget;

			int totalFiltered = methods.size() + properties.size();
			boolean truncated = totalFiltered > MEMBERS_THRESHOLD;

			StringBuilder response = new StringBuilder();
			response.append("=== AVAILABLE MEMBERS FOR TYPE: ").append(type.getName()).append(" ===\n\n");
			if (!filter.equals("*"))
				response.append("Filter: ").append(filter).append("\n");
			response.append("Total found: ").append(totalFiltered).append(" members\n\n");

			if (!methods.isEmpty()) {
				response.append("METHODS (").append(methods.size()).append("):\n");
				int count = 0;
				for (org.eclipse.dltk.javascript.typeinfo.model.Member method : methods) {
					if (truncated && count >= methodBudget)
						break;
					response.append("  - ").append(docService.formatMemberSignature(method)).append("\n");
					count++;
				}
				response.append("\n");
			}

			if (!properties.isEmpty()) {
				response.append("PROPERTIES (").append(properties.size()).append("):\n");
				int count = 0;
				for (org.eclipse.dltk.javascript.typeinfo.model.Member property : properties) {
					if (truncated && count >= propertyBudget)
						break;
					response.append("  - ").append(docService.formatMemberSignature(property)).append("\n");
					count++;
				}
				response.append("\n");
			}

			if (truncated) {
				response.append("[WARNING: ").append(totalFiltered).append(" members found, showing first ")
						.append(MEMBERS_THRESHOLD);
				response.append(". Use memberFilter with regex like 'get.*', 'show.*', or 'is.*' to narrow results]\n");
			}
			return response.toString();
		} catch (Exception e) {
			ServoyLog.logError("Error getting available members for type: " + typeName, e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "getDocumentationForIdentifiers", description = "Returns Servoy API documentation for a list of identifiers. "
			+ "Accepts full method paths (e.g. 'databaseManager.getFoundSet', 'foundset.loadAllRecords') and Servoy types (e.g. JSEvent, JSRecord, QBSelect). "
			+ "Returns descriptions, parameter types, and return types for each identifier. "
			+ "Uses DLTK type inference on the file content to resolve identifiers in context.", type = "object")
	public String getDocumentationForIdentifiers(
			@ToolParam(name = "identifiers", description = "Comma-separated full identifier paths to look up (e.g., 'databaseManager.getFoundSet,JSRecord,plugins.dialogs.showInfoDialog')", required = true) String identifiers,
			@ToolParam(name = "filePath", description = "File path (form name, scope name, or workspace path) - provides the context for type inference", required = true) String filePath) {
		if (identifiers == null || identifiers.trim().isEmpty())
			return "Error: identifiers parameter is required";
		if (filePath == null || filePath.trim().isEmpty())
			return "Error: filePath parameter is required";

		try {
			String[] identifierArray = java.util.Arrays.stream(identifiers.split(",")).map(String::trim)
					.filter(s -> !s.isEmpty()).toArray(String[]::new);

			if (identifierArray.length == 0)
				return "Error: no valid identifiers in input";

			IFile file = filePathResolver.resolveFile(filePath);
			if (file == null || !file.exists())
				return filePathResolver.buildNotFoundMessage(filePath);

			com.servoy.eclipse.developer.mcp.dto.SelectionInfo selection = codeContextService
					.createSelectionInfoFromFile(file);
			if (selection == null)
				return "Error: Could not create selection info for: " + filePath;

			com.servoy.eclipse.developer.mcp.dto.CodeContext context = codeContextService.getCodeContext(selection,
					identifierArray);

			if (context.hasError())
				return "Error extracting context: " + context.getErrorMessage();

			StringBuilder response = new StringBuilder();
			response.append("--- DOCUMENTATION FOR: ");
			for (int i = 0; i < identifierArray.length; i++) {
				if (i > 0)
					response.append(", ");
				response.append(identifierArray[i]);
			}
			response.append(" ---\n\n");

			int foundCount = 0;
			for (String requestedId : identifierArray) {
				boolean found = false;
				String baseRequestedId = requestedId;
				int lastDotIndex = requestedId.lastIndexOf('.');
				if (lastDotIndex > 0)
					baseRequestedId = requestedId.substring(0, lastDotIndex);

				for (IdentifierContext identifierContext : context.getIdentifiers()) {
					if (identifierContext.getName().equals(requestedId)
							|| identifierContext.getName().equals(baseRequestedId)) {
						String xml = identifierContext.toFormattedXML();
						if (xml != null && !xml.trim().isEmpty()) {
							response.append(xml).append("\n");
							found = true;
							foundCount++;
							break;
						}
					}
				}

				if (!found) {
					response.append("<type>").append(requestedId).append(": NOT FOUND</type>\n");
					response.append("<description>No documentation available for this identifier</description>\n\n");
				}
			}

			response.append("--- END DOCUMENTATION ---\n\n");
			response.append("Found documentation for ").append(foundCount).append(" out of ")
					.append(identifierArray.length).append(" identifiers.");
			return response.toString();
		} catch (Exception e) {
			ServoyLog.logError("Error getting documentation for identifiers: " + identifiers, e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "applyDocumentations", description = "Writes JSDoc documentation items to a Servoy JavaScript file. "
			+ "Supports INSERT (no existing JSDoc) and REPLACE (existing JSDoc). "
			+ "Items must be provided as a JSON array string with fields: startLine, endLine, startSentence, endSentence, jsdoc. "
			+ "Items are applied bottom-to-top automatically to preserve line numbers. "
			+ "UUID values in @properties lines are automatically restored if accidentally changed.", type = "object")
	public String applyDocumentations(
			@ToolParam(name = "filePath", description = "Workspace-relative file path or form/scope name (e.g. '/svyPilotTest/utils.js' or 'utils')", required = true) String filePath,
			@ToolParam(name = "itemsJson", description = "JSON array of documentation items: [{startLine, endLine, startSentence, endSentence, jsdoc}]. INSERT: startLine==endLine and empty startSentence/endSentence. REPLACE: startLine/endLine cover the existing JSDoc block, startSentence='/**', endSentence='*/'", required = true) String itemsJson) {
		if (filePath == null || filePath.isBlank())
			return "Error: filePath is required";
		if (itemsJson == null || itemsJson.isBlank())
			return "Error: itemsJson is required";

		IFile file = filePathResolver.resolveFile(filePath);
		if (file == null || !file.exists())
			return filePathResolver.buildNotFoundMessage(filePath);

		try {
			com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
			List<DocumentationItem> items = mapper.readValue(itemsJson,
					mapper.getTypeFactory().constructCollectionType(List.class, DocumentationItem.class));

			if (items == null || items.isEmpty())
				return "Error: No documentation items provided";

			String resolvedPath = file.getFullPath().toString();
			String originalContent = new String(file.getContents().readAllBytes(), StandardCharsets.UTF_8);

			List<String> lineList = new ArrayList<>();
			for (String line : originalContent.split("\r\n|\r|\n", -1))
				lineList.add(line);

			List<DocumentationItem> sortedItems = new ArrayList<>(items);
			sortedItems.sort((a, b) -> Integer.compare(b.startLine(), a.startLine()));

			List<String> errors = new ArrayList<>();
			int successCount = 0;

			for (DocumentationItem item : sortedItems) {
				try {
					if (item.startLine() < 0 || item.endLine() >= lineList.size()) {
						errors.add("Line range out of bounds: " + item.startLine() + "-" + item.endLine()
								+ " (file has " + lineList.size() + " lines)");
						continue;
					}

					if (item.isInsert()) {
						String indentation = docValidator.extractIndentation(lineList.get(item.startLine()));
						List<String> formattedLines = new ArrayList<>();
						for (String jsdocLine : item.jsdoc().split("\n"))
							formattedLines.add(indentation + jsdocLine);
						lineList.addAll(item.startLine(), formattedLines);
						successCount++;
					} else {
						String startLineContent = lineList.get(item.startLine()).trim();
						String endLineContent = lineList.get(item.endLine()).trim();

						if (!startLineContent.startsWith(item.startSentence())
								|| !endLineContent.endsWith(item.endSentence())) {
							errors.add("Validation failed at lines " + item.startLine() + "-" + item.endLine()
									+ ": start='"
									+ startLineContent.substring(0, Math.min(20, startLineContent.length())) + "' end='"
									+ endLineContent.substring(Math.max(0, endLineContent.length() - 20)) + "'");
							continue;
						}

						StringBuilder replacedContent = new StringBuilder();
						for (int i = item.startLine(); i <= item.endLine(); i++)
							replacedContent.append(lineList.get(i)).append("\n");
						List<String> originalUUIDs = docValidator.extractUUIDs(replacedContent.toString());
						String fixedJSDoc = docValidator.restoreUUIDs(item.jsdoc(), originalUUIDs);

						String indentation = docValidator.extractIndentation(lineList.get(item.startLine()));
						List<String> formattedLines = new ArrayList<>();
						for (String jsdocLine : fixedJSDoc.split("\n"))
							formattedLines.add(indentation + jsdocLine);

						for (int i = item.endLine(); i >= item.startLine(); i--)
							lineList.remove(i);
						lineList.addAll(item.startLine(), formattedLines);

						try {
							docValidator.validateJSDocSyntax(fixedJSDoc);
							successCount++;
						} catch (DocumentationValidatorService.ValidationException ve) {
							errors.add("JSDoc validation failed for lines " + item.startLine() + "-" + item.endLine()
									+ ": " + ve.getMessage());
						}
					}
				} catch (Exception e) {
					errors.add("Failed to process lines " + item.startLine() + "-" + item.endLine() + ": "
							+ e.getMessage());
				}
			}

			StringBuilder newContent = new StringBuilder();
			for (int i = 0; i < lineList.size(); i++) {
				if (i > 0)
					newContent.append("\n");
				newContent.append(lineList.get(i));
			}

			file.setContents(new ByteArrayInputStream(newContent.toString().getBytes(StandardCharsets.UTF_8)), true,
					false, null);

			if (errors.isEmpty())
				return String.format("Success: Applied %d documentation items to %s", successCount, resolvedPath);

			StringBuilder response = new StringBuilder();
			response.append("Partial success: Applied ").append(successCount).append(" out of ").append(items.size())
					.append(" documentation items.\n\nErrors encountered:\n");
			for (String error : errors)
				response.append("  - ").append(error).append("\n");
			return response.toString();
		} catch (Exception e) {
			ServoyLog.logError("Error applying documentations to " + filePath, e);
			return "Error: " + e.getMessage();
		}
	}

	// -------------------------------------------------------------------------
	// validate MCP tool (Faza 2)
	// -------------------------------------------------------------------------

	@Tool(name = "validate", description = "Validates a JavaScript code snippet by parsing it via DLTK's JavaScript parser. "
			+ "Returns a success message if the code parses cleanly, or a list of syntax errors otherwise. "
			+ "Use this to verify AI-generated code before applying it to a file.", type = "object")
	public String validate(
			@ToolParam(name = "code", description = "JavaScript code snippet to validate (e.g. a function body, a statement, or a full file)", required = true) String code) {
		if (code == null || code.isBlank())
			return "Error: code parameter is required";

		try {
			List<org.eclipse.dltk.compiler.problem.DefaultProblem> problems = jsCodeValidator.validate(code);
			if (problems.isEmpty())
				return "Valid: code parses successfully.";

			StringBuilder sb = new StringBuilder();
			sb.append("Invalid: ").append(problems.size()).append(" problem(s) found.\n\n");
			int n = 1;
			for (org.eclipse.dltk.compiler.problem.DefaultProblem p : problems) {
				sb.append(n++).append(". ").append(p.getMessage());
				if (p.getSourceLineNumber() > 0)
					sb.append(" (line ").append(p.getSourceLineNumber()).append(")");
				sb.append("\n");
			}
			return sb.toString();
		} catch (Exception e) {
			ServoyLog.logError("Error validating code", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "validateFormat", description = "Validates a Servoy format string for a given column data type. "
			+ "Parses the format using Servoy's FormatParser, then compiles the display/edit pattern with "
			+ "SimpleDateFormat (DATETIME) or DecimalFormat (NUMBER/INTEGER) to catch invalid patterns early. "
			+ "TEXT and MEDIA types have no pattern syntax - only structural flags (uppercase, mask, etc.) are reported. "
			+ "i18n-prefixed patterns (e.g. 'i18n:my.key') are accepted without JVM-level validation. "
			+ "Returns a structured result: valid/invalid, resolved data type, display format, edit format, active flags, and any error message.", type = "object")
	public String validateFormat(
			@ToolParam(name = "format", description = "The Servoy format property string to validate. "
					+ "Supports pipe-style (e.g. 'dd/MM/yyyy', '0.##', '|U', 'dd/MM/yyyy|dd-MM-yyyy|mask') "
					+ "and JSON style (e.g. '{\"displayFormat\":\"dd/MM/yyyy\",\"mask\":true}'). "
					+ "Null or blank means no format (always valid).", required = true) String format,
			@ToolParam(name = "dataType", description = "The column data type for which the format applies. "
					+ "One of: TEXT, NUMBER, INTEGER, DATETIME, MEDIA (case-insensitive).", required = true) String dataType) {
		FormatValidatorService.ValidationResult result = formatValidatorService.validateFormat(format, dataType);

		StringBuilder sb = new StringBuilder();
		sb.append(result.valid() ? "Valid" : "Invalid").append(" format for ").append(result.dataType()).append("\n\n");

		if (result.displayFormat() != null)
			sb.append("- Display format: ").append(result.displayFormat()).append("\n");
		if (result.editFormat() != null)
			sb.append("- Edit format:    ").append(result.editFormat()).append("\n");
		if (!result.flags().isEmpty())
			sb.append("- Flags:          ").append(String.join(", ", result.flags())).append("\n");
		if (result.error() != null)
			sb.append("\nError: ").append(result.error()).append("\n");

		return sb.toString();
	}

	@Tool(name = "validateFormElementFormat", description = "Validates format properties of elements on a Servoy form. "
			+ "Resolves the data type automatically from the element's dataprovider binding (column type from the form's dataSource table). "
			+ "Supports direct columns, related dataproviders (resolves through the relation chain), and form variables. "
			+ "If elementName is omitted, validates ALL elements on the form that have a format property (batch mode). "
			+ "Calculations are reported but skipped (use validateFormat with an explicit dataType instead). "
			+ "Returns per-element results: element name, dataprovider, resolved type, valid/invalid, display/edit format, flags, and any errors.", type = "object")
	public String validateFormElementFormat(
			@ToolParam(name = "formName", description = "The name of the Servoy form to inspect.", required = true) String formName,
			@ToolParam(name = "elementName", description = "The name of a specific element to validate. "
					+ "If omitted, all elements with a format property are validated (batch mode).", required = false) String elementName,
			@ToolParam(name = "solutionName", description = "The solution or module containing the form. "
					+ "If omitted, searches the active solution and all its modules.", required = false) String solutionName) {
		if (formName == null || formName.isBlank())
			return "Error: formName parameter is required";

		try {
			Form form = resolveFormForSecurity(formName, solutionName);
			if (form == null)
				return "Error: Form '" + formName + "' not found"
						+ (solutionName != null ? " in solution '" + solutionName + "'" : " in active solution or modules");

			String dataSource = form.getDataSource();
			ITable formTable = null;
			if (dataSource != null) {
				String[] dbServerTable = com.servoy.j2db.util.DataSourceUtils.getDBServernameTablename(dataSource);
				if (dbServerTable != null && dbServerTable.length == 2) {
					IServerInternal server = (IServerInternal) getServerManager()
							.getServer(dbServerTable[0], false, false);
					if (server != null) {
						formTable = server.getTable(dbServerTable[1]);
					}
				}
			}

			Solution solution = resolveFormSolution(form, solutionName);

			StringBuilder result = new StringBuilder();
			result.append("Form: ").append(formName);
			if (dataSource != null) result.append(" (dataSource: ").append(dataSource).append(")");
			result.append("\n\n");

			int validated = 0;
			int valid = 0;
			int invalid = 0;
			int skipped = 0;

			java.util.Iterator<IPersist> children = form.getAllObjects();
			while (children.hasNext()) {
				IPersist child = children.next();

				if (!(child instanceof com.servoy.j2db.persistence.ISupportDataProviderID)) continue;

				String name = (child instanceof com.servoy.j2db.persistence.ISupportName named) ? named.getName() : null;
				if (elementName != null && !elementName.equals(name)) continue;

				String format = ((com.servoy.j2db.persistence.AbstractBase) child)
						.getTypedProperty(com.servoy.j2db.persistence.StaticContentSpecLoader.PROPERTY_FORMAT);
				if (format == null || format.isBlank()) {
					if (elementName != null) {
						return "Element '" + elementName + "' on form '" + formName + "' has no format property set.";
					}
					continue;
				}

				String dpId = ((com.servoy.j2db.persistence.ISupportDataProviderID) child).getDataProviderID();
				String resolvedTypeName = null;

				if (dpId == null || dpId.isBlank()) {
					resolvedTypeName = null;
				} else if (dpId.contains(".")) {
					resolvedTypeName = resolveRelatedDataProviderType(dpId, solution, dataSource);
				} else {
					resolvedTypeName = resolveDirectDataProviderType(dpId, form, formTable);
				}

				if (resolvedTypeName == null) {
					result.append("? ").append(name != null ? name : "(unnamed)")
							.append(" (").append(dpId != null ? dpId : "no dataprovider").append(")")
							.append(": cannot resolve type — use validateFormat with explicit dataType\n");
					skipped++;
					if (elementName != null) break;
					continue;
				}

				FormatValidatorService.ValidationResult vr = formatValidatorService.validateFormat(format, resolvedTypeName);
				validated++;
				if (vr.valid()) {
					valid++;
					result.append("\u2713 ");
				} else {
					invalid++;
					result.append("\u2717 ");
				}

				result.append(name != null ? name : "(unnamed)")
						.append(" (").append(dpId).append(", ").append(resolvedTypeName).append("): ")
						.append(format);

				if (!vr.valid() && vr.error() != null) {
					result.append(" \u2014 ").append(vr.error());
				}
				result.append("\n");

				if (vr.valid() && (vr.displayFormat() != null || !vr.flags().isEmpty())) {
					if (vr.displayFormat() != null)
						result.append("  Display: ").append(vr.displayFormat()).append("\n");
					if (vr.editFormat() != null)
						result.append("  Edit:    ").append(vr.editFormat()).append("\n");
					if (!vr.flags().isEmpty())
						result.append("  Flags:   ").append(String.join(", ", vr.flags())).append("\n");
				}

				if (elementName != null) break;
			}

			if (elementName != null && validated == 0 && skipped == 0) {
				return "Error: Element '" + elementName + "' not found on form '" + formName
						+ "' or it does not support dataprovider binding.";
			}

			if (elementName == null) {
				result.append("\nSummary: ").append(validated).append(" validated");
				if (valid > 0) result.append(", ").append(valid).append(" valid");
				if (invalid > 0) result.append(", ").append(invalid).append(" invalid");
				if (skipped > 0) result.append(", ").append(skipped).append(" skipped (type unresolvable)");
				if (validated == 0 && skipped == 0) result.append(" — no elements with format properties found");
				result.append("\n");
			}

			return result.toString();
		} catch (Exception e) {
			ServoyLog.logError("Error validating form element format: " + formName, e);
			return "Error: " + e.getMessage();
		}
	}

	private Solution resolveFormSolution(Form form, String solutionName) {
		if (solutionName != null && !solutionName.trim().isEmpty()) {
			ServoyProject project = getServoyModel().getServoyProject(solutionName);
			if (project != null) return project.getEditingSolution();
		}
		ServoyProject activeProject = getServoyModel().getActiveProject();
		if (activeProject != null) return activeProject.getEditingSolution();
		return null;
	}

	private String resolveDirectDataProviderType(String dpId, Form form, ITable formTable) {
		if (formTable != null) {
			Column column = formTable.getColumn(dpId);
			if (column != null) {
				return FormatValidatorService.columnTypeToName(Column.mapToDefaultType(column.getColumnType().getSqlType()));
			}
		}
		com.servoy.j2db.persistence.ScriptVariable var = form.getScriptVariable(dpId);
		if (var != null) {
			return FormatValidatorService.columnTypeToName(var.getDataProviderType());
		}
		return null;
	}

	private String resolveRelatedDataProviderType(String dpId, Solution solution, String formDataSource) {
		if (solution == null) return null;

		String[] parts = dpId.split("\\.");
		if (parts.length < 2) return null;

		String currentDataSource = formDataSource;
		for (int i = 0; i < parts.length - 1; i++) {
			com.servoy.j2db.persistence.Relation relation = solution.getRelation(parts[i]);
			if (relation == null) return null;
			currentDataSource = relation.getForeignDataSource();
			if (currentDataSource == null) return null;
		}

		String columnName = parts[parts.length - 1];
		String[] dbServerTable = com.servoy.j2db.util.DataSourceUtils.getDBServernameTablename(currentDataSource);
		if (dbServerTable == null || dbServerTable.length != 2) return null;

		try {
			IServerInternal server = (IServerInternal) getServerManager()
					.getServer(dbServerTable[0], false, false);
			if (server == null) return null;
			ITable table = server.getTable(dbServerTable[1]);
			if (table == null) return null;
			Column column = table.getColumn(columnName);
			if (column == null) return null;
			return FormatValidatorService.columnTypeToName(Column.mapToDefaultType(column.getColumnType().getSqlType()));
		} catch (Exception e) {
			return null;
		}
	}

	// -------------------------------------------------------------------------
	// Servoy Solution tools (Faza 3 + 5)
	// -------------------------------------------------------------------------

	// Note: deleteForms / deleteRelations / deleteValueLists were removed.
	// Use the unified `deleteFile` tool on servoy-coder with the artifact path
	// (forms/<name>.frm, relations/<name>.rel, valuelists/<name>.val); it routes
	// through ServoySolutionService for active-solution-aware deletion that
	// preserves referential consistency and removes the .js companion of forms.

	// -------------------------------------------------------------------------
	// Servoy Artifact creation tools (Faza 4)
	// -------------------------------------------------------------------------

	@Tool(name = "createForm", description = "Creates a new Servoy form in the active solution, or (with solutionName) in one of its modules, without changing the active solution. "
			+ "Supports CSS-position and responsive layouts. "
			+ "Optionally sets dataSource, parent form (inheritance), and event handlers. "
			+ "Event handlers are auto-created as methods if they don't exist, and are honoured together with 'columns' in the same call. "
			+ "Each generated method skeleton matches that event's real parameter list (e.g. onRecordEditStop(record, event), onElementDataChange(oldValue, newValue, event)). "
			+ "The 'events' value accepts both 'event:method' pairs and bare event names; a bare event name uses the event name itself as the method name (e.g. 'onShow' creates method 'onShow'). "
			+ "Unrecognised or unsupported events are reported back in the result string instead of being silently dropped. "
			+ "When 'columns' is provided (use '*' for all columns or a comma-separated list), "
			+ "the form is created with label+field pairs for each column in a single call — no separate applyPatch needed. "
			+ "Method names must be valid JavaScript identifiers. If one handler cannot be wired it is reported per event ('Failed to wire events') and the others are still wired. "
			+ "If a form with the same name already exists, it is left unchanged: nothing (including events) is applied and an 'already exists' result is returned.", type = "object")
	public String createForm(
			@ToolParam(name = "name", description = "Form name (e.g. 'customerList', 'orderDetails')", required = true) String name,
			@ToolParam(name = "style", description = "Form style: 'css' (default) or 'responsive'", required = false) String style,
			@ToolParam(name = "width", description = "Form width in pixels (default: 640)", required = false) String width,
			@ToolParam(name = "height", description = "Form height in pixels (default: 480)", required = false) String height,
			@ToolParam(name = "dataSource", description = "DataSource (format: 'db:/server_name/table_name')", required = false) String dataSource,
			@ToolParam(name = "extendsForm", description = "Parent form name for inheritance", required = false) String extendsForm,
			@ToolParam(name = "events", description = "Comma-separated event handlers. Each entry is either 'event:method' (e.g. 'onShow:refreshData') or a bare event name (e.g. 'onShow'), which uses the event name as the method name. Honoured together with 'columns'. Supported events: onLoad, onUnLoad, onShow, onHide, onBeforeHide, onRecordSelection, onBeforeRecordSelection, onRecordEditStart, onRecordEditStop, onElementDataChange, onElementFocusGained, onElementFocusLost, onResize, onSort.", required = false) String events,
			@ToolParam(name = "columns", description = "Columns to generate label+field pairs for. Use '*' for all columns from the dataSource table, or a comma-separated list of column names. If omitted, the form is created empty (legacy behavior).", required = false) String columns,
			@ToolParam(name = "solutionName", description = "Solution to create the form in: the active solution (default) or one of its modules. "
					+ "Use this to create in a module; never activate a module (setTarget/activateSolution) for this. Does not change the active solution.", required = false) String solutionName) {
		try {
			// Parse events leniently BEFORE the columns branch so they are honoured either way.
			Map<String, String> eventMap = new java.util.LinkedHashMap<>();
			java.util.List<String> unrecognised = new java.util.ArrayList<>();
			if (events != null && !events.isBlank()) {
				for (String pair : events.split(",")) {
					String entry = pair.trim();
					if (entry.isEmpty()) continue;
					String[] kv = entry.split(":");
					if (kv.length == 1) {
						String ev = kv[0].trim();
						if (ServoyArtifactCreationService.SUPPORTED_EVENTS.contains(ev))
							eventMap.put(ev, ev);
						else
							unrecognised.add(entry);
					} else if (kv.length == 2) {
						String ev = kv[0].trim();
						String methodName = kv[1].trim();
						if (ServoyArtifactCreationService.SUPPORTED_EVENTS.contains(ev) && ServoyArtifactCreationService.isValidMethodName(methodName))
							eventMap.put(ev, methodName);
						else
							unrecognised.add(entry);
					} else {
						unrecognised.add(entry);
					}
				}
			}

			String createResult;
			if (columns != null && !columns.isBlank()) {
				java.util.List<String> columnList = null;
				if (!"*".equals(columns.trim())) {
					columnList = new java.util.ArrayList<>();
					for (String col : columns.split(",")) {
						if (!col.trim().isEmpty()) columnList.add(col.trim());
					}
				}
				createResult = getArtifactService().createFormWithFields(name, dataSource, style != null ? style : "responsive", columnList, solutionName);
			} else {
				int w = width != null ? Integer.parseInt(width) : 640;
				int h = height != null ? Integer.parseInt(height) : 480;
				createResult = getArtifactService().createForm(name, style != null ? style : "css", w, h, dataSource, extendsForm, null, solutionName);
			}

			StringBuilder result = new StringBuilder(createResult);

			// Wire events only on a form this call actually created: an "already exists" result must leave the existing form untouched.
			boolean alreadyExisted = createResult != null && createResult.startsWith("Form '" + name + "' already exists");
			if (!eventMap.isEmpty() && !alreadyExisted) {
				String wired = getArtifactService().applyEventsToForm(name, eventMap, solutionName);
				if (wired != null && !wired.isBlank()) result.append("\n  ").append(wired);
			}
			if (!eventMap.isEmpty() && alreadyExisted) {
				result.append("\n  Events not applied: the form already exists and was left unchanged.");
			}
			if (!unrecognised.isEmpty()) {
				result.append("\n  Skipped unrecognised events (unknown event, malformed entry or method name that is not a valid JavaScript identifier): ").append(String.join(", ", unrecognised));
			}
			return result.toString();
		} catch (Exception e) {
			ServoyLog.logError("Error creating form: " + name, e);
			return "Error: " + e.getMessage();
		}
	}
	@Tool(name = "createRelation", description = "Creates a new Servoy relation in the active solution, or (with solutionName) in one of its modules, without changing the active solution. "
			+ "Requires primary and foreign dataSources. "
			+ "Optionally maps columns and sets join type. "
			+ "When primaryColumn/foreignColumn are omitted, auto-detects the FK by looking for "
			+ "'<primaryTable>_id' or the primary table's PK column name in the foreign table. "
			+ "Returns an error if a relation with the same name already exists.", type = "object")
	public String createRelation(
			@ToolParam(name = "name", description = "Relation name (e.g. 'customers_to_orders')", required = true) String name,
			@ToolParam(name = "primaryDataSource", description = "Primary table datasource (format: 'db:/server_name/table_name')", required = true) String primaryDataSource,
			@ToolParam(name = "foreignDataSource", description = "Foreign table datasource (format: 'db:/server_name/table_name')", required = true) String foreignDataSource,
			@ToolParam(name = "primaryColumn", description = "Primary key column name for the join condition. If omitted, auto-detects from the primary table's PK.", required = false) String primaryColumn,
			@ToolParam(name = "foreignColumn", description = "Foreign key column name for the join condition. If omitted, auto-detects by looking for '<primaryTable>_id' or the PK column name in the foreign table.", required = false) String foreignColumn,
			@ToolParam(name = "joinType", description = "Join type: 'left outer' (default) or 'inner'", required = false) String joinType,
			@ToolParam(name = "solutionName", description = "Solution to create the relation in: the active solution (default) or one of its modules. "
					+ "Use this to create in a module; never activate a module (setTarget/activateSolution) for this. Does not change the active solution.", required = false) String solutionName) {
		try {
			// resolve the target first, so an invalid solutionName is reported before any name check or auto-detect
			ServoyProject target = getArtifactService().resolveTargetProject(solutionName);
			ServoyProject activeProject = getServoyModel().getActiveProject();
			String owner = ServoyArtifactCreationService.findExistingOwner(activeProject, target, fs -> fs.getRelation(name),
					s -> s.getRelation(name));
			if (owner != null) {
				return "Error: Relation '" + name + "' already exists in solution '" + owner + "'.";
			}

			String resolvedPrimaryCol = primaryColumn;
			String resolvedForeignCol = foreignColumn;

			if ((resolvedPrimaryCol == null || resolvedPrimaryCol.isBlank())
					|| (resolvedForeignCol == null || resolvedForeignCol.isBlank())) {
				String autoResult = autoDetectRelationColumns(primaryDataSource, foreignDataSource);
				if (autoResult != null) {
					String[] detected = autoResult.split(":");
					if (resolvedPrimaryCol == null || resolvedPrimaryCol.isBlank()) resolvedPrimaryCol = detected[0];
					if (resolvedForeignCol == null || resolvedForeignCol.isBlank()) resolvedForeignCol = detected[1];
				}
			}

			return getArtifactService().createRelation(name, primaryDataSource, foreignDataSource, resolvedPrimaryCol,
					resolvedForeignCol, joinType, solutionName);
		} catch (Exception e) {
			ServoyLog.logError("Error creating relation: " + name, e);
			return "Error: " + e.getMessage();
		}
	}

	private String autoDetectRelationColumns(String primaryDataSource, String foreignDataSource) {
		try {
			String primaryDs = primaryDataSource.startsWith("db:/") ? primaryDataSource : "db:/" + primaryDataSource;
			String foreignDs = foreignDataSource.startsWith("db:/") ? foreignDataSource : "db:/" + foreignDataSource;

			String[] primaryParts = primaryDs.replace("db:/", "").split("/");
			String[] foreignParts = foreignDs.replace("db:/", "").split("/");
			if (primaryParts.length < 2 || foreignParts.length < 2) return null;

			IServerInternal primaryServer = (IServerInternal) getServerManager()
					.getServer(primaryParts[0], false, false);
			IServerInternal foreignServer = (IServerInternal) getServerManager()
					.getServer(foreignParts[0], false, false);
			if (primaryServer == null || foreignServer == null) return null;

			ITable primaryTable = primaryServer.getTable(primaryParts[1]);
			ITable foreignTable = foreignServer.getTable(foreignParts[1]);
			if (primaryTable == null || foreignTable == null) return null;

			java.util.List<Column> pkColumns = primaryTable.getRowIdentColumns();
			if (pkColumns == null || pkColumns.isEmpty()) return null;

			String pkColName = pkColumns.get(0).getName();
			String primaryTableName = primaryParts[1];

			String[] candidates = { primaryTableName + "_id", primaryTableName + "id", pkColName };
			for (String candidate : candidates) {
				if (foreignTable.getColumn(candidate) != null) {
					return pkColName + ":" + candidate;
				}
			}

			return null;
		} catch (Exception e) {
			return null;
		}
	}

	@Tool(name = "createValueList", description = "Creates a new Servoy valuelist in the active solution, or (with solutionName) in one of its modules, without changing the active solution. "
			+ "Supports types: 'custom' (fixed values), 'database' (table values), 'related' (via relation), 'global_method'. "
			+ "Returns an error if a valuelist with the same name already exists.", type = "object")
	public String createValueList(
			@ToolParam(name = "name", description = "ValueList name (e.g. 'statusList', 'countries')", required = true) String name,
			@ToolParam(name = "type", description = "ValueList type: 'custom' (default), 'database', 'related', 'global_method'", required = false) String type,
			@ToolParam(name = "customValues", description = "For custom type: newline-separated values (e.g. 'Active\\nInactive\\nPending')", required = false) String customValues,
			@ToolParam(name = "dataSource", description = "For database type: datasource (format: 'db:/server_name/table_name')", required = false) String dataSource,
			@ToolParam(name = "relationName", description = "For related type: relation name", required = false) String relationName,
			@ToolParam(name = "displayColumn", description = "Column to display", required = false) String displayColumn,
			@ToolParam(name = "returnColumn", description = "Column to return as value", required = false) String returnColumn,
			@ToolParam(name = "solutionName", description = "Solution to create the valuelist in: the active solution (default) or one of its modules. "
					+ "Use this to create in a module; never activate a module (setTarget/activateSolution) for this. Does not change the active solution.", required = false) String solutionName) {
		try {
			// resolve the target first, so an invalid solutionName is reported before the name check
			ServoyProject target = getArtifactService().resolveTargetProject(solutionName);
			ServoyProject activeProject = getServoyModel().getActiveProject();
			String owner = ServoyArtifactCreationService.findExistingOwner(activeProject, target, fs -> fs.getValueList(name),
					s -> s.getValueList(name));
			if (owner != null) {
				return "Error: ValueList '" + name + "' already exists in solution '" + owner + "'.";
			}
			return getArtifactService().createValueList(name, type, customValues, dataSource, relationName, displayColumn,
					returnColumn, solutionName);
		} catch (Exception e) {
			ServoyLog.logError("Error creating valuelist: " + name, e);
			return "Error: " + e.getMessage();
		}
	}

	// -------------------------------------------------------------------------
	// generateUUID MCP tool
	// -------------------------------------------------------------------------

	@Tool(name = "generateUUID", description = "Generates one or more random UUIDv4 values in uppercase format XXXXXXXX-XXXX-XXXX-XXXX-XXXXXXXXXXXX. "
			+ "Use count > 1 when creating artifacts that require multiple UUIDs in a single operation (e.g. components in a .frm). "
			+ "Each UUID is returned on a separate line. Returns: the UUIDs one per line, also as structuredContent {uuids:[uuid]}.", type = "object")
	public Object generateUUID(
			@ToolParam(name = "count", description = "Number of UUIDs to generate. Default: 1.", required = false) String count) {
		int n = 1;
		if (count != null && !count.isBlank()) {
			try {
				n = Integer.parseInt(count.trim());
			} catch (NumberFormatException e) {
				return "Error: count must be a positive integer.";
			}
		}
		if (n < 1 || n > 100) {
			return "Error: count must be between 1 and 100.";
		}
		java.util.List<String> uuids = new java.util.ArrayList<>(n);
		for (int i = 0; i < n; i++)
			uuids.add(UUID.randomUUID().toString().toUpperCase());
		return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(String.join("\n", uuids), com.servoy.eclipse.developer.mcp.McpToolResult.fields("uuids", uuids));
	}

	// -------------------------------------------------------------------------
	// Database schema tools
	// -------------------------------------------------------------------------

	@Tool(name = "listTables", description = "Lists all tables in a database server. Returns table names for the specified server. Returns: text, also as structuredContent {server,tables:[name]}.", type = "object")
	public Object listTables(
			@ToolParam(name = "serverName", description = "Database server name", required = true) String serverName) {
		if (serverName == null || serverName.isBlank())
			return "Error: serverName parameter is required";

		try {
			IServerInternal server = (IServerInternal) getServerManager()
					.getServer(serverName, false, false);
			if (server == null)
				return "Error: Database server '" + serverName + "' not found";

			java.util.List<String> tables = server.getTableNames(false);
			StringBuilder result = new StringBuilder();
			result.append("Database Server: ").append(serverName).append("\n");
			result.append("Tables (").append(tables.size()).append("):\n\n");
			if (tables.isEmpty())
				result.append("(No tables found)\n");
			for (String tableName : tables)
				result.append("  - ").append(tableName).append("\n");
			return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("server", serverName, "tables", tables));
		} catch (Exception e) {
			ServoyLog.logError("Error listing tables for server: " + serverName, e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "getTableInfo", description = "Retrieves comprehensive information about a database table including columns, primary keys, types, and metadata. Returns: text, also as structuredContent {table,dataSource,columns:[{name,type,primaryKey,nullable}]}.", type = "object")
	public Object getTableInfo(
			@ToolParam(name = "serverName", description = "Database server name", required = true) String serverName,
			@ToolParam(name = "tableName", description = "Table name", required = true) String tableName) {
		if (serverName == null || serverName.isBlank())
			return "Error: serverName parameter is required";
		if (tableName == null || tableName.isBlank())
			return "Error: tableName parameter is required";

		try {
			IServerInternal server = (IServerInternal) getServerManager()
					.getServer(serverName, false, false);
			if (server == null)
				return "Error: Database server '" + serverName + "' not found";

			ITable table = server.getTable(tableName);
			if (table == null)
				return "Error: Table '" + tableName + "' not found in server '" + serverName + "'";

			StringBuilder result = new StringBuilder();
			result.append("Table: ").append(table.getSQLName()).append("\n");
			result.append("DataSource: ").append(table.getDataSource()).append("\n\n");
			result.append("Columns:\n\n");

			java.util.Collection<Column> columns = table.getColumns();
			java.util.List<java.util.Map<String, Object>> columnList = new java.util.ArrayList<>();
			if (columns == null || columns.isEmpty()) {
				result.append("(No columns found)\n");
				return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("table", table.getSQLName(), "dataSource",
						table.getDataSource(), "columns", columnList));
			}

			java.util.Set<String> pkNames = new java.util.HashSet<>();
			java.util.List<Column> pkColumns = table.getRowIdentColumns();
			if (pkColumns != null)
				for (Column col : pkColumns)
					pkNames.add(col.getName());

			int colNum = 1;
			for (Column col : columns) {
				result.append(colNum++).append(". ").append(col.getName()).append("\n");
				result.append("   Type: ").append(col.getColumnType()).append("\n");
				result.append("   PK: ").append(pkNames.contains(col.getName())).append("\n");
				result.append("   Nullable: ").append(col.getAllowNull()).append("\n\n");
				columnList.add(com.servoy.eclipse.developer.mcp.McpToolResult.fields("name", col.getName(), "type", String.valueOf(col.getColumnType()), "primaryKey",
						Boolean.valueOf(pkNames.contains(col.getName())), "nullable", Boolean.valueOf(col.getAllowNull())));
			}
			return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("table", table.getSQLName(), "dataSource", table.getDataSource(),
					"columns", columnList));
		} catch (Exception e) {
			ServoyLog.logError("Error getting table info: " + serverName + "." + tableName, e);
			return "Error: " + e.getMessage();
		}
	}
	
	@Tool(name = "executeSQL", description = "Executes raw SQL statements against a database server. "
			+ "Supports DDL (CREATE, ALTER, DROP) and DML (INSERT, UPDATE, DELETE) statements. "
			+ "For SELECT queries, returns the result set as formatted text. "
			+ "After execution, reloads all table metadata so Servoy sees the changes. Returns: text, also as structuredContent: a query gives {columns:[label],rows:[[value]],rowCount,limited} (max 500 rows; values are numbers, booleans, strings or null), an update gives {rowsAffected}.", type = "object")
	public Object executeSQL(
			@ToolParam(name = "serverName", description = "Database server name to execute SQL against.", required = true) String serverName,
			@ToolParam(name = "sql", description = "The SQL statement to execute.", required = true) String sql) {
		if (serverName == null || serverName.isBlank())
			return "Error: serverName is required";
		if (sql == null || sql.isBlank())
			return "Error: sql is required";

		IServerInternal server = (IServerInternal) getServerManager()
				.getServer(serverName, false, false);
		if (server == null)
			return "Error: Database server '" + serverName + "' not found";

		com.servoy.j2db.util.ITransactionConnection connection = null;
		try {
			connection = server.getUnmanagedConnection();
			String trimmedSql = sql.trim().toUpperCase();

			if (trimmedSql.startsWith("SELECT") || trimmedSql.startsWith("WITH")) {
				java.sql.PreparedStatement ps = connection.prepareStatement(sql);
				java.sql.ResultSet rs = ps.executeQuery();
				java.sql.ResultSetMetaData meta = rs.getMetaData();
				int colCount = meta.getColumnCount();

				StringBuilder result = new StringBuilder();
				java.util.List<String> columnLabels = new java.util.ArrayList<>();
				java.util.List<java.util.List<Object>> rows = new java.util.ArrayList<>();
				for (int i = 1; i <= colCount; i++) {
					if (i > 1) result.append(" | ");
					result.append(meta.getColumnLabel(i));
					columnLabels.add(meta.getColumnLabel(i));
				}
				result.append("\n");
				for (int i = 1; i <= colCount; i++) {
					if (i > 1) result.append("-+-");
					result.append("-".repeat(Math.max(meta.getColumnLabel(i).length(), 4)));
				}
				result.append("\n");

				int rowCount = 0;
				while (rs.next() && rowCount < 500) {
					java.util.List<Object> row = new java.util.ArrayList<>(colCount);
					for (int i = 1; i <= colCount; i++) {
						if (i > 1) result.append(" | ");
						Object val = rs.getObject(i);
						result.append(val == null ? "NULL" : val.toString());
						row.add(val == null ? null : (val instanceof Number || val instanceof Boolean) ? val : val.toString());
					}
					rows.add(row);
					result.append("\n");
					rowCount++;
				}
				rs.close();
				ps.close();

				result.append("\n(").append(rowCount).append(" row(s))");
				if (rowCount == 500) result.append(" [limited to 500 rows]");
				return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("columns", columnLabels, "rows", rows, "rowCount",
						Integer.valueOf(rowCount), "limited", Boolean.valueOf(rowCount == 500)));
			} else {
				java.sql.PreparedStatement ps = connection.prepareStatement(sql);
				int affected = ps.executeUpdate();
				ps.close();

				server.reloadTables();

				return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured("SQL executed successfully. Rows affected: " + affected + ". Tables reloaded.",
						com.servoy.eclipse.developer.mcp.McpToolResult.fields("rowsAffected", Integer.valueOf(affected)));
			}
		} catch (Exception e) {
			ServoyLog.logError("executeSQL failed", e);
			return "Error: " + e.getMessage();
		} finally {
			Utils.closeConnection(connection);
		}
	}

	@Tool(name = "addColumn", description = "Adds a new column to an existing database or in-memory table and saves the change immediately. "
			+ "For database tables, executes ALTER TABLE ADD COLUMN. For in-memory tables, updates the column definition in the solution.", type = "object")
	public String addColumn(
			@ToolParam(name = "serverName", description = "Database server name containing the table.", required = true) String serverName,
			@ToolParam(name = "tableName", description = "Name of the existing table to add the column to.", required = true) String tableName,
			@ToolParam(name = "columnName", description = "Name of the new column. Must be a valid SQL identifier.", required = true) String columnName,
			@ToolParam(name = "type", description = "Column type: TEXT, INTEGER, NUMBER, DATETIME, or MEDIA. Default: TEXT.", required = false) String type,
			@ToolParam(name = "length", description = "Column length. Default: 50 for TEXT, 0 for others.", required = false) String length,
			@ToolParam(name = "allowNull", description = "Whether the column allows null values. Default: true.", required = false) String allowNull,
			@ToolParam(name = "inMemory", description = "If 'true', adds the column to an in-memory table in the active solution. Default: false.", required = false) String inMemory) {
		if (serverName == null || serverName.isBlank())
			return "Error: serverName is required";
		if (tableName == null || tableName.isBlank())
			return "Error: tableName is required";
		if (columnName == null || columnName.isBlank())
			return "Error: columnName is required";

		if (!com.servoy.j2db.util.docvalidator.IdentDocumentValidator.isSQLIdentifier(columnName))
			return "Error: '" + columnName + "' is not a valid SQL identifier";

		String resolvedType = Optional.ofNullable(type).map(String::toUpperCase).orElse("TEXT");
		int typeId;
		switch (resolvedType) {
			case "INTEGER": typeId = com.servoy.j2db.persistence.IColumnTypes.INTEGER; break;
			case "NUMBER": typeId = com.servoy.j2db.persistence.IColumnTypes.NUMBER; break;
			case "DATETIME": typeId = com.servoy.j2db.persistence.IColumnTypes.DATETIME; break;
			case "MEDIA": typeId = com.servoy.j2db.persistence.IColumnTypes.MEDIA; break;
			case "TEXT": typeId = com.servoy.j2db.persistence.IColumnTypes.TEXT; break;
			default: return "Error: Invalid column type '" + type + "'. Must be TEXT, INTEGER, NUMBER, DATETIME, or MEDIA.";
		}

		int resolvedLength = resolvedType.equals("TEXT") ? 50 : 0;
		if (length != null && !length.isBlank()) {
			try {
				resolvedLength = Integer.parseInt(length);
			} catch (NumberFormatException e) {
				return "Error: Invalid length value '" + length + "'";
			}
		}

		boolean resolvedAllowNull = Optional.ofNullable(allowNull).map(Boolean::parseBoolean).orElse(true);
		boolean isInMemory = Optional.ofNullable(inMemory).map(Boolean::parseBoolean).orElse(false);

		IDeveloperServoyModel servoyModel = getServoyModel();
		IValidateName validator = servoyModel.getNameValidator();

		try {
			if (isInMemory) {
				ServoyProject project = servoyModel.getActiveProject();
				if (project == null)
					return "Error: No active Servoy project";

				com.servoy.eclipse.model.inmemory.MemServer memServer = project.getMemServer();
				ITable table = memServer.getTable(tableName);
				if (table == null)
					return "Error: In-memory table '" + tableName + "' not found";

				if (table.getColumn(columnName) != null)
					return "Error: Column '" + columnName + "' already exists in table '" + tableName + "'";

				((com.servoy.j2db.persistence.AbstractTable) table).createNewColumn(validator, columnName,
						ColumnType.getInstance(typeId, resolvedLength, 0), resolvedAllowNull);

				memServer.syncTableObjWithDB(table, false, true);

				Solution solution = project.getEditingSolution();
				com.servoy.j2db.persistence.TableNode tableNode = solution.getOrCreateTableNode(table.getDataSource());
				project.saveEditingSolutionNodes(new IPersist[] { tableNode }, true);

				return "Column '" + columnName + "' (" + resolvedType + ") added to in-memory table '" + tableName + "'.";
			} else {
				IServerInternal server = (IServerInternal) getServerManager()
						.getServer(serverName, false, false);
				if (server == null)
					return "Error: Database server '" + serverName + "' not found";

				ITable table = server.getTable(tableName);
				if (table == null)
					return "Error: Table '" + tableName + "' not found on server '" + serverName + "'";

				if (table.getColumn(columnName) != null)
					return "Error: Column '" + columnName + "' already exists in table '" + tableName + "'";

				((com.servoy.j2db.persistence.AbstractTable) table).createNewColumn(validator, columnName,
						ColumnType.getInstance(typeId, resolvedLength, 0), resolvedAllowNull);

				server.syncTableObjWithDB(table, false, true);

				DataModelManager dmm = servoyModel.getDataModelManager();
				if (dmm != null) {
					dmm.updateAllColumnInfo(table);
				}

				return "Column '" + columnName + "' (" + resolvedType + ", length=" + resolvedLength + ", nullable=" + resolvedAllowNull + ") added to table '" + tableName + "' on server '" + serverName + "'.";
			}
		} catch (Exception e) {
			ServoyLog.logError("addColumn failed", e);
			return "Error: " + e.getMessage();
		}
	}

	/** Backward-compatible overload — no columns. */
	public String createTable(String serverName, String tableName, String inMemory) {
		return createTable(serverName, tableName, inMemory, null);
	}

	@Tool(name = "createTable", description = "Creates a new database table with an auto-generated primary key column. "
			+ "The PK column is named '<tableName>_id' with type INTEGER. "
			+ "For database tables, uses database identity sequence. For in-memory tables, uses Servoy sequence. "
			+ "When 'columns' is provided, adds all specified columns in the same call — no separate addColumn needed.", type = "object")
	public String createTable(
			@ToolParam(name = "serverName", description = "Database server name where the table will be created. Required for database tables, ignored for in-memory tables.", required = true) String serverName,
			@ToolParam(name = "tableName", description = "Name of the table to create. Must be a valid SQL identifier, cannot start with 'temp_' or 'svy_'.", required = true) String tableName,
			@ToolParam(name = "inMemory", description = "If 'true', creates an in-memory datasource table in the active solution instead of a database table. Default: false.", required = false) String inMemory,
			@ToolParam(name = "columns", description = "Columns to add after table creation. Format: 'name:TYPE[:length][:nullable]' comma-separated. "
					+ "TYPE is TEXT, INTEGER, NUMBER, DATETIME, or MEDIA. Length defaults to 50 for TEXT. "
					+ "Nullable defaults to true; use 'false' to make non-nullable. "
					+ "Example: 'name:TEXT:100,email:TEXT:200,age:INTEGER,created:DATETIME,active:INTEGER::false'", required = false) String columns) {
		if (tableName == null || tableName.isBlank())
			return "Error: tableName is required";

		if (!com.servoy.j2db.util.docvalidator.IdentDocumentValidator.isSQLIdentifier(tableName))
			return "Error: '" + tableName + "' is not a valid SQL identifier";
		if (tableName.toUpperCase().startsWith(DataModelManager.TEMP_UPPERCASE_PREFIX))
			return "Error: table name cannot start with 'temp_'";
		if (tableName.toUpperCase().startsWith(com.servoy.j2db.persistence.IServer.SERVOY_UPPERCASE_PREFIX))
			return "Error: table name cannot start with 'svy_'";

		boolean createInMemory = Optional.ofNullable(inMemory).map(Boolean::parseBoolean).orElse(false);

		if (!createInMemory && (serverName == null || serverName.isBlank()))
			return "Error: serverName is required for database tables";

		IDeveloperServoyModel servoyModel = getServoyModel();
		IValidateName validator = servoyModel.getNameValidator();

		try {
			if (createInMemory) {
				ServoyProject project = servoyModel.getActiveProject();
				if (project == null)
					return "Error: No active Servoy project";

				com.servoy.eclipse.model.inmemory.MemServer memServer = project.getMemServer();
				if (memServer.getTable(tableName) != null)
					return "Error: In-memory table '" + tableName + "' already exists";

				ITable table = memServer.createNewTable(validator, tableName);

				String pkName = tableName + "_uuid";
				Column pkColumn = ((com.servoy.j2db.persistence.AbstractTable) table).createNewColumn(validator, pkName,
						ColumnType.getInstance(PrimaryKeyType.UUD_NATIVE.getColumnType(), PrimaryKeyType.UUD_NATIVE.getLength(), 0), false, true);
				pkColumn.setSequenceType(ColumnInfo.UUID_GENERATOR);
				pkColumn.setFlag(IBaseColumn.UUID_COLUMN, true);
				pkColumn.setFlag(IBaseColumn.NATIVE_COLUMN, true);
				pkColumn.setFlag(IBaseColumn.PK_COLUMN, true);

				memServer.syncTableObjWithDB(table, false, true);

				Solution solution = project.getEditingSolution();
				com.servoy.j2db.persistence.TableNode tableNode = solution.getOrCreateTableNode(table.getDataSource());
				project.saveEditingSolutionNodes(new IPersist[] { tableNode }, true);

				String colResult = addColumnsFromSpec(table, columns, validator);
				return "In-memory table '" + tableName + "' created in project '" + project.getProject().getName() + "' with PK column '" + pkName + "'." + colResult;
			} else {
				IServerInternal server = (IServerInternal) getServerManager()
						.getServer(serverName, false, false);
				if (server == null)
					return "Error: Database server '" + serverName + "' not found";

				if (server.getTable(tableName) != null)
					return "Error: Table '" + tableName + "' already exists on server '" + serverName + "'";

				ITable table = server.createNewTable(validator, tableName);

				String pkName = tableName + "_id";
				Column pkColumn = ((com.servoy.j2db.persistence.AbstractTable) table).createNewColumn(validator, pkName,
						ColumnType.getInstance(com.servoy.j2db.persistence.IColumnTypes.INTEGER, 0, 0), false, true);
				pkColumn.setSequenceType(ColumnInfo.DATABASE_IDENTITY);
				pkColumn.setFlag(IBaseColumn.PK_COLUMN, true);

				String colResult = addColumnsFromSpec(table, columns, validator);

				server.syncTableObjWithDB(table, false, true);
				TableChangeHandler.getInstance().fireTablesAdded(server, new String[] { tableName });

				DataModelManager dmm = servoyModel.getDataModelManager();
				if (dmm != null) {
					dmm.updateAllColumnInfo(table);
				}

				ServoyProject project = servoyModel.getActiveProject();
				if (project != null && project.getEditingSolution() != null) {
					Solution solution = project.getEditingSolution();
					com.servoy.j2db.persistence.TableNode tableNode = solution.getOrCreateTableNode(table.getDataSource());
					project.saveEditingSolutionNodes(new IPersist[] { tableNode }, true);
				}

				return "Table '" + tableName + "' created on server '" + serverName + "' with PK column '" + pkName + "'." + colResult;
			}
		} catch (Exception e) {
			ServoyLog.logError("createTable failed", e);
			return "Error: " + e.getMessage();
		}
	}

	String addColumnsFromSpec(ITable table, String columns, IValidateName validator) {
		if (columns == null || columns.isBlank()) return "";

		java.util.List<String> added = new java.util.ArrayList<>();
		java.util.List<String> errors = new java.util.ArrayList<>();

		for (String colSpec : columns.split(",")) {
			String[] parts = colSpec.trim().split(":");
			if (parts.length < 2) {
				errors.add("Invalid column spec '" + colSpec.trim() + "' — need at least name:TYPE");
				continue;
			}

			String colName = parts[0].trim();
			String colType = parts[1].trim().toUpperCase();
			int length = 0;
			boolean allowNull = true;

			if (parts.length >= 3 && !parts[2].trim().isEmpty()) {
				try { length = Integer.parseInt(parts[2].trim()); } catch (NumberFormatException ex) { /* ignore */ }
			}
			if (parts.length >= 4 && !parts[3].trim().isEmpty()) {
				allowNull = Boolean.parseBoolean(parts[3].trim());
			}

			int typeId;
			switch (colType) {
				case "INTEGER": typeId = com.servoy.j2db.persistence.IColumnTypes.INTEGER; break;
				case "NUMBER": typeId = com.servoy.j2db.persistence.IColumnTypes.NUMBER; break;
				case "DATETIME": typeId = com.servoy.j2db.persistence.IColumnTypes.DATETIME; break;
				case "MEDIA": typeId = com.servoy.j2db.persistence.IColumnTypes.MEDIA; break;
				case "TEXT": typeId = com.servoy.j2db.persistence.IColumnTypes.TEXT; break;
				default:
					errors.add("Invalid type '" + colType + "' for column '" + colName + "'");
					continue;
			}

			if (length == 0 && colType.equals("TEXT")) length = 50;

			try {
				if (table.getColumn(colName) != null) {
					errors.add("Column '" + colName + "' already exists");
					continue;
				}
				((com.servoy.j2db.persistence.AbstractTable) table).createNewColumn(validator, colName,
						ColumnType.getInstance(typeId, length, 0), allowNull);
				added.add(colName);
			} catch (Exception ex) {
				errors.add("Failed to add '" + colName + "': " + ex.getMessage());
			}
		}

		StringBuilder result = new StringBuilder();
		if (!added.isEmpty()) {
			result.append("\n  Columns added (").append(added.size()).append("): ").append(String.join(", ", added));
		}
		if (!errors.isEmpty()) {
			result.append("\n  Column errors: ").append(String.join("; ", errors));
		}
		return result.toString();
	}

	@Tool(name = "createServer", description = "Creates a new PostgreSQL database and registers it as a Servoy database server. "
			+ "Automatically finds an existing PostgreSQL server in the workspace to use as connection prototype (host/port/credentials). "
			+ "Creates the database with Unicode encoding, then registers a new server config pointing to it.", type = "object")
	public String createServer(
			@ToolParam(name = "serverName", description = "Server config name to register in Servoy.", required = true) String serverName,
			@ToolParam(name = "databaseName", description = "Name of the PostgreSQL database to create or connect to. If omitted, uses serverName.", required = false) String databaseName,
			@ToolParam(name = "createDatabase", description = "Whether to create the database. Default: true. If false, the database must already exist.", required = false) String createDatabase) {
		if (serverName == null || serverName.isBlank())
			return "Error: serverName is required";

		String resolvedDbName = (databaseName != null && !databaseName.isBlank()) ? databaseName : serverName;

		com.servoy.j2db.persistence.IServerManagerInternal serverManager = getServerManager();

		IServerInternal serverPrototype = null;
		com.servoy.j2db.persistence.ServerConfig origConfig = null;
		String[] serverNames = serverManager.getServerNames(true, false, true, true);
		for (String name : serverNames) {
			IServerInternal candidate = (IServerInternal) serverManager.getServer(name, false, false);
			if (candidate != null) {
				com.servoy.j2db.persistence.ServerConfig sc = candidate.getConfig();
				if (sc.isPostgresDriver() && sc.isEnabled()) {
					serverPrototype = candidate;
					origConfig = sc;
					break;
				}
			}
		}
		if (serverPrototype == null)
			return "Error: No enabled PostgreSQL server found in the workspace to use as prototype";

		boolean doCreateDatabase = Optional.ofNullable(createDatabase).map(Boolean::parseBoolean).orElse(true);

		if (doCreateDatabase) {
			com.servoy.j2db.util.ITransactionConnection connection = null;
			java.sql.PreparedStatement ps = null;
			try {
				connection = serverPrototype.getUnmanagedConnection();
				ps = connection.prepareStatement("CREATE DATABASE \"" + resolvedDbName + "\" WITH ENCODING 'UNICODE';");
				ps.execute();
				ps.close();
				ps = null;
			} catch (Exception e) {
				ServoyLog.logError("createServer: failed to create database", e);
				return "Error: Could not create database: " + e.getMessage();
			} finally {
				Utils.closeConnection(connection);
				Utils.closeStatement(ps);
			}
		}

		String resolvedConfigName = serverName;
		try {
			for (int i = 1; serverManager.getServerConfig(resolvedConfigName) != null && i < 100; i++) {
				resolvedConfigName = serverName + i;
			}

			String serverUrl = EclipseDatabaseUtils.getPostgresServerUrl(origConfig, resolvedDbName);
			com.servoy.j2db.persistence.ServerConfig newConfig = origConfig.newBuilder()
					.setServerName(resolvedConfigName)
					.setServerUrl(serverUrl)
					.setSchema(null)
					.setDataModelCloneFrom(null)
					.setEnabled(true)
					.setSkipSysTables(false)
					.setIdleTimeout(-1)
					.build();

			com.servoy.j2db.persistence.ServerSettings serverSettings = ((com.servoy.j2db.persistence.IServer) serverPrototype)
					.getSettings().withDefaults(origConfig);
			serverManager.saveServerConfig(null, newConfig);
			serverManager.saveServerSettings(resolvedConfigName, serverSettings);

			return "PostgreSQL database '" + databaseName + "' " + (doCreateDatabase ? "created and " : "") + "registered as server '" + resolvedConfigName + "'.";
		} catch (Exception e) {
			ServoyLog.logError("createPostgresDatabase: failed to register server config", e);
			return "Error: Database created but failed to register server config: " + e.getMessage();
		}
	}

	// -------------------------------------------------------------------------
	// Permission / Security tools
	// -------------------------------------------------------------------------

	@Tool(name = "listUsers", description = "Lists all users defined in the workspace security configuration. Returns user names and their UIDs. Returns: text, also as structuredContent {users:[{name,uid}]}.", type = "object")
	public Object listUsers() {
		try {
			com.servoy.eclipse.model.repository.WorkspaceUserManager userManager = getUserManager();
			if (userManager == null) return "Error: User manager not available";

			com.servoy.j2db.dataprocessing.IDataSet users = userManager.getUsers(getSecurityClientId());
			java.util.List<java.util.Map<String, Object>> userList = new java.util.ArrayList<>();
			if (users == null || users.getRowCount() == 0)
				return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured("No users defined.", com.servoy.eclipse.developer.mcp.McpToolResult.fields("users", userList));

			StringBuilder result = new StringBuilder();
			result.append("Users (").append(users.getRowCount()).append("):\n\n");
			result.append("| # | Name | UID |\n");
			result.append("|---|------|-----|\n");
			for (int i = 0; i < users.getRowCount(); i++) {
				Object[] row = users.getRow(i);
				result.append("| ").append(i + 1).append(" | ").append(row[1]).append(" | ").append(row[0]).append(" |\n");
				userList.add(com.servoy.eclipse.developer.mcp.McpToolResult.fields("name", String.valueOf(row[1]), "uid", String.valueOf(row[0])));
			}
			return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("users", userList));
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "createUser", description = "Creates a new user. Password is plain text and will be hashed internally. If userUID is not provided, a UUID will be auto-generated.", type = "object")
	public String createUser(
			@ToolParam(name = "userName", description = "The user name") String userName,
			@ToolParam(name = "password", description = "Plain text password (will be hashed internally)") String password,
			@ToolParam(name = "userUID", description = "User UUID. If not provided, one will be auto-generated.", required = false) String userUID) {
		try {
			if (userName == null || userName.trim().isEmpty()) return "Error: userName is required";
			if (password == null || password.isEmpty()) return "Error: password is required";

			com.servoy.eclipse.model.repository.WorkspaceUserManager userManager = getUserManager();
			if (userManager == null) return "Error: User manager not available";

			int result = userManager.createUser(getSecurityClientId(), userName, password, userUID, false);
			if (result < 0) {
				if (result == -2) return "Error: User '" + userName + "' already exists";
				return "Error: Failed to create user (code: " + result + ")";
			}

			userManager.writeAllSecurityInformation(false);
			String uid = userManager.getUserUID(getSecurityClientId(), userName);
			return "User '" + userName + "' created successfully.\n  UID: " + uid;
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "changeUserName", description = "Renames an existing user.", type = "object")
	public String changeUserName(
			@ToolParam(name = "oldName", description = "Current user name") String oldName,
			@ToolParam(name = "newName", description = "New user name") String newName) {
		try {
			if (oldName == null || oldName.trim().isEmpty()) return "Error: oldName is required";
			if (newName == null || newName.trim().isEmpty()) return "Error: newName is required";

			com.servoy.eclipse.model.repository.WorkspaceUserManager userManager = getUserManager();
			if (userManager == null) return "Error: User manager not available";

			String userUID = userManager.getUserUID(getSecurityClientId(), oldName);
			if (userUID == null) return "Error: User '" + oldName + "' not found";

			boolean success = userManager.changeUserName(getSecurityClientId(), userUID, newName);
			if (!success) return "Error: Failed to rename user. Name '" + newName + "' may already be in use.";

			userManager.writeAllSecurityInformation(false);
			return "User renamed from '" + oldName + "' to '" + newName + "' successfully.";
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "setUserPassword", description = "Changes a user's password. Password is plain text and will be hashed internally.", type = "object")
	public String setUserPassword(
			@ToolParam(name = "userName", description = "The user name") String userName,
			@ToolParam(name = "newPassword", description = "New plain text password") String newPassword) {
		try {
			if (userName == null || userName.trim().isEmpty()) return "Error: userName is required";
			if (newPassword == null || newPassword.isEmpty()) return "Error: newPassword is required";

			com.servoy.eclipse.model.repository.WorkspaceUserManager userManager = getUserManager();
			if (userManager == null) return "Error: User manager not available";

			String userUID = userManager.getUserUID(getSecurityClientId(), userName);
			if (userUID == null) return "Error: User '" + userName + "' not found";

			boolean success = userManager.setPassword(getSecurityClientId(), userUID, newPassword, true);
			if (!success) return "Error: Failed to set password for user '" + userName + "'";

			userManager.writeAllSecurityInformation(false);
			return "Password updated for user '" + userName + "' successfully.";
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "createPermission", description = "Creates a new permission. Permissions control access rights to form elements.", type = "object")
	public String createPermission(
			@ToolParam(name = "permissionName", description = "Name of the new permission") String permissionName) {
		try {
			if (permissionName == null || permissionName.trim().isEmpty()) return "Error: permissionName is required";

			com.servoy.eclipse.model.repository.WorkspaceUserManager userManager = getUserManager();
			if (userManager == null) return "Error: User manager not available";

			int result = userManager.createGroup(getSecurityClientId(), permissionName);
			if (result == -1) return "Error: Permission '" + permissionName + "' already exists or could not be created";

			userManager.writeAllSecurityInformation(false);
			return "Permission '" + permissionName + "' created successfully.";
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "getFormSecurity", description = "Returns current form element access rights for a given permission. Shows VIEWABLE and ACCESSIBLE flags for each element. Returns: text, also as structuredContent {form,permission,defaultAccess,elements:[{element,viewable,accessible,access}]}.", type = "object")
	public Object getFormSecurity(
			@ToolParam(name = "permissionName", description = "Permission name") String permissionName,
			@ToolParam(name = "formName", description = "Form name") String formName,
			@ToolParam(name = "solutionName", description = "Solution name (defaults to active solution)", required = false) String solutionName) {
		try {
			if (permissionName == null || permissionName.trim().isEmpty()) return "Error: permissionName is required";
			if (formName == null || formName.trim().isEmpty()) return "Error: formName is required";

			com.servoy.eclipse.model.repository.WorkspaceUserManager userManager = getUserManager();
			if (userManager == null) return "Error: User manager not available";

			Form form = resolveFormForSecurity(formName, solutionName);
			if (form == null) return "Error: Form '" + formName + "' not found" + (solutionName != null ? " in solution '" + solutionName + "'" : "");

			java.util.List<com.servoy.j2db.server.shared.SecurityInfo> infos = userManager.getSecurityInfos(permissionName, form);

			StringBuilder result = new StringBuilder();
			result.append("Form security for '").append(formName).append("' with permission '").append(permissionName).append("':\n\n");

			java.util.List<java.util.Map<String, Object>> elements = new java.util.ArrayList<>();
			if (infos == null || infos.isEmpty()) {
				result.append("No explicit access rights set. Default access applies (VIEWABLE + ACCESSIBLE).");
				return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("form", formName, "permission", permissionName,
						"defaultAccess", Boolean.TRUE, "elements", elements));
			}

			result.append("| Element | Viewable | Accessible | Access |\n");
			result.append("|---------|----------|------------|--------|\n");

			for (com.servoy.j2db.server.shared.SecurityInfo info : infos) {
				String elementName = resolveElementNameForSecurity(form, info.element_uid);
				boolean viewable = (info.access & IRepository.VIEWABLE) != 0;
				boolean accessible = (info.access & IRepository.ACCESSIBLE) != 0;
				result.append("| ").append(elementName).append(" | ").append(viewable).append(" | ").append(accessible).append(" | ").append(info.access).append(" |\n");
				elements.add(com.servoy.eclipse.developer.mcp.McpToolResult.fields("element", elementName, "viewable", Boolean.valueOf(viewable), "accessible",
						Boolean.valueOf(accessible), "access", Integer.valueOf(info.access)));
			}
			return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("form", formName, "permission", permissionName,
					"defaultAccess", Boolean.FALSE, "elements", elements));
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "setFormElementAccess", description = "Sets VIEWABLE and ACCESSIBLE flags for a form or a specific element. When elementName is omitted, sets access on the form itself.", type = "object")
	public String setFormElementAccess(
			@ToolParam(name = "permissionName", description = "Permission name") String permissionName,
			@ToolParam(name = "formName", description = "Form name") String formName,
			@ToolParam(name = "elementName", description = "Element name (omit to set access on the form itself)", required = false) String elementName,
			@ToolParam(name = "viewable", description = "Whether the element should be viewable", type = "boolean") String viewable,
			@ToolParam(name = "accessible", description = "Whether the element should be accessible", type = "boolean") String accessible,
			@ToolParam(name = "solutionName", description = "Solution name (defaults to active solution)", required = false) String solutionName) {
		try {
			if (permissionName == null || permissionName.trim().isEmpty()) return "Error: permissionName is required";
			if (formName == null || formName.trim().isEmpty()) return "Error: formName is required";

			boolean isViewable = Boolean.parseBoolean(viewable);
			boolean isAccessible = Boolean.parseBoolean(accessible);

			if (!isViewable && isAccessible) return "Error: Invalid combination - accessible=true has no effect when viewable=false. Valid combinations: viewable+accessible, viewable only, or neither.";

			com.servoy.eclipse.model.repository.WorkspaceUserManager userManager = getUserManager();
			if (userManager == null) return "Error: User manager not available";

			String resolvedSolution = resolveSecuritySolutionName(solutionName);
			if (resolvedSolution == null) return "Error: No active solution found";

			Form form = resolveFormForSecurity(formName, solutionName);
			if (form == null) return "Error: Form '" + formName + "' not found" + (solutionName != null ? " in solution '" + solutionName + "'" : "");

			int accessMask = (isViewable ? IRepository.VIEWABLE : 0) | (isAccessible ? IRepository.ACCESSIBLE : 0);

			String elementUID;
			if (elementName == null || elementName.trim().isEmpty()) {
				elementUID = form.getUUID().toString();
			} else {
				elementUID = resolveElementUIDForSecurity(form, elementName);
				if (elementUID == null) return "Error: Element '" + elementName + "' not found in form '" + formName + "'";
			}

			userManager.setFormSecurityAccess(getSecurityClientId(), permissionName, Integer.valueOf(accessMask), elementUID, resolvedSolution);
			userManager.writeAllSecurityInformation(false);

			String target = (elementName == null || elementName.trim().isEmpty()) ? "form '" + formName + "'" : "element '" + elementName + "' in form '" + formName + "'";
			return "Access set on " + target + " for permission '" + permissionName + "': viewable=" + isViewable + ", accessible=" + isAccessible;
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "setFormSecurityBulk", description = "Sets access for multiple elements in one call. accessEntries is a JSON array of objects with fields: elementName (optional), viewable (boolean), accessible (boolean).", type = "object")
	public String setFormSecurityBulk(
			@ToolParam(name = "permissionName", description = "Permission name") String permissionName,
			@ToolParam(name = "formName", description = "Form name") String formName,
			@ToolParam(name = "accessEntries", description = "JSON array e.g. [{\"elementName\":\"btn1\",\"viewable\":true,\"accessible\":false}]") String accessEntries,
			@ToolParam(name = "solutionName", description = "Solution name (defaults to active solution)", required = false) String solutionName) {
		try {
			if (permissionName == null || permissionName.trim().isEmpty()) return "Error: permissionName is required";
			if (formName == null || formName.trim().isEmpty()) return "Error: formName is required";
			if (accessEntries == null || accessEntries.trim().isEmpty()) return "Error: accessEntries is required";

			com.servoy.eclipse.model.repository.WorkspaceUserManager userManager = getUserManager();
			if (userManager == null) return "Error: User manager not available";

			String resolvedSolution = resolveSecuritySolutionName(solutionName);
			if (resolvedSolution == null) return "Error: No active solution found";

			Form form = resolveFormForSecurity(formName, solutionName);
			if (form == null) return "Error: Form '" + formName + "' not found" + (solutionName != null ? " in solution '" + solutionName + "'" : "");

			org.json.JSONArray entries = new org.json.JSONArray(accessEntries);
			int successCount = 0;
			StringBuilder errors = new StringBuilder();

			for (int i = 0; i < entries.length(); i++) {
				org.json.JSONObject entry = entries.getJSONObject(i);
				String elName = entry.optString("elementName", null);
				boolean elViewable = entry.getBoolean("viewable");
				boolean elAccessible = entry.getBoolean("accessible");

					if (!elViewable && elAccessible) {
						errors.append("  - Invalid combination for '").append(elName != null ? elName : "(form)").append("': accessible=true has no effect when viewable=false\n");
						continue;
					}

				int accessMask = (elViewable ? IRepository.VIEWABLE : 0) | (elAccessible ? IRepository.ACCESSIBLE : 0);

				String elementUID;
				if (elName == null || elName.trim().isEmpty()) {
					elementUID = form.getUUID().toString();
				} else {
					elementUID = resolveElementUIDForSecurity(form, elName);
					if (elementUID == null) {
						errors.append("  - Element '").append(elName).append("' not found\n");
						continue;
					}
				}

				userManager.setFormSecurityAccess(getSecurityClientId(), permissionName, Integer.valueOf(accessMask), elementUID, resolvedSolution);
				successCount++;
			}

			userManager.writeAllSecurityInformation(false);

			StringBuilder result = new StringBuilder();
			result.append("Bulk access update on form '").append(formName).append("' for permission '").append(permissionName).append("':\n");
			result.append("  ").append(successCount).append("/").append(entries.length()).append(" entries applied successfully.");
			if (errors.length() > 0) {
				result.append("\n\nErrors:\n").append(errors);
			}
			return result.toString();
		} catch (Exception e) {
			return "Error: " + e.getMessage();
		}
	}

	private com.servoy.eclipse.model.repository.WorkspaceUserManager getUserManager() {
		return (com.servoy.eclipse.model.repository.WorkspaceUserManager) getServoyModel().getUserManager();
	}

	/**
	 * Seam over the security client id. Overridable so a plain-JUnit test can return a dummy id
	 * and drive the user-manager mutation paths (createUser/changeUserName/setUserPassword/
	 * createPermission/setFormSecurityAccess) with a mocked user manager, without a running
	 * application server. Behaviour-preserving default.
	 */
	String getSecurityClientId() {
		return ApplicationServerRegistry.get().getClientId();
	}

	private String resolveSecuritySolutionName(String solutionName) {
		if (solutionName != null && !solutionName.trim().isEmpty()) return solutionName;
		ServoyProject activeProject = getServoyModel().getActiveProject();
		if (activeProject != null && activeProject.getEditingSolution() != null) {
			return activeProject.getEditingSolution().getName();
		}
		return null;
	}

	private Form resolveFormForSecurity(String formName, String solutionName) {
		if (solutionName != null && !solutionName.trim().isEmpty()) {
			ServoyProject project = getServoyModel().getServoyProject(solutionName);
			if (project != null && project.getEditingSolution() != null) {
				return project.getEditingSolution().getForm(formName);
			}
			return null;
		}
		ServoyProject activeProject = getServoyModel().getActiveProject();
		if (activeProject != null && activeProject.getEditingSolution() != null) {
			Form form = activeProject.getEditingSolution().getForm(formName);
			if (form != null) return form;
			ServoyProject[] modules = getServoyModel().getModulesOfActiveProject();
			for (ServoyProject module : modules) {
				if (module != null && module.getEditingSolution() != null) {
					form = module.getEditingSolution().getForm(formName);
					if (form != null) return form;
				}
			}
		}
		return null;
	}

	private String resolveElementUIDForSecurity(Form form, String elementName) {
		java.util.Iterator<IPersist> children = form.getAllObjects();
		while (children.hasNext()) {
			IPersist child = children.next();
			if (child instanceof com.servoy.j2db.persistence.ISupportName named) {
				if (elementName.equals(named.getName())) {
					return child.getUUID().toString();
				}
			}
		}
		return null;
	}

	private String resolveElementNameForSecurity(Form form, String elementUID) {
		if (form.getUUID().toString().equals(elementUID)) {
			return "(form: " + form.getName() + ")";
		}
		java.util.Iterator<IPersist> children = form.getAllObjects();
		while (children.hasNext()) {
			IPersist child = children.next();
			if (child.getUUID().toString().equals(elementUID)) {
				if (child instanceof com.servoy.j2db.persistence.ISupportName named && named.getName() != null) {
					return named.getName();
				}
				return elementUID;
			}
		}
		return elementUID;
	}

	// -------------------------------------------------------------------------
	// Menu management tools (SVY-21114)
	// -------------------------------------------------------------------------

	@Tool(name = "listMenus", description = "Lists all Servoy menus in the active solution and optionally its modules. "
		+ "Returns menu names, style classes, and item counts. Returns: text, also as structuredContent {solution,menus:[{name,solution,styleClass,itemCount}]}.", type = "object")
	public Object listMenus(
		@ToolParam(name = "scope", description = "Scope: 'current' for active solution only, 'all' (default) for solution + modules", required = false) String scope)
	{
		return menuService.listMenusResult(scope);
	}

	@Tool(name = "getMenuStructure", description = "Returns the full hierarchical structure of a Servoy menu including all nested menu items and their properties. Returns: text, also as structuredContent {name,styleClass,encapsulation,items:[{name,text,iconStyleClass,enabled,styleClass,toolTipText,items}]} (items nested).", type = "object")
	public Object getMenuStructure(
		@ToolParam(name = "menuName", description = "The name of the menu to inspect") String menuName)
	{
		return menuService.getMenuStructureResult(menuName);
	}

	@Tool(name = "createMenu", description = "Creates a new Servoy menu in the active solution. "
		+ "Returns an error if a menu with the same name already exists.", type = "object")
	public String createMenu(
		@ToolParam(name = "name", description = "Menu name (must be unique)") String name,
		@ToolParam(name = "styleClass", description = "CSS style class(es) for the menu", required = false) String styleClass,
		@ToolParam(name = "encapsulation", description = "Encapsulation: 'public' (default) or 'module_private'", required = false) String encapsulation)
	{
		return menuService.createMenu(name, styleClass, encapsulation);
	}

	@Tool(name = "createMenuItem", description = "Creates a new menu item in an existing Servoy menu. "
		+ "Can be nested under another menu item by specifying parentItemName.", type = "object")
	public String createMenuItem(
		@ToolParam(name = "menuName", description = "The name of the menu to add the item to") String menuName,
		@ToolParam(name = "itemName", description = "Name for the new menu item (must be unique within the menu)") String itemName,
		@ToolParam(name = "parentItemName", description = "Name of an existing menu item to nest under (for submenus)", required = false) String parentItemName,
		@ToolParam(name = "text", description = "Display text for the menu item (supports i18n keys)", required = false) String text,
		@ToolParam(name = "toolTipText", description = "Tooltip text", required = false) String toolTipText,
		@ToolParam(name = "styleClass", description = "CSS style class(es)", required = false) String styleClass,
		@ToolParam(name = "iconStyleClass", description = "Icon CSS class (e.g. 'fas fa-home')", required = false) String iconStyleClass,
		@ToolParam(name = "enabled", description = "Whether the item is enabled (default: true)", required = false) String enabled)
	{
		return menuService.createMenuItem(menuName, itemName, parentItemName, text, toolTipText, styleClass, iconStyleClass, enabled);
	}

	@Tool(name = "updateMenu", description = "Updates properties of an existing Servoy menu (styleClass, encapsulation). "
		+ "Use renameFile to rename a menu.", type = "object")
	public String updateMenu(
		@ToolParam(name = "name", description = "The name of the menu to update") String name,
		@ToolParam(name = "styleClass", description = "New CSS style class(es) (empty string to clear)", required = false) String styleClass,
		@ToolParam(name = "encapsulation", description = "New encapsulation: 'public' or 'module_private'", required = false) String encapsulation)
	{
		return menuService.updateMenu(name, styleClass, encapsulation);
	}

	@Tool(name = "updateMenuItem", description = "Updates properties of an existing menu item (text, tooltip, styleClass, icon, enabled). "
		+ "Use renameFile to rename a menu item.", type = "object")
	public String updateMenuItem(
		@ToolParam(name = "menuName", description = "The name of the menu containing the item") String menuName,
		@ToolParam(name = "itemName", description = "The name of the menu item to update") String itemName,
		@ToolParam(name = "text", description = "New display text (empty string to clear)", required = false) String text,
		@ToolParam(name = "toolTipText", description = "New tooltip text (empty string to clear)", required = false) String toolTipText,
		@ToolParam(name = "styleClass", description = "New CSS style class(es) (empty string to clear)", required = false) String styleClass,
		@ToolParam(name = "iconStyleClass", description = "New icon CSS class (empty string to clear)", required = false) String iconStyleClass,
		@ToolParam(name = "enabled", description = "Whether the item is enabled ('true' or 'false')", required = false) String enabled)
	{
		return menuService.updateMenuItem(menuName, itemName, text, toolTipText, styleClass, iconStyleClass, enabled);
	}

	@Tool(name = "deleteMenu", description = "Deletes an existing Servoy menu and all its items from the active solution.", type = "object")
	public String deleteMenu(
		@ToolParam(name = "name", description = "The name of the menu to delete") String name)
	{
		return menuService.deleteMenu(name);
	}

	@Tool(name = "deleteMenuItem", description = "Deletes a menu item (and its sub-items) from a Servoy menu. "
		+ "The item is found by name recursively within the menu.", type = "object")
	public String deleteMenuItem(
		@ToolParam(name = "menuName", description = "The name of the menu containing the item") String menuName,
		@ToolParam(name = "itemName", description = "The name of the menu item to delete") String itemName)
	{
		return menuService.deleteMenuItem(menuName, itemName);
	}
}