package com.servoy.eclipse.developer.mcp.plainjunit.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import com.servoy.eclipse.core.IDeveloperServoyModel;
import com.servoy.eclipse.developer.mcp.services.PersistMoveService;
import com.servoy.eclipse.developer.mcp.services.ServoyArtifactCreationService;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.model.repository.SolutionSerializer;
import com.servoy.eclipse.model.util.IFileAccess;
import com.servoy.j2db.FlattenedSolution;
import com.servoy.j2db.persistence.ContentSpec;
import com.servoy.j2db.persistence.Form;
import com.servoy.j2db.persistence.IPersist;
import com.servoy.j2db.persistence.IPersistVisitor;
import com.servoy.j2db.persistence.IRepository;
import com.servoy.j2db.persistence.Media;
import com.servoy.j2db.persistence.RepositoryException;
import com.servoy.j2db.persistence.Solution;
import com.servoy.j2db.util.Pair;
import com.servoy.j2db.util.UUID;

/**
 * Plain-JUnit tests for {@link PersistMoveService} (SVY-21866), through the public {@code movePersist} entry point.
 * <p>
 * Every platform touchpoint of the service is a protected seam, overridden in {@link TestService}, and the static
 * {@link SolutionSerializer} path helpers are mocked, so these tests run without OSGi (plain surefire on Jenkins).
 * Active solution {@code main} has the modules {@code orders} and {@code shared}; {@code orders} includes
 * {@code shared}; solution {@code other} (also a module of {@code main}) does not include {@code shared}.
 * </p>
 */
class PersistMoveServiceTest {
	/** The service with every seam replaced; records what the seams were asked to do. */
	class TestService extends PersistMoveService {
		boolean ranInWorkspace;
		boolean editorsClean = true;
		boolean resetCalled;
		Map<String, String> uuidMap = new HashMap<>();
		final List<List<IMarker>> markerRounds = new ArrayList<>();
		int markerCalls;

		@Override
		protected IDeveloperServoyModel getServoyModel() {
			return model;
		}

		@Override
		protected ServoyArtifactCreationService getArtifactCreationService() {
			return targets;
		}

		@Override
		protected IFileAccess getFileAccess() {
			return files;
		}

		@Override
		protected ContentSpec getContentSpec() {
			return contentSpec;
		}

		@Override
		protected Map<String, String> resetUUIDs(IPersist node) {
			resetCalled = true;
			return uuidMap;
		}

		IPersist mediaDuplicate;
		ServoyProject duplicatedInto;
		IPersist deletedMedia;
		ServoyProject deletedFrom;

		@Override
		protected IPersist duplicateMedia(Media media, ServoyProject destProject) {
			duplicatedInto = destProject;
			return mediaDuplicate;
		}

		@Override
		protected void deleteSourceMedia(IPersist media, ServoyProject sourceProject) {
			deletedMedia = media;
			deletedFrom = sourceProject;
		}

		@Override
		protected void runInWorkspace(IWorkspaceRunnable runnable) throws CoreException {
			ranInWorkspace = true;
			runnable.run(null);
		}

		@Override
		protected boolean closeOpenEditors(IPersist persist, String workspaceRelativeScriptPath) {
			return editorsClean;
		}

		@Override
		protected IMarker[] findProblemMarkers(IProject project) {
			// one round = one collection over all modules; the markers are reported for the first module only
			int round = markerCalls++ / modules.length;
			if (markerCalls % modules.length != 1 || round >= markerRounds.size())
				return new IMarker[0];
			return markerRounds.get(round).toArray(new IMarker[0]);
		}

		@Override
		protected void joinAutoBuild() {
		}

		@Override
		protected List<String> moveCypressSpecFiles(String formName, String sourceSolution, String destSolution) {
			return Collections.emptyList();
		}
	}

	IDeveloperServoyModel model;
	ServoyArtifactCreationService targets;
	IFileAccess files;
	ContentSpec contentSpec;
	ServoyProject mainProject, ordersProject, sharedProject, otherProject;
	Solution mainSolution, ordersSolution, sharedSolution, otherSolution;
	ServoyProject[] modules;
	FlattenedSolution flattened;
	MockedStatic<SolutionSerializer> serializer;
	TestService service;

	@BeforeEach
	void setUp() throws Exception {
		model = mock(IDeveloperServoyModel.class);
		targets = mock(ServoyArtifactCreationService.class);
		files = mock(IFileAccess.class);
		contentSpec = mock(ContentSpec.class);
		when(contentSpec.getPropertiesForObjectType(org.mockito.ArgumentMatchers.anyInt()))
				.thenAnswer(inv -> Collections.emptyIterator());

		mainSolution = solution("main");
		ordersSolution = solution("orders");
		sharedSolution = solution("shared");
		otherSolution = solution("other");
		mainProject = project("main", mainSolution, mainSolution, ordersSolution, sharedSolution, otherSolution);
		ordersProject = project("orders", ordersSolution, ordersSolution, sharedSolution);
		sharedProject = project("shared", sharedSolution, sharedSolution);
		otherProject = project("other", otherSolution, otherSolution);
		modules = new ServoyProject[] { mainProject, ordersProject, sharedProject, otherProject };
		when(model.getModulesOfActiveProject()).thenReturn(modules);
		when(model.getActiveProject()).thenReturn(mainProject);
		flattened = mock(FlattenedSolution.class);
		when(mainProject.getEditingFlattenedSolution()).thenReturn(flattened);
		when(flattened.getScriptMethods(anyString(), org.mockito.ArgumentMatchers.anyBoolean()))
				.thenAnswer(inv -> Collections.emptyIterator());
		when(flattened.getScriptVariables(anyString(), org.mockito.ArgumentMatchers.anyBoolean()))
				.thenAnswer(inv -> Collections.emptyIterator());
		when(targets.resolveTargetProject("shared")).thenReturn(sharedProject);
		when(targets.resolveTargetProject("orders")).thenReturn(ordersProject);
		when(targets.resolveTargetProject("other")).thenReturn(otherProject);

		serializer = mockStatic(SolutionSerializer.class);
		for (ServoyProject p : modules) {
			Solution s = p.getEditingSolution();
			String path = s.getName() + "/"; // outside when(): calling a mock inside the stubbing is an unfinished stub
			serializer.when(() -> SolutionSerializer.getRelativePath(s, false)).thenReturn(path);
		}
		service = new TestService();
	}

	@AfterEach
	void tearDown() {
		serializer.close();
	}

	private Solution solution(String name) {
		Solution s = mock(Solution.class);
		when(s.getName()).thenReturn(name);
		when(s.getRootObject()).thenReturn(s);
		when(s.getUUID()).thenReturn(UUID.randomUUID());
		when(s.getMedias(false)).thenAnswer(inv -> Collections.emptyIterator());
		return s;
	}

	/** A project whose editing solution is {@code solution} and whose module closure is {@code closure}. */
	private ServoyProject project(String name, Solution solution, Solution... closure) {
		ServoyProject p = mock(ServoyProject.class);
		IProject eclipseProject = mock(IProject.class);
		when(eclipseProject.getName()).thenReturn(name);
		when(p.getProject()).thenReturn(eclipseProject);
		when(p.getEditingSolution()).thenReturn(solution);
		when(p.getSolution()).thenReturn(solution);
		when(p.getModules()).thenReturn(closure);
		when(model.getServoyProject(name)).thenReturn(p);
		return p;
	}

	/** A form owned by {@code owner}, found in the flattened solution and as editing node of the owner project. */
	private Form form(String name, Solution owner, ServoyProject ownerProject) {
		Form f = mock(Form.class);
		UUID uuid = UUID.randomUUID();
		when(f.getName()).thenReturn(name);
		when(f.getUUID()).thenReturn(uuid);
		when(f.getRootObject()).thenReturn(owner);
		when(f.getTypeID()).thenReturn(Integer.valueOf(IRepository.FORMS));
		when(f.getParent()).thenReturn(owner);
		when(f.acceptVisitor(any())).thenAnswer(inv -> ((IPersistVisitor)inv.getArgument(0)).visit(f));
		when(flattened.getForm(name)).thenReturn(f);
		when(ownerProject.getEditingPersist(uuid)).thenReturn(f);
		return f;
	}

	private String move(String type, String name, String dest) {
		return service.movePersist(type, name, null, dest);
	}

	@Nested
	class Validation {
		@ParameterizedTest
		@NullAndEmptySource
		@ValueSource(strings = { "  " })
		@DisplayName("a blank persistType, name or destinationSolution is refused before anything is resolved")
		void blankRequiredParameters(String blank) throws Exception {
			assertEquals("Error: persistType is required.", service.movePersist(blank, "f", null, "shared"));
			assertEquals("Error: name is required.", service.movePersist("form", blank, null, "shared"));
			assertEquals("Error: destinationSolution is required.", service.movePersist("form", "f", null, blank));
			verify(targets, never()).resolveTargetProject(anyString());
		}

		@Test
		@DisplayName("an unsupported persistType is refused with the supported list")
		void unsupportedType() {
			assertEquals("Error: Unsupported persistType 'table'. Supported: form, relation, valuelist, scope, media.",
					move("table", "t", "shared"));
		}

		@Test
		@DisplayName("persistType is case-insensitive and trimmed")
		void typeIsCaseInsensitive() {
			assertEquals("Error: Form 'nope' not found in the active solution or its modules.", move(" FORM ", "nope", "shared"));
		}

		@Test
		@DisplayName("a destination error from resolveTargetProject is passed through")
		void destinationErrorPassedThrough() throws Exception {
			when(targets.resolveTargetProject("ghost")).thenThrow(new RepositoryException("Solution 'ghost' not found in the workspace."));
			assertEquals("Error: Solution 'ghost' not found in the workspace.", move("form", "f", "ghost"));
		}
	}

	@Nested
	class SourceResolution {
		@Test
		@DisplayName("a form owned by a module is found through the active flattened solution")
		void formInModuleFoundViaFlattenedSolution() {
			form("orderDetail", ordersSolution, ordersProject);
			String result = move("form", "orderDetail", "orders");
			assertEquals("Error: Form 'orderDetail' is already in solution 'orders'.", result);
			verify(mainSolution, never()).getForm("orderDetail");
		}

		@Test
		@DisplayName("solutionName that is not the owner gives 'not found in solution'")
		void solutionNameMismatch() {
			form("orderDetail", ordersSolution, ordersProject);
			assertEquals("Error: Form 'orderDetail' not found in solution 'other'.",
					service.movePersist("form", "orderDetail", "other", "shared"));
		}

		@Test
		@DisplayName("an unknown scope is not found")
		void scopeNotFound() {
			assertEquals("Error: Scope 'pricing' not found in the active solution or its modules.", move("scope", "pricing", "shared"));
		}

		@Test
		@DisplayName("a scope in two modules is ambiguous without solutionName and resolved with it")
		void scopeAmbiguous() throws IOException {
			when(files.exists("orders/pricing.js")).thenReturn(true);
			when(files.exists("other/pricing.js")).thenReturn(true);
			when(files.move("orders/pricing.js", "shared/pricing.js")).thenReturn(true);
			assertEquals("Error: Scope 'pricing' exists in more than one module (orders, other). Pass solutionName to choose one.",
					move("scope", "pricing", "shared"));
			assertTrue(service.movePersist("scope", "pricing", "orders", "shared").startsWith("{\"status\":\"ok\""));
		}
	}

	@Nested
	class Guards {
		@Test
		@DisplayName("a form with the same name in the destination is a clash")
		void nameClash() {
			form("orderDetail", ordersSolution, ordersProject);
			Form existing = mock(Form.class);
			when(existing.getUUID()).thenReturn(UUID.randomUUID());
			when(sharedSolution.getForm("orderDetail")).thenReturn(existing);
			assertEquals("Error: A form named 'orderDetail' already exists in solution 'shared'.", move("form", "orderDetail", "shared"));
			assertFalse(service.ranInWorkspace);
		}

		@Test
		@DisplayName("a scope whose .js already exists in the destination is refused, as MoveScopeAction does")
		void scopeTargetExists() {
			when(files.exists("orders/pricing.js")).thenReturn(true);
			when(files.exists("shared/pricing.js")).thenReturn(true);
			assertEquals("Error: Scope 'pricing' already exists in solution 'shared' (shared/pricing.js).",
					service.movePersist("scope", "pricing", "orders", "shared"));
		}

		@Test
		@DisplayName("an open editor with unsaved changes refuses the move before the workspace runnable")
		void dirtyEditorRefused() {
			form("orderDetail", ordersSolution, ordersProject);
			service.editorsClean = false;
			assertEquals("Error: Form 'orderDetail' has unsaved changes in an open editor. Save or close the editor first.",
					move("form", "orderDetail", "shared"));
			assertFalse(service.ranInWorkspace);
		}
	}

	/** A form in {@code referrerSolution} whose ELEMENTS property {@code extendsID} points at {@code target}. */
	private Form referrer(String name, Solution referrerSolution, IPersist target) {
		Form f = mock(Form.class);
		when(f.getName()).thenReturn(name);
		when(f.getUUID()).thenReturn(UUID.randomUUID());
		when(f.getRootObject()).thenReturn(referrerSolution);
		when(f.getTypeID()).thenReturn(Integer.valueOf(IRepository.FORMS));
		String targetUuid = target.getUUID().toString(); // outside when(): no mock call inside a stubbing
		when(f.getProperty("extendsID")).thenReturn(targetUuid);
		ContentSpec.Element element = mock(ContentSpec.Element.class);
		when(element.getName()).thenReturn("extendsID");
		when(element.getTypeID()).thenReturn(Integer.valueOf(IRepository.ELEMENTS));
		when(contentSpec.getPropertiesForObjectType(IRepository.FORMS)).thenAnswer(inv -> List.of(element).iterator());
		when(referrerSolution.acceptVisitor(any())).thenAnswer(inv -> ((IPersistVisitor)inv.getArgument(0)).visit(f));
		return f;
	}

	/** Stubs the serializer paths of a form in {@code solution}. */
	private void formFiles(Form form, String solution) {
		String name = form.getName(); // outside when(): no mock call inside a stubbing
		Pair<String, String> filePath = new Pair<>(solution + "/forms/", name + ".frm");
		String[] scriptPaths = { solution + "/forms/" + name + ".js" };
		serializer.when(() -> SolutionSerializer.getFilePath(form, true)).thenReturn(filePath);
		serializer.when(() -> SolutionSerializer.getScriptPaths(form, true)).thenReturn(scriptPaths);
	}

	@Nested
	class Visibility {
		@Test
		@DisplayName("a reference from a module that does not include the destination refuses the move and changes nothing")
		void invisibleReferrerRefused() {
			Form moved = form("base", ordersSolution, ordersProject);
			referrer("child", otherSolution, moved);
			String result = move("form", "base", "shared");
			assertEquals("Error: Cannot move form 'base' from 'orders' to 'shared': it is referenced from solutions that do not have "
					+ "'shared' in their module tree: other (form 'child' (extendsID)). Add 'shared' as a module of those solutions, "
					+ "or choose another destination.", result);
			assertFalse(service.ranInWorkspace);
			assertFalse(service.resetCalled);
		}

		@Test
		@DisplayName("a reference from a module whose closure contains the destination is allowed")
		void visibleReferrerAllowed() {
			Form moved = form("base", ordersSolution, ordersProject);
			referrer("child", mainSolution, moved);
			formFiles(moved, "orders");
			assertTrue(move("form", "base", "shared").startsWith("{\"status\":\"ok\""));
		}
	}

	@Nested
	class Moves {
		@Test
		@DisplayName("a form move resets UUIDs, rewrites ELEMENTS references, saves non-waiting, moves the files and re-parents")
		void formMove() throws Exception {
			Form moved = form("base", ordersSolution, ordersProject);
			Form child = referrer("child", mainSolution, moved);
			formFiles(moved, "orders");
			String newUuid = UUID.randomUUID().toString();
			service.uuidMap.put(moved.getUUID().toString(), newUuid);
			when(files.move("orders/forms/base.frm", "shared/forms/base.frm")).thenReturn(true);
			when(files.exists("orders/forms/base.js")).thenReturn(true);
			when(files.move("orders/forms/base.js", "shared/forms/base.js")).thenReturn(true);

			String result = move("form", "base", "shared");

			assertTrue(service.resetCalled);
			verify(child).setProperty("extendsID", newUuid);
			verify(mainProject).saveEditingSolutionNodes(new IPersist[] { mainSolution }, true, false);
			verify(ordersProject).saveEditingSolutionNodes(new IPersist[] { moved }, true, false);
			org.mockito.InOrder order = org.mockito.Mockito.inOrder(files);
			order.verify(files).delete("shared/forms/base.frm");
			order.verify(files).move("orders/forms/base.frm", "shared/forms/base.frm");
			verify(ordersSolution).removeChild(moved);
			verify(sharedSolution).addChild(moved);
			assertTrue(result.contains("\"movedFiles\":[\"orders/forms/base.frm -> shared/forms/base.frm\",\"orders/forms/base.js -> shared/forms/base.js\"]"), result);
			assertTrue(result.contains("\"updatedReferences\":[{\"solution\":\"main\",\"properties\":1}]"), result);
		}

		@Test
		@DisplayName("a scope move is one atomic .js move without a UUID reset or a save")
		void scopeMove() throws Exception {
			when(files.exists("orders/pricing.js")).thenReturn(true);
			when(files.move("orders/pricing.js", "shared/pricing.js")).thenReturn(true);
			String result = move("scope", "pricing", "shared");
			verify(files).move("orders/pricing.js", "shared/pricing.js");
			assertFalse(service.resetCalled);
			verify(ordersProject, never()).saveEditingSolutionNodes(any(), org.mockito.ArgumentMatchers.anyBoolean(),
					org.mockito.ArgumentMatchers.anyBoolean());
			assertEquals("{\"status\":\"ok\",\"moved\":\"pricing\",\"persistType\":\"scope\",\"from\":\"orders\",\"to\":\"shared\","
					+ "\"movedFiles\":[\"orders/pricing.js -> shared/pricing.js\"],\"updatedReferences\":[]}", result);
		}

		@Test
		@DisplayName("a failure inside the workspace runnable reports the move as failed and possibly partial")
		void failureInRunnable() throws Exception {
			when(files.exists("orders/pricing.js")).thenReturn(true);
			when(files.move("orders/pricing.js", "shared/pricing.js")).thenThrow(new IOException("disk full"));
			assertEquals("Error: Moving scope 'pricing' from 'orders' to 'shared' failed: disk full. The workspace may be partially "
					+ "changed; check solutions 'orders' and 'shared'.", move("scope", "pricing", "shared"));
		}
	}

	/** A problem marker on {@code path} (project-relative) of a project. */
	private IMarker marker(int severity, String message, String path) throws CoreException {
		IMarker m = mock(IMarker.class);
		IResource resource = mock(IResource.class);
		Path relative = new Path(path);
		when(resource.getProjectRelativePath()).thenReturn(relative);
		when(m.getResource()).thenReturn(resource);
		when(m.getAttribute(IMarker.SEVERITY, -1)).thenReturn(Integer.valueOf(severity));
		when(m.getAttribute(IMarker.LINE_NUMBER, -1)).thenReturn(Integer.valueOf(-1));
		when(m.getAttribute(IMarker.MESSAGE, "")).thenReturn(message);
		when(m.getType()).thenReturn(IMarker.PROBLEM);
		return m;
	}

	@Nested
	class MarkersAndJson {
		@BeforeEach
		void scope() throws Exception {
			when(files.exists("orders/pricing.js")).thenReturn(true);
			when(files.move("orders/pricing.js", "shared/pricing.js")).thenReturn(true);
		}

		@Test
		@DisplayName("a new ERROR marker after the move is reported; an unchanged one and an INFO marker are not")
		void newMarkerReported() throws Exception {
			IMarker old = marker(IMarker.SEVERITY_ERROR, "old problem", "forms/a.frm");
			IMarker info = marker(IMarker.SEVERITY_INFO, "just info", "forms/a.frm");
			IMarker added = marker(IMarker.SEVERITY_ERROR, "Scope \"pricing\" not found", "forms/b.frm");
			service.markerRounds.add(List.of(old, info));
			service.markerRounds.add(List.of(old, info, added));
			String result = move("scope", "pricing", "shared");
			assertTrue(result.contains("\"newMarkers\":[{\"solution\":\"main\",\"path\":\"forms/b.frm\",\"line\":-1,"
					+ "\"severity\":\"ERROR\",\"message\":\"Scope \\\"pricing\\\" not found\"}],\"newMarkerCount\":1"), result);
			assertTrue(result.contains("\"warning\":\"The move introduced 1 new problem marker(s); see newMarkers.\""), result);
			assertTrue(result.startsWith("{\"status\":\"ok\""), result);
		}

		@Test
		@DisplayName("no new markers means no newMarkers or warning in the result")
		void noNewMarkers() throws Exception {
			IMarker old = marker(IMarker.SEVERITY_WARNING, "old", "forms/a.frm");
			service.markerRounds.add(List.of(old));
			service.markerRounds.add(List.of(old));
			String result = move("scope", "pricing", "shared");
			assertFalse(result.contains("newMarkers"), result);
			assertFalse(result.contains("warning"), result);
		}

		@Test
		@DisplayName("a quote or a control character in a name is escaped in the JSON result")
		void jsonEscaping() throws Exception {
			// the control character sits inside the name: the service trims leading/trailing ones
			when(files.exists("orders/a\"b\u0001c.js")).thenReturn(true);
			when(files.move("orders/a\"b\u0001c.js", "shared/a\"b\u0001c.js")).thenReturn(true);
			String result = move("scope", "a\"b\u0001c", "shared");
			assertTrue(result.contains("\"moved\":\"a\\\"b\\u0001c\""), result);
		}
	}

	/** A media owned by {@code owner}, found in the flattened solution and as editing node of the owner project. */
	private Media media(String name, Solution owner, ServoyProject ownerProject) {
		Media m = mock(Media.class);
		UUID uuid = UUID.randomUUID();
		when(m.getName()).thenReturn(name);
		when(m.getUUID()).thenReturn(uuid);
		when(m.getRootObject()).thenReturn(owner);
		when(m.getTypeID()).thenReturn(Integer.valueOf(IRepository.MEDIA));
		when(m.acceptVisitor(any())).thenAnswer(inv -> ((IPersistVisitor)inv.getArgument(0)).visit(m));
		when(flattened.getMedia(name)).thenReturn(m);
		when(ownerProject.getEditingPersist(uuid)).thenReturn(m);
		return m;
	}

	@Nested
	class MediaMoves {
		@Test
		@DisplayName("a media move duplicates into the destination, rewrites references to the duplicate and deletes the source")
		void mediaMove() throws Exception {
			Media logo = media("logo.png", ordersSolution, ordersProject);
			Form user = referrer("header", mainSolution, logo);
			Media duplicate = mock(Media.class);
			UUID duplicateUuid = UUID.randomUUID();
			when(duplicate.getUUID()).thenReturn(duplicateUuid);
			service.mediaDuplicate = duplicate;

			String result = move("media", "logo.png", "shared");

			assertTrue(result.startsWith("{\"status\":\"ok\",\"moved\":\"logo.png\",\"persistType\":\"media\""), result);
			assertEquals(sharedProject, service.duplicatedInto, "the duplicate must be created in the destination");
			verify(ordersProject).saveEditingSolutionNodes(new IPersist[] { duplicate }, true, false);
			verify(user).setProperty("extendsID", duplicateUuid.toString());
			assertEquals(logo, service.deletedMedia, "the source media must be deleted");
			assertEquals(ordersProject, service.deletedFrom, "the source media is deleted from its own project");
			assertFalse(service.resetCalled, "a media gets a duplicate, not a UUID reset");
			assertTrue(result.contains("\"orders/medias/logo.png -> shared/medias/logo.png\""), result);
		}

		@Test
		@DisplayName("a media with the same name in the destination is a clash and nothing is duplicated")
		void mediaNameClash() {
			media("logo.png", ordersSolution, ordersProject);
			Media existing = mock(Media.class);
			when(existing.getName()).thenReturn("logo.png");
			when(existing.getUUID()).thenReturn(UUID.randomUUID());
			when(sharedSolution.getMedias(false)).thenAnswer(inv -> List.of(existing).iterator());
			assertEquals("Error: A media named 'logo.png' already exists in solution 'shared'.", move("media", "logo.png", "shared"));
			assertEquals(null, service.duplicatedInto);
		}

		@Test
		@DisplayName("a media that could not be duplicated fails the move and the source is not deleted")
		void mediaDuplicateFails() {
			media("logo.png", ordersSolution, ordersProject);
			String result = move("media", "logo.png", "shared");
			assertTrue(result.startsWith("Error: Moving media 'logo.png' from 'orders' to 'shared' failed:"), result);
			assertEquals(null, service.deletedMedia, "the source must stay when the duplicate failed");
		}
	}

	/** A persist of {@code type} in {@code referrerSolution} with a string property {@code property} = {@code value}. */
	private IPersist nameReferrer(int type, String name, Solution referrerSolution, String property, String value) {
		com.servoy.j2db.persistence.AbstractBase p = mock(Form.class);
		when(((Form)p).getName()).thenReturn(name);
		when(p.getUUID()).thenReturn(UUID.randomUUID());
		when(p.getRootObject()).thenReturn(referrerSolution);
		when(p.getTypeID()).thenReturn(Integer.valueOf(type));
		when(p.getProperty(property)).thenReturn(value);
		ContentSpec.Element element = mock(ContentSpec.Element.class);
		when(element.getName()).thenReturn(property);
		when(element.getTypeID()).thenReturn(Integer.valueOf(IRepository.STRING));
		when(contentSpec.getPropertiesForObjectType(type)).thenAnswer(inv -> List.of(element).iterator());
		when(referrerSolution.acceptVisitor(any())).thenAnswer(inv -> ((IPersistVisitor)inv.getArgument(0)).visit(p));
		return p;
	}

	@Nested
	class VisibilityEdgeCases {
		@ParameterizedTest
		@ValueSource(strings = { "orders_to_items.qty", "customer.orders_to_items.qty" })
		@DisplayName("a relation used by name in a dataProviderID of an invisible module refuses the move")
		void relationByNameInDataProvider(String dataProvider) {
			com.servoy.j2db.persistence.Relation relation = mock(com.servoy.j2db.persistence.Relation.class);
			UUID uuid = UUID.randomUUID();
			when(relation.getName()).thenReturn("orders_to_items");
			when(relation.getUUID()).thenReturn(uuid);
			when(relation.getRootObject()).thenReturn(ordersSolution);
			when(relation.acceptVisitor(any())).thenAnswer(inv -> ((IPersistVisitor)inv.getArgument(0)).visit(relation));
			when(flattened.getRelation("orders_to_items")).thenReturn(relation);
			when(ordersProject.getEditingPersist(uuid)).thenReturn(relation);
			nameReferrer(IRepository.FORMS, "itemList", otherSolution, "dataProviderID", dataProvider);

			String result = move("relation", "orders_to_items", "shared");

			assertTrue(result.startsWith("Error: Cannot move relation 'orders_to_items'"), result);
			assertTrue(result.contains("other (form 'itemList' (dataProviderID))"), result);
			assertFalse(service.ranInWorkspace);
		}

		@Test
		@DisplayName("the source solution itself counts as a referrer when it does not include the destination")
		void sourceSolutionAsReferrer() {
			Form moved = form("base", otherSolution, otherProject);
			referrer("child", otherSolution, moved);
			String result = move("form", "base", "shared");
			assertTrue(result.startsWith("Error: Cannot move form 'base' from 'other' to 'shared'"), result);
			assertTrue(result.contains("other (form 'child' (extendsID))"), result);
		}

		@Test
		@DisplayName("the moved item's own descendants are not referrers")
		void ownDescendantsAreNotReferrers() {
			// built by hand (not form(...)): its acceptVisitor must visit a descendant as well
			Form moved = mock(Form.class);
			UUID movedUuid = UUID.randomUUID();
			when(moved.getName()).thenReturn("base");
			when(moved.getUUID()).thenReturn(movedUuid);
			when(moved.getRootObject()).thenReturn(otherSolution);
			when(moved.getParent()).thenReturn(otherSolution);
			when(flattened.getForm("base")).thenReturn(moved);
			when(otherProject.getEditingPersist(movedUuid)).thenReturn(moved);
			// a descendant of the moved form whose ELEMENTS property points at the form itself: part of the item, not a caller
			Form part = mock(Form.class);
			when(part.getUUID()).thenReturn(UUID.randomUUID());
			when(part.getRootObject()).thenReturn(otherSolution);
			when(part.getTypeID()).thenReturn(Integer.valueOf(IRepository.FORMS));
			String movedId = movedUuid.toString();
			when(part.getProperty("extendsID")).thenReturn(movedId);
			// without the descendant skip, this ELEMENTS property would make 'part' an (invisible) referrer
			ContentSpec.Element element = mock(ContentSpec.Element.class);
			when(element.getName()).thenReturn("extendsID");
			when(element.getTypeID()).thenReturn(Integer.valueOf(IRepository.ELEMENTS));
			when(contentSpec.getPropertiesForObjectType(IRepository.FORMS)).thenAnswer(inv -> List.of(element).iterator());
			IPersistVisitor[] seen = new IPersistVisitor[1];
			when(moved.acceptVisitor(any())).thenAnswer(inv -> {
				seen[0] = inv.getArgument(0);
				seen[0].visit(moved);
				return seen[0].visit(part);
			});
			when(otherSolution.acceptVisitor(any())).thenAnswer(inv -> ((IPersistVisitor)inv.getArgument(0)).visit(part));
			formFiles(moved, "other");
			assertTrue(move("form", "base", "shared").startsWith("{\"status\":\"ok\""));
		}
	}
}
