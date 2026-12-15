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
package com.servoy.eclipse.developer.mcp.integration;

import com.servoy.eclipse.developer.mcp.McpToolResult;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.swt.widgets.Display;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.core.ServoyModelManager;
import com.servoy.eclipse.developer.mcp.integration.utils.TestUtilitiesClassCopy;
import com.servoy.eclipse.developer.mcp.servers.ServoyIdeServer;
import com.servoy.eclipse.developer.mcp.services.IdeStateService;
import com.servoy.eclipse.developer.mcp.services.MarkdownService;
import com.servoy.eclipse.developer.mcp.services.ProjectService;
import com.servoy.eclipse.developer.mcp.services.ServoyScriptResolver;
import com.servoy.eclipse.developer.mcp.services.WorkspaceService;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.j2db.util.UUID;

/**
 * Integration tests for SVY-21355: MCP submodule script resolution.
 * <p>
 * Tests the {@link ServoyScriptResolver} behavior via {@link ServoyIdeServer}
 * tools ({@code getSource}, {@code getClassOutline}, {@code getFilteredSource},
 * {@code getFileOutline}) in a multi-module workspace: an active solution with
 * a declared submodule.
 * <p>
 * Acceptance criteria tested:
 * <ul>
 * <li>AC1/AC2: getSource/getClassOutline/getFilteredSource resolve scripts in
 * submodules without explicit moduleName</li>
 * <li>AC3: getFileOutline fallback finds forms/myform.js when called with just
 * myform.js</li>
 * <li>AC4/AC5: Error messages list all modules searched and mention both forms/
 * and scopes/</li>
 * <li>AC6: Explicit moduleName prevents module iteration</li>
 * <li>AC7: Script in active project found without module iteration (active
 * project searched first)</li>
 * </ul>
 * <p>
 * Runs as a JUnit Plug-in test via {@code eclipse-pde_runJUnitPluginTestClass}.
 */
public class ServoyScriptResolverIntegrationTest extends TestUtilitiesClassCopy {

	private static final String TEST_SOLUTION = "test_resolver_suite";
	private static final String TEST_MODULE = "test_resolver_module";
	private static final String SERVOY_RESOURCES = "servoy_resources";

	private static final String ACTIVE_FORM_NAME = "activeForm";
	private static final String ACTIVE_FORM_SCRIPT = "function onShow(event) {\n" //
			+ "\treturn 'active';\n" //
			+ "}\n";

	private static final String MODULE_FORM_NAME = "moduleForm";
	private static final String MODULE_FORM_SCRIPT = "function onLoad(event) {\n" //
			+ "\tvar x = 42;\n" //
			+ "\treturn x;\n" //
			+ "}\n" //
			+ "\n" //
			+ "function calculate(a, b) {\n" //
			+ "\treturn a + b;\n" //
			+ "}\n";

	private static final String MODULE_SCOPE_NAME = "moduleUtils";
	private static final String MODULE_SCOPE_SCRIPT = "function helper() {\n" //
			+ "\treturn 'help';\n" //
			+ "}\n";

	private ServoyIdeServer server;
	private ServoyProject activeProject;

	public ServoyScriptResolverIntegrationTest() {
		super(TEST_SOLUTION, SERVOY_RESOURCES);
	}

	@BeforeAll
	public static void deleteProjectsBeforeClass() throws Exception
	{
		deleteProjects(TEST_SOLUTION, TEST_MODULE, SERVOY_RESOURCES);
		waitForWorkspaceBuildJobs();
	}

	@BeforeEach
	public void setUp() throws Exception {
		server = new ServoyIdeServer(new ProjectService(), new WorkspaceService(), new MarkdownService(),
				new IdeStateService());

		assertNotNull(Display.getDefault(), "No Display available - test requires a running Eclipse UI");

		waitForAppServer();
		ensureMultiModuleWorkspace();
		ensureActiveProject();

		activeProject = ServoyModelManager.getServoyModelManager().getServoyModel().getActiveProject();
		assertNotNull(activeProject, "Active project required");

		writeProjectFileInWorkspaceRun(activeProject.getProject(), "forms/" + ACTIVE_FORM_NAME + ".js", ACTIVE_FORM_SCRIPT);

		IProject moduleProject = ResourcesPlugin.getWorkspace().getRoot().getProject(TEST_MODULE);
		writeProjectFileInWorkspaceRun(moduleProject, "forms/" + MODULE_FORM_NAME + ".js", MODULE_FORM_SCRIPT);
		writeProjectFileInWorkspaceRun(moduleProject, "scopes/" + MODULE_SCOPE_NAME + ".js", MODULE_SCOPE_SCRIPT);
	}

	@AfterEach
	public void tearDown() {
	}

	// -----------------------------------------------------------------------
	// AC7: Script in active project found first (no module iteration needed)
	// -----------------------------------------------------------------------

	@Test
	public void testGetSource_resolvesActiveProjectFormWithoutModuleName() {
		String result = server.getSource(ACTIVE_FORM_NAME, null);

		assertNotNull(result);
		assertTrue(result.contains("function onShow"), "Should resolve the active project's form script: " + result);
	}

	@Test
	public void testGetClassOutline_resolvesActiveProjectForm() {
		String result = McpToolResult.textOf(server.getClassOutline(ACTIVE_FORM_NAME, null));

		assertNotNull(result);
		assertTrue(result.contains("onShow"), "Should list onShow function: " + result);
	}

	// -----------------------------------------------------------------------
	// AC1/AC2: getSource/getClassOutline/getFilteredSource resolve submodule
	// scripts
	// -----------------------------------------------------------------------

	@Test
	public void testGetSource_resolvesModuleFormWithoutModuleName() {
		String result = server.getSource(MODULE_FORM_NAME, null);

		assertNotNull(result);
		assertTrue(result.contains("function onLoad") && result.contains("function calculate"),
				"Should resolve the module's form script: " + result);
	}

	@Test
	public void testGetSource_resolvesModuleScopeWithoutModuleName() {
		String result = server.getSource(MODULE_SCOPE_NAME, null);

		assertNotNull(result);
		assertTrue(result.contains("function helper"), "Should resolve the module's scope script: " + result);
	}

	@Test
	public void testGetClassOutline_resolvesModuleFormWithoutModuleName() {
		String result = McpToolResult.textOf(server.getClassOutline(MODULE_FORM_NAME, null));

		assertNotNull(result);
		assertTrue(result.contains("onLoad"), "Outline should list onLoad: " + result);
		assertTrue(result.contains("calculate"), "Outline should list calculate: " + result);
	}

	@Test
	public void testGetFilteredSource_resolvesModuleFormWithoutModuleName() {
		String result = server.getFilteredSource(MODULE_FORM_NAME, "calculate", null, null);

		assertNotNull(result);
		assertTrue(result.contains("function calculate") || result.contains("calculate"),
				"Should contain expanded calculate function: " + result);
	}

	// -----------------------------------------------------------------------
	// AC3: getFileOutline fallback finds forms/myform.js with just "myform.js"
	// -----------------------------------------------------------------------

	@Test
	public void testGetFileOutline_fallbackFindsFormScript() {
		String result = McpToolResult.textOf(server.getFileOutline(TEST_SOLUTION, ACTIVE_FORM_NAME + ".js"));

		assertNotNull(result);
		assertTrue(result.contains("onShow"), "Should find the form script via fallback: " + result);
	}

	@Test
	public void testGetFileOutline_fallbackWithFullPath() {
		String result = McpToolResult.textOf(server.getFileOutline(TEST_SOLUTION, "forms/" + ACTIVE_FORM_NAME + ".js"));

		assertNotNull(result);
		assertTrue(result.contains("onShow"), "Should find the form script with full path: " + result);
	}

	// -----------------------------------------------------------------------
	// AC4/AC5: Error messages list all modules searched and mention forms/ and
	// scopes/
	// -----------------------------------------------------------------------

	@Test
	public void testGetSource_notFound_errorListsModulesSearched() {
		String result = server.getSource("nonExistentScript_" + System.currentTimeMillis(), null);

		assertNotNull(result);
		assertTrue(result.contains("not found") || result.contains("Not found"),
				"Error should mention 'not found': " + result);
		assertTrue(result.contains("forms/"), "Error should mention forms/: " + result);
		assertTrue(result.contains("scopes/"), "Error should mention scopes/: " + result);
	}

	@Test
	public void testGetSource_notFound_errorListsModuleName() {
		String result = server.getSource("nonExistentScript_" + System.currentTimeMillis(), null);

		assertNotNull(result);
		assertTrue(result.contains(TEST_MODULE) || result.contains("modules"),
				"Error should list module names searched: " + result);
	}

	// -----------------------------------------------------------------------
	// AC6: Explicit moduleName prevents module iteration
	// -----------------------------------------------------------------------

	@Test
	public void testGetSource_explicitModuleName_onlySearchesThatModule() {
		String result = server.getSource(MODULE_FORM_NAME, TEST_MODULE);

		assertNotNull(result);
		assertTrue(result.contains("function onLoad"),
				"Should resolve the module form with explicit moduleName: " + result);
	}

	@Test
	public void testGetSource_explicitModuleName_doesNotFallbackToOtherModules() {
		String result = server.getSource(ACTIVE_FORM_NAME, TEST_MODULE);

		assertNotNull(result);
		assertTrue(result.contains("not found") || result.contains("Not found"),
				"Should NOT find active project's form in the module: " + result);
	}

	@Test
	public void testGetClassOutline_explicitModuleName_preventsIteration() {
		String result = McpToolResult.textOf(server.getClassOutline(ACTIVE_FORM_NAME, TEST_MODULE));

		assertNotNull(result);
		assertTrue(result.contains("not found") || result.contains("Not found"),
				"Should return not-found for active form when searching only in module: " + result);
	}

	@Test
	public void testGetSource_explicitNonExistentModule_returnsNotFound() {
		String result = server.getSource(MODULE_FORM_NAME, "noSuchModule_" + System.currentTimeMillis());

		assertNotNull(result);
		assertTrue(result.contains("not found") || result.contains("Not found"),
				"Should indicate not found for non-existent module: " + result);
	}

	private void ensureMultiModuleWorkspace() throws Exception {
		ensureSolutionInWorkspace(TEST_MODULE, UUID.randomUUID().toString(), SERVOY_RESOURCES, null, null);
		ensureTestSolutionInWorkspace(new String[] { TEST_MODULE }, null);
	}

}
