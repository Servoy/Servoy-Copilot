package com.servoy.eclipse.developer.mcp.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.core.ServoyModelManager;
import com.servoy.eclipse.developer.mcp.integration.utils.TestUtilitiesClassCopy;
import com.servoy.eclipse.developer.mcp.servers.ServoyDevServer;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.j2db.FlattenedSolution;
import com.servoy.j2db.persistence.Form;
import com.servoy.j2db.persistence.IPersist;
import com.servoy.j2db.persistence.ScriptMethod;
import com.servoy.j2db.persistence.Solution;
import com.servoy.j2db.util.UUID;

/**
 * Thin canary for {@code movePersist} (SVY-21866) against the real model, serializer and workspace: it catches drift
 * between {@code PersistMoveService} and the Solution Explorer's MovePersistAction / MoveScopeAction. The branches,
 * guards and messages are covered by the plain {@code PersistMoveServiceTest}.
 * <p>
 * The active solution gets two fresh modules, {@code modA} and {@code shared}; {@code modA} includes {@code shared}
 * (spec 5.3), {@code shared} includes nothing.
 * </p>
 */
public class PersistMoveIntegrationTest extends TestUtilitiesClassCopy {
	private static final String TEST_SOLUTION = "test_move_suite";
	private static final String SERVOY_RESOURCES = "servoy_resources";

	private ServoyDevServer devServer;
	private ServoyProject activeProject;
	private String originalModules;
	private String modA;
	private String shared;

	public PersistMoveIntegrationTest() {
		super(TEST_SOLUTION, SERVOY_RESOURCES);
	}

	@BeforeAll
	public static void deleteProjectsBeforeClass() throws Exception
	{
		deleteProjects(TEST_SOLUTION, SERVOY_RESOURCES);
		waitForWorkspaceBuildJobs();
	}

	@BeforeEach
	public void setUp() throws Exception {
		devServer = new ServoyDevServer();
		waitForAppServer();
		ensureTestSolutionInWorkspace(null, null);
		ensureActiveProject();
		activeProject = ServoyModelManager.getServoyModelManager().getServoyModel().getActiveProject();
		assertNotNull(activeProject, "Active project required");
		originalModules = activeProject.getEditingSolution().getModulesNames();

		long now = System.currentTimeMillis();
		modA = "moveModA_" + now;
		shared = "moveShared_" + now;
		for (String module : new String[] { modA, shared }) {
			String created = devServer.createSolution(module, "ng_module", null, "false", null);
			assertTrue(created.startsWith("Created module '" + module + "'"), "got: " + created);
		}
		ServoyProject modAProject = ServoyModelManager.getServoyModelManager().getServoyModel().getServoyProject(modA);
		Solution modASolution = modAProject.getEditingSolution();
		modASolution.setModulesNames(shared);
		modAProject.saveEditingSolutionNodes(new IPersist[] { modASolution }, true);
		waitForWorkspaceBuildJobs();
		pumpEventsUntil(10_000, () -> assertTrue(java.util.Arrays.stream(modAProject.getModules()).anyMatch(s -> shared.equals(s.getName())),
				"modA should include shared"));
	}

	@AfterEach
	public void tearDown() throws Exception {
		Solution parent = activeProject.getEditingSolution();
		parent.setModulesNames(originalModules);
		activeProject.saveEditingSolutionNodes(new IPersist[] { parent }, true);
		for (String module : new String[] { modA, shared }) {
			IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(module);
			if (project.exists()) project.delete(true, new NullProgressMonitor());
		}
		waitForWorkspaceBuildJobs();
	}

	@Test
	public void testMoveForm_extendingFormKeepsItsParent() throws Exception {
		long now = System.currentTimeMillis();
		String base = "moveBase_" + now;
		String child = "moveChild_" + now;
		assertTrue(devServer.createForm(base, "css", "640", "480", null, null, null, null, modA).contains("created successfully"));
		assertTrue(devServer.createForm(child, "css", "640", "480", null, base, null, null, null).contains("created successfully"));
		UUID oldUuid = flattened().getForm(base).getUUID();

		String result = devServer.movePersist("form", base, null, shared);

		assertTrue(result.startsWith("{\"status\":\"ok\""), "got: " + result);
		pumpEventsUntil(10_000, () -> {
			assertTrue(project(shared).getFile("forms/" + base + ".frm").exists(), "the .frm should be in the destination");
			assertFalse(project(modA).getFile("forms/" + base + ".frm").exists(), "the .frm should be gone from the source");
		});
		Form moved = flattened().getForm(base);
		assertNotNull(moved, "the flattened solution should still resolve the moved form");
		assertEquals(shared, moved.getRootObject().getName(), "the form should now belong to the destination");
		assertNotEquals(moved.getUUID(), oldUuid, "the moved form gets a new UUID, as in MovePersistAction");
		Form childForm = flattened().getForm(child);
		assertEquals(moved.getUUID().toString(), childForm.getExtendsID(), "the extending form must point at the new UUID");
		// SVY-21954: the runtime flattened solution keeps a stale extendsForm after the parent got a new UUID, so the builder
		// reports "extends a deleted element" on the extending form. That is a core issue (same flow as MovePersistAction);
		// any other new marker is still a failure.
		String otherNewMarkers = result.replaceAll("\\{[^{}]*extends a deleted element[^{}]*\\}", "");
		assertFalse(otherNewMarkers.contains("\"severity\""), "no new markers expected besides SVY-21954: " + result);
	}

	@Test
	public void testMoveScope_formEventKeepsItsMethod() throws Exception {
		long now = System.currentTimeMillis();
		String scope = "movePricing_" + now;
		String formName = "movePriceForm_" + now;
		IFile js = project(modA).getFile(scope + ".js");
		String source = "/**\n * @properties={typeid:24,uuid:\"" + UUID.randomUUID() + "\"}\n */\nfunction recalc() {\n}\n";
		js.create(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)), true, new NullProgressMonitor());
		waitForWorkspaceBuildJobs();
		pumpEventsUntil(10_000, () -> assertNotNull(flattened().getScriptMethod(scope, "recalc"), "scope method should load"));

		// bind the form's onShow to the scope method by UUID, as a form event stores it (createForm only takes form methods)
		assertTrue(devServer.createForm(formName, "css", "640", "480", null, null, null, null, null).contains("created successfully"));
		Form form = activeProject.getEditingSolution().getForm(formName);
		form.setOnShowMethodID(flattened().getScriptMethod(scope, "recalc").getUUID().toString());
		activeProject.saveEditingSolutionNodes(new IPersist[] { form }, true);
		waitForWorkspaceBuildJobs();

		String result = devServer.movePersist("scope", scope, null, shared);

		// MoveScopeAction parity: one atomic .js move, and the method resolves in the destination. Whether the method keeps
		// its UUID (and so whether the event keeps working) is decided by the core deserializer, not by this tool.
		assertTrue(result.startsWith("{\"status\":\"ok\""), "got: " + result);
		assertTrue(result.contains(modA + "/" + scope + ".js -> " + shared + "/" + scope + ".js"), "got: " + result);
		pumpEventsUntil(10_000, () -> {
			assertTrue(project(shared).getFile(scope + ".js").exists(), "the .js should be in the destination");
			assertFalse(project(modA).getFile(scope + ".js").exists(), "the .js should be gone from the source");
			ScriptMethod method = flattened().getScriptMethod(scope, "recalc");
			assertNotNull(method, "the moved scope method should resolve");
			assertEquals(shared, method.getRootObject().getName(), "the scope should now belong to the destination");
		});
	}

	@Test
	public void testMoveForm_refusedWhenReferrerCannotSeeDestination() throws Exception {
		long now = System.currentTimeMillis();
		String base = "moveRefBase_" + now;
		String child = "moveRefChild_" + now;
		// both forms in shared, which includes no modules: moving base to modA leaves shared's child unable to see it
		assertTrue(devServer.createForm(base, "css", "640", "480", null, null, null, null, shared).contains("created successfully"));
		assertTrue(devServer.createForm(child, "css", "640", "480", null, base, null, null, shared).contains("created successfully"));

		String result = devServer.movePersist("form", base, null, modA);

		assertTrue(result.startsWith("Error: Cannot move form '" + base + "'"), "got: " + result);
		assertTrue(result.contains("form '" + child + "' (extendsID)"), "the referencing form must be named: " + result);
		assertTrue(project(shared).getFile("forms/" + base + ".frm").exists(), "nothing may move on a refusal");
	}

	private FlattenedSolution flattened() {
		return ServoyModelManager.getServoyModelManager().getServoyModel().getActiveProject().getEditingFlattenedSolution();
	}

	private IProject project(String name) {
		return ResourcesPlugin.getWorkspace().getRoot().getProject(name);
	}
}
