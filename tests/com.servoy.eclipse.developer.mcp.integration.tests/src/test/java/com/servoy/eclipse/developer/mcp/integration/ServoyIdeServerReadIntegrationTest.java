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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.NullProgressMonitor;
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
import com.servoy.eclipse.developer.mcp.services.WorkspaceService;
import com.servoy.eclipse.model.nature.ServoyProject;

/**
 * Integration tests for the ServoyIdeServer read/navigation tools that need a
 * live Eclipse workspace and (for {@code getSource}) an active Servoy solution:
 * {@code getSource}, {@code getFileOutline}, {@code readFunction},
 * {@code readFileRanges}, {@code readFileContext}, {@code searchAndReplace},
 * {@code openProject} and {@code getConsoleOutput}.
 * <p>
 * The tools are backed by {@code ServoyScriptResolver} (DLTK-aware),
 * {@code WorkspaceService} (IFile access) and {@code ProjectService}
 * (ResourcesPlugin project import), so a running Eclipse workbench is required.
 * This runs as a JUnit Plug-in test. The active-solution bootstrap mirrors
 * {@link CreateArtifactsIntegrationTest}; the plain workspace/file assertions
 * mirror {@link ServoyIdeServerWorkspaceIntegrationTest}.
 */
public class ServoyIdeServerReadIntegrationTest extends TestUtilitiesClassCopy {

	private static final String TEST_SOLUTION = "test_ide_read_suite";
	private static final String SERVOY_RESOURCES = "servoy_resources";

	private static final String FORM_NAME = "readTestForm";
	private static final String FORM_SCRIPT = "function onLoad(event) {\n" //
			+ "\tvar total = compute(1, 2);\n" //
			+ "\treturn total;\n" //
			+ "}\n" //
			+ "\n" //
			+ "function compute(a, b) {\n" //
			+ "\tvar sum = a + b;\n" //
			+ "\treturn sum;\n" //
			+ "}\n";

	private ServoyIdeServer server;
	private ServoyProject activeProject;

	public ServoyIdeServerReadIntegrationTest() {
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
		server = new ServoyIdeServer(new ProjectService(), new WorkspaceService(), new MarkdownService(),
				new IdeStateService());

		assertNotNull(Display.getDefault(), "No Display available - test requires a running Eclipse UI");

		waitForAppServer();
		ensureTestSolutionInWorkspace(null, null);
		ensureActiveProject();

		activeProject = ServoyModelManager.getServoyModelManager().getServoyModel().getActiveProject();
		assertNotNull(activeProject, "Active project required");

		// A JS form script for getSource / getFileOutline / readFunction.
		writeProjectFileInWorkspaceRun(activeProject.getProject(), "forms/" + FORM_NAME + ".js", FORM_SCRIPT);
	}

	@AfterEach
	public void tearDown() {
		// leave the shared solution project in place for reuse by other suites;
		// only remove the transient imported project (handled in that test).
	}

	// -----------------------------------------------------------------------
	// getSource (Servoy scope/form scriptfile resolution)
	// -----------------------------------------------------------------------

	@Test
	public void testGetSource_resolvesFormScript() {
		String result = server.getSource(FORM_NAME, null);

		assertNotNull(result);
		assertTrue(result.contains("function onLoad") && result.contains("function compute"),
				"getSource should return the form script body: " + result);
	}

	@Test
	public void testGetSource_unknownName_returnsNotFound() {
		String result = server.getSource("no_such_form_" + System.currentTimeMillis(), null);

		assertNotNull(result);
		assertTrue(result.contains("not found"), "Should indicate the script was not found: " + result);
	}

	@Test
	public void testGetSource_blankName_throws() {
		RuntimeException e = assertThrows(RuntimeException.class, () -> server.getSource("   ", null));
		assertTrue(e.getMessage() != null && e.getMessage().contains("name"),
				"Message should mention 'name' is required: " + e.getMessage());
	}

	// -----------------------------------------------------------------------
	// getFileOutline + readFunction
	// -----------------------------------------------------------------------

	@Test
	public void testGetFileOutline_listsFunctions() {
		String result = McpToolResult.textOf(server.getFileOutline(TEST_SOLUTION, "forms/" + FORM_NAME + ".js"));

		assertNotNull(result);
		assertTrue(result.contains("onLoad"), "Outline should list onLoad: " + result);
		assertTrue(result.contains("compute"), "Outline should list compute: " + result);
	}

	@Test
	public void testReadFunction_returnsFunctionBody() {
		String result = server.readFunction(TEST_SOLUTION, "forms/" + FORM_NAME + ".js", "compute");

		assertNotNull(result);
		assertTrue(result.contains("function compute"), "Should return the compute function: " + result);
		assertTrue(result.contains("var sum = a + b"), "Should include the function body: " + result);
		assertFalse(result.contains("compute(1, 2)"), "Should not include the other function body: " + result);
	}

	// -----------------------------------------------------------------------
	// readFileRanges + readFileContext
	// -----------------------------------------------------------------------

	@Test
	public void testReadFileRanges_returnsRequestedWindow() {
		String result = McpToolResult.textOf(server.readFileRanges(TEST_SOLUTION, "forms/" + FORM_NAME + ".js", "1-1,6-6"));

		assertNotNull(result);
		assertTrue(result.contains("Lines 1-1"), "Range header should be present: " + result);
		assertTrue(result.contains("function onLoad"), "First range should contain onLoad declaration: " + result);
		assertTrue(result.contains("function compute"), "Second range should contain compute declaration: " + result);
	}

	@Test
	public void testReadFileContext_returnsWindowAroundCenter() {
		String result = McpToolResult.textOf(server.readFileContext(TEST_SOLUTION, "forms/" + FORM_NAME + ".js", "2", "1"));

		assertNotNull(result);
		assertTrue(result.contains("Center line: 2"), "Should report the center line: " + result);
		assertTrue(result.contains("compute(1, 2)"), "Window should include the compute call on line 2: " + result);
	}

	// -----------------------------------------------------------------------
	// searchAndReplace
	// -----------------------------------------------------------------------

	@Test
	public void testSearchAndReplace_replacesTextInFile() throws Exception {
		String fileName = "search_target_" + System.currentTimeMillis() + ".txt";
		String unique = "REPLACEME_" + System.currentTimeMillis();
		writeProjectFileInWorkspaceRun(activeProject.getProject(), fileName, "alpha " + unique + " omega\n");

		String result = McpToolResult.textOf(server.searchAndReplace(unique, "DONE", "*.txt"));

		assertNotNull(result);
		assertTrue(result.contains("replacement"), "Should report replacements: " + result);

		IFile file = activeProject.getProject().getFile(fileName);
		String content = readFileContent(file);
		assertTrue(content.contains("DONE"), "File should contain the replacement text: " + content);
		assertFalse(content.contains(unique), "File should no longer contain the original text: " + content);
	}

	@Test
	public void testSearchAndReplace_noMatch_returnsMessage() {
		String result = McpToolResult.textOf(server.searchAndReplace("no_such_text_" + System.currentTimeMillis(), "x", "*.txt"));

		assertNotNull(result);
		assertTrue(result.contains("No matches found"), "Should report no matches: " + result);
	}

	// -----------------------------------------------------------------------
	// openProject
	// -----------------------------------------------------------------------

	@Test
	public void testOpenProject_importsDirectory() throws Exception {
		String projectName = "imported_ide_read_" + System.currentTimeMillis();
		File dir = new File(System.getProperty("java.io.tmpdir"), projectName);
		assertTrue(dir.mkdirs() || dir.isDirectory(), "Test dir should be creatable");

		try {
			String result = server.openProject(dir.getAbsolutePath());

			assertNotNull(result);
			assertTrue(result.contains("imported") || result.contains("already"),
					"Should indicate the project was imported/opened: " + result);

			IProject imported = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
			assertTrue(imported.exists(), "Imported project should exist in the workspace");
		} finally {
			IProject imported = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
			if (imported.exists()) {
				imported.delete(false, true, new NullProgressMonitor());
			}
			dir.delete();
		}
	}

	@Test
	public void testOpenProject_missingDirectory_returnsError() {
		String result = server.openProject(
				new File(System.getProperty("java.io.tmpdir"), "does_not_exist_" + System.currentTimeMillis())
						.getAbsolutePath());

		assertNotNull(result);
		assertTrue(result.contains("Error") && result.contains("does not exist"),
				"Should error for missing directory: " + result);
	}

	// -----------------------------------------------------------------------
	// getConsoleOutput (smoke)
	// -----------------------------------------------------------------------

	@Test
	public void testGetConsoleOutput_smoke() {
		String result = server.getConsoleOutput(null, "50", "false", "false");

		assertNotNull(result);
		assertTrue(result.contains("Console Output"), "Should return the console-output header: " + result);
	}

	private String readFileContent(IFile file) throws Exception {
		try (java.io.InputStream in = file.getContents()) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

}
