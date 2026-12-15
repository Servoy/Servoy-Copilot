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

import org.eclipse.e4.core.di.annotations.Creatable;

import com.servoy.eclipse.core.ServoyModelManager;
import com.servoy.eclipse.cypress.services.CypressLoginSupport;
import com.servoy.eclipse.cypress.services.CypressTestDiscoveryService;
import com.servoy.eclipse.cypress.services.FormSpecGenerator;
import com.servoy.eclipse.cypress.services.FormSpecModel;
import com.servoy.eclipse.cypress.services.FormSpecRunner;
import com.servoy.eclipse.cypress.services.ViewportWidths;
import com.servoy.eclipse.developer.mcp.annotations.McpServer;
import com.servoy.eclipse.developer.mcp.annotations.Tool;
import com.servoy.eclipse.developer.mcp.annotations.ToolParam;
import com.servoy.eclipse.developer.mcp.services.FormInteractiveElementsFormatter;
import com.servoy.eclipse.developer.mcp.services.FormInteractiveElementsService;
import com.servoy.eclipse.developer.mcp.services.FormLocatorService;
import com.servoy.eclipse.developer.mcp.services.FormNavigationGraphService;
import com.servoy.eclipse.developer.mcp.services.FormPreviewService;
import com.servoy.eclipse.developer.mcp.services.FormSpecModelBuilder;
import com.servoy.eclipse.developer.mcp.services.JSUnitCoverageService;
import com.servoy.eclipse.developer.mcp.services.JSUnitRunnerService;
import com.servoy.eclipse.developer.mcp.services.NavigationEdge;
import com.servoy.eclipse.developer.mcp.services.NavigationGraph;
import com.servoy.eclipse.developer.mcp.services.ServoySolutionService;
import com.servoy.eclipse.developer.mcp.services.TestFileService;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.model.util.ServoyLog;

/**
 * MCP server for all testing-related tools: JSUnit test running, form preview,
 * and screenshots.
 */
@Creatable
@McpServer(name = "servoy-test")
public class ServoyTestingServer
{
	private final JSUnitRunnerService jsunitRunner;
	private final JSUnitCoverageService coverageService;
	private final FormPreviewService formPreview;
	private final FormSpecGenerator specGenerator;
	private final FormSpecModelBuilder specModelBuilder;
	private final FormSpecRunner specRunner;
	private final FormNavigationGraphService navigationService;
	private final ServoySolutionService solutionService;
	private final FormInteractiveElementsService elementsService;
	private final FormLocatorService locatorService;
	private final CypressLoginSupport loginSupport;
	private final CypressTestDiscoveryService testDiscovery;

	public ServoyTestingServer()
	{
		this(new JSUnitRunnerService(), new JSUnitCoverageService(), new FormPreviewService(), new FormSpecGenerator(), new FormSpecModelBuilder(), new FormSpecRunner(), new FormNavigationGraphService(), new ServoySolutionService(), new FormInteractiveElementsService(), new FormLocatorService(), new CypressLoginSupport(), new CypressTestDiscoveryService());
	}

	/**
	 * Testing constructor: all the collaborators are supplied, so a plain-JUnit test replaces the ones it needs with
	 * mocks (the other ones are real objects, see ServoyTestingServerBuilder in the tests).
	 */
	ServoyTestingServer(JSUnitRunnerService jsunitRunner,
		JSUnitCoverageService coverageService,
		FormPreviewService formPreview,
		FormSpecGenerator specGenerator,
		FormSpecModelBuilder specModelBuilder,
		FormSpecRunner specRunner,
		FormNavigationGraphService navigationService,
		ServoySolutionService solutionService,
		FormInteractiveElementsService elementsService,
		FormLocatorService locatorService,
		CypressLoginSupport loginSupport,
		CypressTestDiscoveryService testDiscovery)
	{
		this.jsunitRunner = jsunitRunner;
		this.coverageService = coverageService;
		this.formPreview = formPreview;
		this.specGenerator = specGenerator;
		this.specModelBuilder = specModelBuilder;
		this.specRunner = specRunner;
		this.navigationService = navigationService;
		this.solutionService = solutionService;
		this.elementsService = elementsService;
		this.locatorService = locatorService;
		this.loginSupport = loginSupport;
		this.testDiscovery = testDiscovery;
	}

	/**
	 * Seam over the static {@link ServoyModelManager} model lookup so unit tests
	 * can substitute a mock {@link com.servoy.eclipse.core.IDeveloperServoyModel}.
	 */
	protected com.servoy.eclipse.core.IDeveloperServoyModel getServoyModel()
	{
		return ServoyModelManager.getServoyModelManager().getServoyModel();
	}

	/**
	 * Seam over the test discovery service so unit tests can supply the discovered spec base names without a
	 * workspace.
	 */
	protected CypressTestDiscoveryService getTestDiscovery()
	{
		return testDiscovery;
	}

	/**
	 * Scans the cypress/support/ directory (recursively) for custom commands and
	 * helper functions. Reads all .js and .ts files (excluding e2e.js/e2e.ts which
	 * are just imports) and returns their content so the AI can use existing
	 * helpers in generated tests.
	 */
	String discoverCypressHelpers(java.nio.file.Path supportDir)
	{
		if (!java.nio.file.Files.exists(supportDir) || !java.nio.file.Files.isDirectory(supportDir))
		{
			return null;
		}
		try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.walk(supportDir))
		{
			StringBuilder sb = new StringBuilder();
			files.filter(p -> {
				if (!java.nio.file.Files.isRegularFile(p))
					return false;
				String name = p.getFileName().toString();
				return (name.endsWith(".js") || name.endsWith(".ts")) && !name.equals("e2e.js") && !name.equals("e2e.ts");
			}).sorted().forEach(p -> {
				try
				{
					String fileContent = java.nio.file.Files.readString(p, java.nio.charset.StandardCharsets.UTF_8);
					// Skip files that only have scaffold comments (no real commands)
					if (fileContent.lines().allMatch(line -> line.isBlank() || line.trim().startsWith("//")))
					{
						return;
					}
					// Show relative path from supportDir for clarity
					String relativeName = supportDir.relativize(p).toString().replace('\\', '/');
					sb.append("// --- ").append(relativeName).append(" ---\n");
					sb.append(fileContent).append("\n\n");
				}
				catch (java.io.IOException e)
				{
					// skip unreadable files
				}
			});
			return sb.toString();
		}
		catch (java.io.IOException e)
		{
			return null;
		}
	}

	@Tool(name = "runJsUnitTests", description = "Runs JSUnit tests for the active Servoy solution and returns pass/fail results with failure traces. " +
		"Use this to verify tests pass after creating or modifying test files, or to identify which tests are currently failing. " +
		"Returns a markdown summary with counts and detailed failure/error traces.", type = "object")
	public String runJsUnitTests(
		@ToolParam(name = "scopeOrAll", description = "What to test: a scope/file name (e.g. 'test_utils' or 'test_utils.js'), a form name (e.g. 'tab1' or 'forms/tab1.js'), a module name (e.g. 'calculations_module'), 'MODULES' to run all tests across every module of the active solution, or 'ALL' to run every test in the active solution itself (its own scopes and forms only, NOT its modules)") String scopeOrAll,
		@ToolParam(name = "timeoutSeconds", description = "Maximum seconds to wait for the test run to complete. Use 60 for a single scope or form, 120 for a full solution run.", type = "integer") int timeoutSeconds)
	{
		try
		{
			return jsunitRunner.runTests(scopeOrAll, timeoutSeconds);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error running JSUnit tests", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "runTestMethod", description = "Runs a single named JSUnit test method in the active Servoy solution and returns its result. " +
		"When scopeOrAll is a form name or a global scope (file) name, ONLY that one test runs (with the setUp/tearDown of its form or scope), " +
		"in about the time of one test plus the fixed client start-up. Always pass scopeOrAll for a single-test run: with 'ALL', no scopeOrAll or a module name, " +
		"the whole solution/module runs and the result is filtered to the named test. " +
		"Use runJsUnitTests to run all tests in a scope.", type = "object")
	public String runTestMethod(
		@ToolParam(name = "testMethodName", description = "Name of the test function to run, e.g. 'testCalculateTax'. Matched exactly (testFoo does not also return testFooBar). Use the exact case: a different case runs the whole scope and filters.") String testMethodName,
		@ToolParam(name = "scopeOrAll", description = "Where the test lives: a form name or a global scope name (e.g. '_baseAPI_test' or '_baseAPI_test.js'). Needed to run only that one test. A module name, 'ALL' or null runs everything in it and filters to the named test.", required = false) String scopeOrAll,
		@ToolParam(name = "timeoutSeconds", description = "Timeout in seconds to wait for the test run to complete.", type = "integer") int timeoutSeconds)
	{
		try
		{
			return jsunitRunner.runTestMethod(testMethodName, scopeOrAll, timeoutSeconds);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error running test method via JSUnit", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "getJSUnitCoverageReport", description = "Reads the latest JSUnit test coverage JSON report and returns a markdown summary of " +
		"covered and uncovered lines per scope and function. Run JSUnit tests first (in debug mode) to generate the report. " +
		"Use this before asking for test suggestions to understand the current coverage state.", type = "object")
	public String getJSUnitCoverageReport(
		@ToolParam(name = "coveragePath", description = "Absolute path to the coverage JSON file. If omitted, uses ${workspace}/jsunit-coverage.json.", required = false) String coveragePath)
	{
		try
		{
			return coverageService.getCoverageReport(coveragePath);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error reading JSUnit coverage report", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "suggestTestsFromCoverage", description = "Reads the latest JSUnit coverage report and returns concrete suggestions for additional " +
		"test cases targeting the least-covered functions. Does NOT write any test files. " +
		"Run JSUnit tests first (in debug mode) to generate the report.", type = "object")
	public String suggestTestsFromCoverage(
		@ToolParam(name = "coveragePath", description = "Absolute path to the coverage JSON file. If omitted, uses ${workspace}/jsunit-coverage.json.", required = false) String coveragePath,
		@ToolParam(name = "maxFunctions", description = "Maximum number of functions to report on, sorted by uncovered line count descending. Default: 20.", type = "integer", required = false) int maxFunctions)
	{
		try
		{
			return coverageService.suggestTests(coveragePath, maxFunctions);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error generating JSUnit test suggestions from coverage", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "showFormInBrowser", description = "DEPRECATED for visual inspection - prefer servoy-form_getFormLayout to see " +
		"how a form looks (it renders design-time with no running client and returns the DOM, resolved styles and a screenshot). " +
		"This tool opens the form in an EXTERNAL browser window (a real popup for a human) and needs the running client; it does " +
		"not return anything the model can inspect. Only use it to open a form in a visible browser for a human, or to prepare a " +
		"Cypress spec. " +
		"Opens a specific Servoy form in an external browser for preview/testing. " +
		"Bypasses authentication and shows the form directly without requiring login. " +
		"Auto-generates a .spec.cy.js (or .spec.cy.ts) test file if one doesn't exist for the form. " + "Returns the URL that was opened.", type = "object")
	public String showFormInBrowser(
		@ToolParam(name = "formName", description = "The name of the form to show in the browser (e.g. 'mainForm', 'orderDetails')") String formName)
	{
		return showFormInBrowser(formName, true);
	}

	public String showFormInBrowser(String formName, boolean openBrowser)
	{
		try
		{
			String result = formPreview.showFormInBrowser(formName, openBrowser);
			if (!result.startsWith("Error") && !specGenerator.specExists(formName,
				getServoyModel().getActiveProject().getSolution().getName()))
			{
				String specResult = generateSpecWithModel(formName, java.util.List.of());
				if (!specResult.startsWith("Error"))
				{
					result += "\n" + specResult;
				}
			}
			return result;
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in showFormInBrowser tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "screenshotForm", description = "DEPRECATED - prefer servoy-form_getFormLayout for verifying how a form looks. " +
		"getFormLayout is faster (no running client, no Cypress), returns the rendered DOM + resolved styles AND an attached " +
		"screenshot image the model can see directly, whereas this tool only writes a PNG to disk and returns its file path. " +
		"Only use screenshotForm when you specifically need the form captured WITH LIVE DATA in the running NG client (which " +
		"getFormLayout, being design-time/data-free, does not show). " +
		"Takes a screenshot of a specific Servoy form rendered in a headless browser (running client + Cypress). " +
		"Bypasses authentication and captures the form as it appears at runtime. Returns the file path of the saved screenshot PNG. " +
		"If the form has property type mismatches that prevent it from rendering, returns a text error listing them instead of taking a screenshot. " +
		"Problem markers on the form's files (unresolved methods, dataproviders, script errors) do not block the screenshot - they are reported as a warning alongside the saved image.", type = "object")
	public String screenshotForm(
		@ToolParam(name = "formName", description = "The name of the form to screenshot (e.g. 'mainForm', 'orderDetails')") String formName,
		@ToolParam(name = "waitSeconds", description = "How many seconds to wait for the form to fully render before taking the screenshot. Use 5 for simple forms, 10 for complex ones.", type = "integer") int waitSeconds)
	{
		try
		{
			return formPreview.screenshotForm(formName, waitSeconds);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in screenshotForm tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "checkNGClientStatus", description = "Checks whether the NG client is currently running and returns the base URL if available. " +
		"Use this before running form tests to verify the runtime is ready.", type = "object")
	public String checkNGClientStatus()
	{
		try
		{
			return formPreview.checkNGClientStatus();
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in checkNGClientStatus tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "testForm", description = "Runs a single-form Cypress spec test in a headless browser. " +
		"The form must have a .spec.cy.js or .spec.cy.ts file in jenkins-custom/e2e-test-scripts/cypress/cy-form/ " +
		"(auto-generated by generateFormSpec or showFormInBrowser if missing). " +
		"This is for FORM TESTS (single form), not E2E tests (use testE2E for multi-form E2E tests). " +
		"Returns pass/fail results for each assertion in the spec. " + "Requires the NG client to be running (use checkNGClientStatus first).", type = "object")
	public String testForm(
		@ToolParam(name = "formName", description = "The name of the form to test (e.g. 'mainForm', 'orderDetails')") String formName)
	{
		try
		{
			if (!specGenerator.specExists(formName,
				getServoyModel().getActiveProject().getSolution().getName()))
			{
				String genResult = generateSpecWithModel(formName, java.util.List.of());
				if (genResult.startsWith("Error"))
					return genResult;
			}
			String result = specRunner.runFormCypressTests(formName, true);
			writeToConsole(result);
			return result;
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in testForm tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "showAndTest", description = "Opens a Servoy form in a visible browser AND runs Cypress spec tests against it. " +
		"Combines showFormInBrowser + testForm: the form is shown in a real browser window " +
		"and assertions from the .spec.cy.js or .spec.cy.ts file are executed. " +
		"Auto-generates the spec file if it doesn't exist. " + "Returns pass/fail results.", type = "object")
	public String showAndTest(
		@ToolParam(name = "formName", description = "The name of the form to show and test (e.g. 'mainForm', 'orderDetails')") String formName)
	{
		try
		{
			if (!specGenerator.specExists(formName,
				getServoyModel().getActiveProject().getSolution().getName()))
			{
				String genResult = generateSpecWithModel(formName, java.util.List.of());
				if (genResult.startsWith("Error"))
					return genResult;
			}
			String result = specRunner.runFormCypressTests(formName, false);
			writeToConsole(result);
			return result;
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in showAndTest tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "listFormTests", description = "Lists the Cypress FORM TESTS (single-form specs: .spec.cy.js / .spec.cy.ts) of the ACTIVE SOLUTION and its modules, found in jenkins-custom/e2e-test-scripts/cypress/cy-form/. Specs of other solutions in that folder are not listed. " +
		"These are single-form tests, NOT the multi-form E2E tests listed by listE2ETests in cypress/e2e/. " +
		"Read-only: it only enumerates the specs; run one with testForm / showAndTest, or all of them with runAllFormTests. " +
		"Returns the form name and the spec file name for each discovered form test. Returns: text, also as structuredContent {directory,tests:[{form,specFile}]}; when there are none the text explains why, without structured data.", type = "object")
	public Object listFormTests()
	{
		try
		{
			java.util.List<String> entries = getTestDiscovery().discoverFormTests(resolveActiveSolutionNames());
			if (entries.isEmpty())
			{
				int all = getTestDiscovery().discoverAllTestForms().size();
				return all == 0 ? noFormTestsMessage() : noFormTestsForActiveSolutionMessage(all);
			}
			String solutionName = resolveActiveSolutionName();
			java.nio.file.Path dir = specGenerator.getFormSpecDir();
			StringBuilder sb = new StringBuilder();
			java.util.List<java.util.Map<String, Object>> tests = new java.util.ArrayList<>();
			sb.append("**Form Tests** (").append(entries.size()).append(" file").append(entries.size() == 1 ? "" : "s")
				.append(")\n\n");
			if (dir != null)
			{
				sb.append("Directory: ").append(dir).append("\n\n");
			}
			for (String entry : entries)
			{
				String specFileName = resolveSpecFileName(entry, solutionName);
				sb.append("- **").append(entry).append("** → `").append(specFileName).append("`\n");
				tests.add(com.servoy.eclipse.developer.mcp.McpToolResult.fields("form", entry, "specFile", specFileName));
			}
			sb.append("\nRun one with testForm / showAndTest, or all with runAllFormTests.");
			return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(sb.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("directory", dir == null ? null : dir.toString(), "tests", tests));
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in listFormTests tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "runAllFormTests", description = "Runs every Cypress FORM TEST of the ACTIVE SOLUTION and its modules (found in jenkins-custom/e2e-test-scripts/cypress/cy-form/) headlessly and returns an aggregate pass/fail report (one section per form). Specs of other solutions in that folder are not run. " +
		"These are single-form tests, NOT the multi-form E2E tests (use testE2E for those); the set is discovered automatically, no list of form names is needed. " +
		"WARNING: the form specs trigger REAL event handlers, which execute for real and CAN CHANGE DATA. " +
		"Requires the NG client to be running (use checkNGClientStatus first).", type = "object")
	public String runAllFormTests()
	{
		try
		{
			java.util.List<String> entries = getTestDiscovery().discoverFormTests(resolveActiveSolutionNames());
			if (entries.isEmpty())
			{
				int all = getTestDiscovery().discoverAllTestForms().size();
				return all == 0 ? noFormTestsMessage() : noFormTestsForActiveSolutionMessage(all);
			}
			String ngStatus = formPreview.checkNGClientStatus();
			if (!ngStatus.startsWith("Servoy Developer is running"))
			{
				return "NG client not running: " + ngStatus +
					"\n\nThe NG client must be running before form tests can be run. Use checkNGClientStatus to verify the runtime is ready.";
			}
			StringBuilder sb = new StringBuilder();
			sb.append("**Run All Form Tests** (").append(entries.size()).append(" form")
				.append(entries.size() == 1 ? "" : "s").append(")\n\n");
			for (String entry : entries)
			{
				String formArg = toFormName(entry);
				sb.append("## ").append(entry).append("\n\n");
				try
				{
					String result = specRunner.runFormCypressTests(formArg, true);
					sb.append(result).append("\n\n");
				}
				catch (Exception e)
				{
					ServoyLog.logError("Error running form test for '" + entry + "'", e);
					sb.append("Error: ").append(e.getMessage()).append("\n\n");
				}
			}
			String aggregate = sb.toString();
			writeToConsole(aggregate);
			return aggregate;
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in runAllFormTests tool", e);
			return "Error: " + e.getMessage();
		}
	}

	/**
	 * The "no form tests" message, naming the cy-form folder. Shared by
	 * {@link #listFormTests()} and {@link #runAllFormTests()}.
	 */
	private String noFormTestsMessage()
	{
		return "No form tests found in " + noFormTestsLocation() + ". Use generateFormSpec to create a form test.";
	}

	private String noFormTestsLocation()
	{
		java.nio.file.Path dir = specGenerator.getFormSpecDir();
		return dir != null ? dir.toString() : "jenkins-custom/e2e-test-scripts/cypress/cy-form/";
	}

	/**
	 * Resolves the active solution name, or null when no active project/solution is
	 * available. Used to resolve the on-disk spec file for a discovered entry.
	 */
	private String resolveActiveSolutionName()
	{
		try
		{
			ServoyProject activeProject = getServoyModel().getActiveProject();
			if (activeProject != null && activeProject.getSolution() != null)
			{
				return activeProject.getSolution().getName();
			}
		}
		catch (Exception e)
		{
			// fall through: no solution name available
		}
		return null;
	}

	/**
	 * The active solution and its modules, by name. Empty when there is no active project, so no spec is in scope.
	 * Used to keep only the form tests that belong to the active solution.
	 */
	private java.util.List<String> resolveActiveSolutionNames()
	{
		java.util.List<String> names = new java.util.ArrayList<>();
		try
		{
			ServoyProject activeProject = getServoyModel().getActiveProject();
			if (activeProject == null || activeProject.getSolution() == null)
			{
				return names;
			}
			names.add(activeProject.getSolution().getName());
			ServoyProject[] modules = getServoyModel().getModulesOfActiveProject();
			if (modules != null)
			{
				for (ServoyProject module : modules)
				{
					if (module != null && module.getSolution() != null && !names.contains(module.getSolution().getName()))
					{
						names.add(module.getSolution().getName());
					}
				}
			}
		}
		catch (Exception e)
		{
			// fall through: whatever was resolved so far is the scope
		}
		return names;
	}

	/**
	 * Form tests exist in cy-form/, but none belongs to the active solution or its modules. Kept apart from
	 * {@link #noFormTestsMessage()} so a caller does not conclude that the folder is empty.
	 */
	private String noFormTestsForActiveSolutionMessage(int otherCount)
	{
		String active = resolveActiveSolutionName();
		if (active == null)
		{
			return "No active Servoy solution, so no form tests are in scope. " + otherCount + " form test(s) exist in "
				+ noFormTestsLocation() + "; activate a solution to list or run its form tests.";
		}
		return "No form tests found for the active solution '" + active + "' or its modules. " + otherCount
			+ " form test(s) of other solutions exist in " + noFormTestsLocation()
			+ " and were not listed. Use generateFormSpec to create a form test for the active solution.";
	}

	/**
	 * Maps a discovered spec base name (such as {@code <solution>.<form>}) to the form
	 * name passed to {@link FormSpecRunner#runFormCypressTests(String, boolean)}.
	 * <p>
	 * {@code discoverAllTestForms()} returns the spec file base name, which includes the
	 * solution prefix because specs are written as {@code <solution>.<form>.spec.cy.*}.
	 * {@code runFormCypressTests} resolves the spec via
	 * {@code findExistingSpecFile(formName, solutionName)}, which tries the
	 * {@code <solution>.<form>} prefix first and then the bare name - so passing the raw
	 * entry (the full base name) resolves the exact same file that was enumerated. We
	 * therefore pass the entry unchanged.
	 */
	static String toFormName(String entry)
	{
		return entry;
	}

	/**
	 * Resolves the display spec file name for a discovered entry. Uses the generator to
	 * find the on-disk file (trying the {@code <solution>.<form>} prefix, then the bare
	 * name); when no file can be resolved it falls back to the raw base name (the entry
	 * is still listed - discovery already proved a spec file exists).
	 */
	private String resolveSpecFileName(String entry, String solutionName)
	{
		try
		{
			java.nio.file.Path specFile = specGenerator.findExistingSpecFile(entry, solutionName);
			if (specFile != null)
			{
				return specFile.getFileName().toString();
			}
		}
		catch (Exception e)
		{
			// fall through: show the raw base name
		}
		return entry;
	}

	@Tool(name = "listE2ETests", description = "Lists all Cypress E2E test files (.cy.js / .cy.ts) in jenkins-custom/e2e-test-scripts/cypress/e2e/. " +
		"These are multi-form navigation/E2E tests, NOT single-form tests (form tests are in cypress/cy-form/). " +
		"Use this to discover which E2E tests exist before calling testE2E or showAndTestE2E. " +
		"Returns file names, the form name each file targets, and the full path. " +
		"For single-form FORM TESTS in cypress/cy-form/ use listFormTests instead (this tool reads only cypress/e2e/). Returns: text, also as structuredContent {directory,tests:[{form,specFile}]} (specFile relative to directory); when there are none the text explains why, without structured data.", type = "object")
	public Object listE2ETests()
	{
		try
		{
			java.nio.file.Path workspaceRoot = java.nio.file.Paths.get(
				org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot().getLocation().toOSString());
			java.nio.file.Path e2eDir = workspaceRoot.resolve("jenkins-custom").resolve("e2e-test-scripts")
				.resolve("cypress").resolve("e2e");

			if (!java.nio.file.Files.exists(e2eDir))
			{
				return "No E2E tests found. Directory does not exist: " + e2eDir + "\nUse generateCypressE2ETest to create your first E2E test.";
			}

			java.util.List<java.nio.file.Path> specs;
			try (java.util.stream.Stream<java.nio.file.Path> stream = java.nio.file.Files.walk(e2eDir))
			{
				specs = stream
					.filter(p -> p.getFileName().toString().endsWith(".cy.js") || p.getFileName().toString().endsWith(".cy.ts"))
					.sorted().collect(java.util.stream.Collectors.toList());
			}

			if (specs.isEmpty())
			{
				return "No E2E test files found in " + e2eDir + "\nUse generateCypressE2ETest to create your first E2E test.";
			}

			StringBuilder sb = new StringBuilder();
			java.util.List<java.util.Map<String, Object>> tests = new java.util.ArrayList<>();
			sb.append("**E2E Tests** (").append(specs.size()).append(" file").append(specs.size() == 1 ? "" : "s")
				.append(")\n\n");
			sb.append("Directory: ").append(e2eDir).append("\n\n");
			for (java.nio.file.Path spec : specs)
			{
				String fileName = spec.getFileName().toString();
				// derive form name: strip .cy.js or .cy.ts suffix
				String formName = fileName.replaceAll("\\.cy\\.(js|ts)$", "");
				String relativePath = e2eDir.relativize(spec).toString().replace('\\', '/');
				sb.append("- **").append(formName).append("** → `").append(relativePath).append("`\n");
				tests.add(com.servoy.eclipse.developer.mcp.McpToolResult.fields("form", formName, "specFile", relativePath));
			}
			sb.append("\nPass the form name (e.g. '")
				.append(specs.get(0).getFileName().toString().replaceAll("\\.cy\\.(js|ts)$", ""))
				.append("') to testE2E or showAndTestE2E.");
			return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(sb.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("directory", e2eDir.toString(), "tests", tests));
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in listE2ETests tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "testE2E", description = "Runs Cypress E2E tests for a Servoy form in headless mode. " +
		"Looks for a .cy.js or .cy.ts file in jenkins-custom/e2e-test-scripts/cypress/e2e/<solutionName>/ (generated by generateCypressE2ETest). " +
		"Uses the cypress.config.js in jenkins-custom/e2e-test-scripts/. " + "Returns pass/fail results for each assertion. " +
		"Requires the NG client to be running (use checkNGClientStatus first).", type = "object")
	public String testE2E(
		@ToolParam(name = "targetForm", description = "The form name to test (e.g. 'order_detail'). Looks for <formName>.cy.js or <formName>.cy.ts in the E2E directory.") String targetForm)
	{
		try
		{
			String result = specRunner.runE2ECypressTests(targetForm, true);
			writeToConsole(result);
			return result;
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in testE2E tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "showAndTestE2E", description = "Runs Cypress E2E tests for a Servoy form in headed (visible browser) mode. " +
		"Looks for a .cy.js or .cy.ts file in jenkins-custom/e2e-test-scripts/cypress/e2e/<solutionName>/ (generated by generateCypressE2ETest). " +
		"Uses the cypress.config.js in jenkins-custom/e2e-test-scripts/. " + "The browser window is visible so you can watch the test execute. " +
		"Returns pass/fail results. " + "Requires the NG client to be running (use checkNGClientStatus first).", type = "object")
	public String showAndTestE2E(
		@ToolParam(name = "targetForm", description = "The form name to test (e.g. 'order_detail'). Looks for <formName>.cy.js or <formName>.cy.ts in the E2E directory.") String targetForm)
	{
		try
		{
			String result = specRunner.runE2ECypressTests(targetForm, false);
			writeToConsole(result);
			return result;
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in showAndTestE2E tool", e);
			return "Error: " + e.getMessage();
		}
	}

	/**
	 * Generates the form spec from the handler model of the form; falls back to the legacy .frm based spec when no model can be built.
	 */
	private String generateSpecWithModel(String formName, java.util.List<Integer> viewportWidths)
	{
		FormSpecModel model = null;
		try
		{
			model = specModelBuilder.build(formName);
		}
		catch (RuntimeException e)
		{
			ServoyLog.logError("Could not build the form spec model for form " + formName + ", using the basic spec", e);
		}
		return specGenerator.generateSpec(formName, model, viewportWidths);
	}

	@Tool(name = "generateFormSpec", description = "Creates a FORM TEST for a single Servoy form. " +
		"USE THIS when the user asks to 'create form test', 'generate form test', or 'add form test'. " +
		"This is NOT for E2E tests (use generateCypressE2ETest for multi-form navigation/E2E tests). " +
		"Creates two files: a .spec.cy.js (or .spec.cy.ts when cy-form/ already holds more TypeScript form tests than JavaScript ones) in jenkins-custom/e2e-test-scripts/cypress/cy-form/ (Cypress UI assertions with data-cy selectors) " +
		"and a .spec.js in jenkins-custom/e2e-test-scripts/cypress/cy-form-spec/ (Servoy setUp/tearDown scope with DLTK code completion). " +
		"The generated .spec.cy.js asserts that the form loads without errors and that its controls and inputs are visible, " +
		"then adds one case per event handler bound to an element: it performs the trigger (click, right click, or change for text inputs) " +
		"and asserts the effects the handler method has on the form (visible, enabled, text, style classes). " +
		"Effects that cannot be asserted are written as labelled comments: '// OFF-FORM (not asserted)' for calls outside the form, " +
		"'// BRANCHING' for handlers with conditional code. Events without a known trigger and unresolved handlers become skipped cases. " +
		"Elements hidden in the form (visible=false on the element or on a container around it) are left out of the visibility check and their handlers become skipped cases. " +
		"If the form cannot be analysed (no active solution), it falls back to a basic render and visibility spec. Never overwrites an existing spec. " +
		"Requires servoy.ngclient.testingMode=true in servoy.properties for data-cy attributes. " +
		"Always-on: every generated spec reports the measured window.innerWidth and the rendered root-container width after layout settles, so the width " +
		"a run actually ran at is visible in the output (an unapplied viewport is no longer mistaken for a platform bug). " +
		"Optional 'viewportWidths' (comma-separated pixel widths, e.g. '375,1024') adds one responsive cross-check block per width that sets the viewport, " +
		"asserts window.innerWidth equals the requested width (failing loudly with both numbers if not), waits for layout to settle, and logs the container width.", type = "object")
	public String generateFormSpec(
		@ToolParam(name = "formName", description = "The name of the form to generate a spec for (e.g. 'mainForm', 'orderDetails')") String formName,
		@ToolParam(name = "viewportWidths", description = "Comma-separated pixel widths for a responsive cross-check (e.g. '375,1024'). Each width " +
			"adds a block that sets the viewport, asserts window.innerWidth equals it, and logs the measured container width. Leave empty for the always-on " +
			"default-viewport reporting only.", required = false) String viewportWidths)
	{
		try
		{
			java.util.List<Integer> widths;
			try
			{
				widths = ViewportWidths.parse(viewportWidths);
			}
			catch (IllegalArgumentException e)
			{
				return "Error: " + e.getMessage();
			}
			return generateSpecWithModel(formName, widths);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in generateFormSpec tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "executeTestSetup", description = "Inserts a test record into a database table via JDBC. " +
		"Use this BEFORE running Cypress tests to ensure the form has data to display. " +
		"The record is inserted directly into the database, bypassing Servoy's foundset layer. " + "Call executeTestTeardown after testing to clean up. " +
		"Returns success message with row count or error details.", type = "object")
	public String executeTestSetup(
		@ToolParam(name = "serverName", description = "Database server name (e.g. 'example_data')") String serverName,
		@ToolParam(name = "tableName", description = "Table name (e.g. 'orders')") String tableName,
		@ToolParam(name = "columnValuesJson", description = "Column values as JSON string (e.g. '{\"customerid\":\"CYPRS\",\"shipcity\":\"TestCity\"}')") String columnValuesJson)
	{
		if (columnValuesJson == null || columnValuesJson.isBlank())
			return "Error: columnValues JSON is required.";
		try
		{
			@SuppressWarnings("unchecked")
			java.util.Map<String, Object> columnValues = new com.fasterxml.jackson.databind.ObjectMapper()
				.readValue(columnValuesJson, java.util.LinkedHashMap.class);
			return specRunner.executeTestSetup(serverName, tableName, columnValues);
		}
		catch (Exception e)
		{
			return "Error parsing columnValues JSON: " + e.getMessage();
		}
	}

	@Tool(name = "executeTestTeardown", description = "Deletes test records from a database table via JDBC. " +
		"Use this AFTER running Cypress tests to clean up test data created by executeTestSetup. " + "Deletes all rows matching the given where clause. " +
		"Returns success message with deleted row count or error details.", type = "object")
	public String executeTestTeardown(
		@ToolParam(name = "serverName", description = "Database server name (e.g. 'example_data')") String serverName,
		@ToolParam(name = "tableName", description = "Table name (e.g. 'orders')") String tableName,
		@ToolParam(name = "whereColumn", description = "Column name for the WHERE clause (e.g. 'shipcity')") String whereColumn,
		@ToolParam(name = "whereValue", description = "Value to match in the WHERE clause (e.g. 'CYPRESS_TEST_CITY')") String whereValue)
	{
		return specRunner.executeTestTeardown(serverName, tableName, whereColumn, whereValue);
	}

	@Tool(name = "createTestFile", description = "Creates a new JSUnit test file in the active solution, at the path given relative to the solution root. " +
		"A root-level name creates a global scope; for a form test, pass forms/<formName>_test.js. " +
		"File name must follow convention: `test_*.js` or `*_test.js` (e.g. 'test_utils.js', 'utils_test.js' or 'forms/orders_test.js'). " +
		"The file is created with a standard JSUnit header comment.", type = "object")
	public String createTestFile(
		@ToolParam(name = "testFileName", description = "Test file path relative to the solution root (e.g., 'utils_test.js' for a scope test, 'forms/orders_test.js' for a form test). Must end with '.js' and the file name must either start with 'test_' or end with '_test'.") String testFileName,
		@ToolParam(name = "solutionName", description = "Solution name to create the file in. Use 'TARGET' to use the current active solution.") String solutionName)
	{
		try
		{
			if (testFileName == null || !testFileName.endsWith(".js"))
			{
				return "Error: Test file name must end with '.js' (e.g., 'test_utils.js' or 'utils_test.js')";
			}
			String baseName = testFileName.substring(testFileName.lastIndexOf('/') + 1, testFileName.length() - ".js".length());
			if (!baseName.startsWith("test_") && !baseName.endsWith("_test"))
			{
				return "Error: Test file name must follow the convention 'test_*.js' or '*_test.js' (e.g., 'test_utils.js' or 'utils_test.js')";
			}

			String actualSolutionName = solutionName;
			if ("TARGET".equalsIgnoreCase(solutionName))
			{
				com.servoy.eclipse.model.nature.ServoyProject activeProject = getServoyModel().getActiveProject();
				if (activeProject != null)
				{
					actualSolutionName = activeProject.getProject().getName();
				}
				else
				{
					return "Error: No active project found. Please open a Servoy solution.";
				}
			}

			return TestFileService.getInstance().createTestFile(testFileName,
				actualSolutionName);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in createTestFile tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "addTestMethod", description = "Adds or replaces a test method in an existing JSUnit test file. " +
		"If a method with the same name already exists it is replaced (duplicates are also removed). " +
		"Generates proper @properties annotation with UUID automatically.", type = "object")
	public String addTestMethod(@ToolParam(name = "testFileName", description = "Test file path relative to the solution root, as passed to createTestFile (e.g., 'utils_test.js' or 'forms/orders_test.js')") String testFileName,
		@ToolParam(name = "testMethodName", description = "Test method name (must start with 'test_', e.g., 'test_calculateTotal_withDiscount')") String testMethodName,
		@ToolParam(name = "testCode", description = "Complete test function body (without function declaration or @properties)") String testCode)
	{
		try
		{
			com.servoy.eclipse.model.nature.ServoyProject activeProject = getServoyModel().getActiveProject();
			if (activeProject == null)
			{
				return "Error: No active project found. Please open a Servoy solution.";
			}

			String solutionName = activeProject.getProject().getName();
			return TestFileService.getInstance().addTestMethod(testFileName,
				testMethodName, testCode, solutionName);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in addTestMethod tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "generateTestCases", description = "Suggests test cases for a function based on its signature and logic. " +
		"Returns structured list of test scenarios covering happy path, edge cases, and error conditions. " +
		"Does NOT create files - only provides suggestions for test coverage.", type = "object")
	public String generateTestCases(
		@ToolParam(name = "sourceCode", description = "Source code or function signature to analyze") String sourceCode,
		@ToolParam(name = "functionName", description = "Function name to generate test cases for") String functionName)
	{
		try
		{
			String[] params = extractTestParameters(sourceCode, functionName);

			StringBuilder suggestions = new StringBuilder();
			suggestions.append("**Suggested Test Cases for ").append(functionName).append("():**\n\n");

			if (params != null && params.length > 0)
			{
				suggestions.append("**Function Parameters:** ").append(String.join(", ", params)).append("\n\n");
			}

			suggestions.append("**1. Happy Path Tests:**\n");
			suggestions.append("   - test_").append(functionName).append("_normalCase\n");
			suggestions.append("   - test_").append(functionName).append("_validInputs\n\n");

			suggestions.append("**2. Edge Case Tests:**\n");
			if (params != null && params.length > 0)
			{
				suggestions.append("   - test_").append(functionName).append("_nullParameters\n");
				suggestions.append("   - test_").append(functionName).append("_undefinedParameters\n");
				suggestions.append("   - test_").append(functionName).append("_emptyValues\n");
			}
			suggestions.append("   - test_").append(functionName).append("_boundaryValues\n\n");

			suggestions.append("**3. Error Case Tests:**\n");
			suggestions.append("   - test_").append(functionName).append("_invalidInput\n");
			suggestions.append("   - test_").append(functionName).append("_throwsException\n\n");

			suggestions.append("**4. Specific Scenarios:**\n");
			suggestions.append("   - test_").append(functionName).append("_returnsCorrectType\n");
			suggestions.append("   - test_").append(functionName).append("_handlesSpecialCases\n\n");

			suggestions.append("**Note:** Review function implementation to identify additional specific test cases.");

			return suggestions.toString();
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in generateTestCases tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "analyzeCodeForTesting", description = "Analyzes selected code to identify testable functions. " +
		"Returns function name and parameters extracted from the code snippet.", type = "object")
	public String analyzeCodeForTesting(
		@ToolParam(name = "selection", description = "Selected code snippet to analyze for testable functions") String selection)
	{
		try
		{
			if (selection == null || selection.isBlank())
			{
				return "Error: Selection parameter is required";
			}

			String functionName = extractFunctionName(selection);

			if (functionName != null)
			{
				String[] params = extractTestParameters(selection, functionName);
				StringBuilder result = new StringBuilder();
				result.append("**Code Analysis for Testing:**\n\n");
				result.append("Detected function: ").append(functionName).append("\n");
				if (params.length > 0)
				{
					result.append("Parameters: ").append(String.join(", ", params)).append("\n");
				}
				result.append("\nCode snippet:\n```javascript\n").append(selection).append("\n```\n");
				return result.toString();
			}

			return "**Inline Code Analysis:**\n\n" + "Code snippet provided (no clear function detected):\n```javascript\n" + selection + "\n```\n\n" +
				"Recommendation: Select a complete function for better analysis.";
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in analyzeCodeForTesting tool", e);
			return "Error: " + e.getMessage();
		}
	}

	static String extractFunctionName(String code)
	{
		if (code == null)
			return null;
		java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("function\\s+(\\w+)\\s*\\(").matcher(code);
		return matcher.find() ? matcher.group(1) : null;
	}

	static String[] extractTestParameters(String code, String functionName)
	{
		if (code == null || functionName == null)
			return new String[0];
		java.util.regex.Matcher matcher = java.util.regex.Pattern
			.compile("function\\s+" + java.util.regex.Pattern.quote(functionName) + "\\s*\\(([^)]*)").matcher(code);
		if (matcher.find())
		{
			String paramStr = matcher.group(1).trim();
			if (paramStr.isEmpty())
				return new String[0];
			return java.util.Arrays.stream(paramStr.split(",")).map(String::trim).filter(s -> !s.isEmpty())
				.toArray(String[]::new);
		}
		return new String[0];
	}

	private void writeToConsole(String message)
	{
		try
		{
			org.eclipse.ui.console.MessageConsole console = com.servoy.eclipse.cypress.actions.CypressConsoleUtil
				.findOrCreateConsole();
			console.clearConsole();
			com.servoy.eclipse.cypress.actions.CypressConsoleUtil.showConsole(console);
			try (org.eclipse.ui.console.MessageConsoleStream stream = console.newMessageStream())
			{
				stream.println(message);
			}
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error writing to Cypress console", e);
		}
	}

	@Tool(name = "findForm", description = "Finds Servoy forms by natural-language description, UI title, internal name, or datasource. " +
		"Searches form names, titleText (the visible window/browser title), datasource, and comments. " +
		"Use this when you know a form by its UI label (e.g. 'Query performance popup', 'Customer detail dialog') " +
		"but not its internal programmatic name. " +
		"Returns matching forms sorted by relevance with internal name, title, module, datasource, and layout type. " +
		"Pass the returned internal name to other tools like getFormNavigationGraph, getNavigationPath, getFormInteractiveElements (elements, handlers and data-cy selectors) or getSource. " +
		"Use locateForm instead when you want find + path + elements in one call and a clear 'ambiguous' answer when several forms match equally well. Returns: markdown text, also as structuredContent {query,forms:[{name,title,module,active,dataSource,layout,comment}]}.", type = "object")
	public Object findForm(
		@ToolParam(name = "query", description = "The description, UI title, or partial name to search for (e.g. 'Query performance popup', 'customer', 'orders'). Leave blank to list all forms.", required = false) String query)
	{
		try
		{
			return solutionService.findFormResult(query);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in findForm tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "getFormNavigationGraph", description = "Returns the form navigation graph of the active Servoy solution as JSON. " +
		"Use for E2E planning and for bug triage (how to reach a screen from the main form). Do NOT use for single-form tests (use generateFormSpec for form tests). " +
		"Shows which forms contain which other forms via TabPanels, WebComponents with form-typed properties, " +
		"navigators, and script-based navigation (showFormInDialog, form property assignments). " +
		"Each edge includes containerName, containerType, tabName, confidence (static/dynamic), and a suggested cypressSelector. " +
		"Use this to understand the application's navigation structure for Cypress E2E test generation. " +
		"If formName is provided, returns only the subgraph relevant to reaching that form plus the navigation path. " +
		"When formName is given, the result also includes targetFormExists (whether the form participates in the graph at all) " +
		"and, if no edges are returned, a reachability field of 'isMainForm' (formName is the solution's main/entry form, " +
		"so it is trivially reachable and has no incoming path), 'unreachable' (the form exists but no static/script path was found), " +
		"or 'unknownForm' (the form name is not in the graph — likely a typo or a form not referenced anywhere). " +
		"For large solutions, pass summaryOnly=true to get a compact parent->children map instead of full edge objects. Returns: JSON text, also as structuredContent (the same object).", type = "object")
	public String getFormNavigationGraph(
		@ToolParam(name = "formName", description = "Form name to filter the graph to only edges relevant for reaching this form. If omitted, returns the full navigation graph.", required = false) String formName,
		@ToolParam(name = "summaryOnly", description = "If true, returns a compact summary (parent->children map) instead of full edge objects. Use for large solutions to avoid token limits. Default: false.", type = "boolean", required = false) boolean summaryOnly)
	{
		try
		{
			NavigationGraph graph = navigationService.buildFullGraph();
			String mainForm = navigationService.getMainFormName();

			com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();

			java.util.List<NavigationEdge> edges;
			if (formName != null && !formName.trim().isEmpty())
			{
				edges = graph.getSubgraphEdges(mainForm != null ? mainForm : "", formName.trim());
			}
			else
			{
				edges = graph.getAllEdges();
			}

			// summaryOnly: return a compact parent -> [children] map
			if (summaryOnly)
			{
				com.fasterxml.jackson.databind.node.ObjectNode summary = mapper.createObjectNode();
				summary.put("mainForm", mainForm != null ? mainForm : "unknown");
				summary.put("edgeCount", edges.size());
				summary.put("formCount", graph.getAllFormNames().size());
				java.util.Map<String, java.util.List<String>> parentToChildren = new java.util.LinkedHashMap<>();
				for (NavigationEdge edge : edges)
				{
					parentToChildren.computeIfAbsent(edge.getFrom(), k -> new java.util.ArrayList<>())
						.add(edge.getTo());
				}
				com.fasterxml.jackson.databind.node.ObjectNode childrenMap = mapper.createObjectNode();
				for (java.util.Map.Entry<String, java.util.List<String>> entry : parentToChildren.entrySet())
				{
					com.fasterxml.jackson.databind.node.ArrayNode arr = mapper.createArrayNode();
					entry.getValue().stream().distinct().forEach(arr::add);
					childrenMap.set(entry.getKey(), arr);
				}
				summary.set("graph", childrenMap);
				if (formName != null && !formName.trim().isEmpty())
				{
					summary.put("targetForm", formName.trim());
					summary.put("targetFormExists", graph.hasForm(formName.trim()));
					if (edges.isEmpty())
					{
						summary.put("reachability",
							FormNavigationGraphService.describeSubgraphReachability(graph, mainForm, formName));
					}
					java.util.List<NavigationEdge> path = graph.findPath(mainForm != null ? mainForm : "",
						formName.trim());
					com.fasterxml.jackson.databind.node.ArrayNode pathArray = mapper.createArrayNode();
					for (NavigationEdge step : path)
					{
						com.fasterxml.jackson.databind.node.ObjectNode stepNode = mapper.createObjectNode();
						stepNode.put("from", step.getFrom());
						stepNode.put("to", step.getTo());
						stepNode.put("containerType", step.getContainerType());
						if (step.getCypressSelector() != null)
							stepNode.put("cypressSelector", step.getCypressSelector());
						pathArray.add(stepNode);
					}
					summary.set("pathTo", pathArray);
				}
				return mapper.writeValueAsString(summary);
			}

			// full mode: return compact JSON (not pretty-printed) to stay within token
			// limits
			com.fasterxml.jackson.databind.node.ObjectNode result = mapper.createObjectNode();
			result.put("mainForm", mainForm != null ? mainForm : "unknown");
			result.put("edgeCount", edges.size());
			result.put("formCount", graph.getAllFormNames().size());

			if (formName != null && !formName.trim().isEmpty())
			{
				result.put("targetForm", formName.trim());
				result.put("targetFormExists", graph.hasForm(formName.trim()));
				if (edges.isEmpty())
				{
					result.put("reachability",
						FormNavigationGraphService.describeSubgraphReachability(graph, mainForm, formName));
				}
				java.util.List<NavigationEdge> path = graph.findPath(mainForm != null ? mainForm : "", formName.trim());
				com.fasterxml.jackson.databind.node.ArrayNode pathArray = mapper.createArrayNode();
				for (NavigationEdge step : path)
				{
					pathArray.add(edgeToJson(mapper, step));
				}
				result.set("pathTo", pathArray);
			}

			com.fasterxml.jackson.databind.node.ArrayNode graphArray = mapper.createArrayNode();
			for (NavigationEdge edge : edges)
			{
				graphArray.add(edgeToJson(mapper, edge));
			}
			result.set("graph", graphArray);

			return mapper.writeValueAsString(result);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in getFormNavigationGraph tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "getNavigationPath", description = "Returns the navigation path (ordered list of steps) from one form to another in the active Servoy solution. " +
		"Use for E2E planning and for bug triage (how to reach a screen from the main form). Do NOT use for single-form tests (use generateFormSpec for form tests). " +
		"Each step includes the form, container, action type, and a suggested cypressSelector for generating Cypress E2E navigation commands. " +
		"Use this to generate Cypress test scripts that navigate through the real application instead of using isolated formpreview URLs. Returns: JSON text, also as structuredContent (the same object).", type = "object")
	public String getNavigationPath(
		@ToolParam(name = "targetForm", description = "The target form name to navigate to (e.g. 'order_detail')") String targetForm,
		@ToolParam(name = "fromForm", description = "Starting form name. If omitted, starts from the solution's first/main form.", required = false) String fromForm)
	{
		try
		{
			if (targetForm == null || targetForm.trim().isEmpty())
			{
				return "Error: targetForm parameter is required";
			}

			NavigationGraph graph = navigationService.buildFullGraph();
			String startForm = (fromForm != null && !fromForm.trim().isEmpty()) ? fromForm.trim()
				: navigationService.getMainFormName();

			if (startForm == null)
			{
				return "Error: Could not determine the main form of the active solution. Specify fromForm parameter.";
			}

			java.util.List<NavigationEdge> path = graph.findPath(startForm, targetForm.trim());

			if (path.isEmpty())
			{
				return "Error: No navigation path found from '" + startForm + "' to '" + targetForm.trim() + "'. " +
					"The form may be unreachable via static navigation (only accessible via runtime script calls) or does not exist.";
			}

			com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
			com.fasterxml.jackson.databind.node.ObjectNode result = mapper.createObjectNode();
			result.put("mainForm", startForm);
			result.put("pathTo", targetForm.trim());

			com.fasterxml.jackson.databind.node.ArrayNode stepsArray = mapper.createArrayNode();
			for (NavigationEdge step : path)
			{
				stepsArray.add(edgeToJson(mapper, step));
			}
			result.set("steps", stepsArray);

			return mapper.writeValueAsString(result);
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in getNavigationPath tool", e);
			return "Error: " + e.getMessage();
		}
	}

	private com.fasterxml.jackson.databind.node.ObjectNode edgeToJson(
		com.fasterxml.jackson.databind.ObjectMapper mapper, NavigationEdge edge)
	{
		return FormNavigationGraphService.edgeToJson(mapper, edge);
	}

	@Tool(name = "getFormInteractiveElements", description = "Lists the interactive elements of ONE Servoy form from the design-time model: for each element its name, type, " +
		"kind (control/input/container), dataprovider, bound handlers (event, resolved method name, owner forms.X or scopes.Y) and the data-cy selector " +
		"(data-cy=\"<form>.<element>\") to use for Cypress tests or to tell a developer exactly what to click when reproducing a bug. " +
		"Takes the EXACT internal form name: if you only have a description or UI title, call findForm (or locateForm) first. " +
		"Use getNavigationPath to see how to reach the form from the main form. " +
		"Elements inherited from a super form are included with inherited=true; elements in layout containers carry their container. " +
		"Reads the model only, nothing is run. Unnamed elements cannot be targeted by data-cy and are reported in notes. Returns: JSON text, also as structuredContent (the same object).", type = "object")
	public String getFormInteractiveElements(
		@ToolParam(name = "formName", description = "Exact internal form name (use findForm to resolve a description or UI title).") String formName,
		@ToolParam(name = "includeStatic", description = "If true, also list named elements with no handler and no dataprovider (labels, images, containers). Default false.", type = "boolean", required = false) boolean includeStatic,
		@ToolParam(name = "maxElements", description = "Maximum number of elements to return. Default 100, maximum 500.", type = "integer", required = false) int maxElements)
	{
		try
		{
			if (formName == null || formName.trim().isEmpty())
			{
				return "Error: formName parameter is required";
			}
			return elementsService.getElements(formName.trim(), includeStatic, FormInteractiveElementsFormatter.clampMaxElements(maxElements));
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in getFormInteractiveElements tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "locateForm", description = "Locates the screen a user describes in plain words (bug triage) in one call: resolves the wording to a form " +
		"(same search as findForm), tells how to reach it from the main form (reachability and the navigation path, as in getNavigationPath) and " +
		"lists its interactive elements with handlers and data-cy selectors (as in getFormInteractiveElements, useful for Cypress reproduction). " +
		"It never guesses: status is 'resolved' only when one form clearly beats the others; if several forms match equally well the status is " +
		"'ambiguous' and only the candidates are returned (no path, no elements) - ask the user which one is meant. 'notFound' means no form matched. " +
		"Example query: 'query performance tab'. Returns: JSON text, also as structuredContent (the same object).", type = "object")
	public String locateForm(
		@ToolParam(name = "query", description = "The user's wording: UI title, description, partial name or datasource, e.g. 'query performance tab'.") String query,
		@ToolParam(name = "includeElements", description = "Include the interactive elements of the resolved form. Default true.", type = "boolean", required = false) Boolean includeElements)
	{
		try
		{
			if (query == null || query.trim().isEmpty())
			{
				return "Error: query parameter is required";
			}
			// an omitted argument arrives as null (ToolExecutor only turns primitives into defaults), and the documented default is true
			return locatorService.locate(query, includeElements == null || includeElements.booleanValue());
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in locateForm tool", e);
			return "Error: " + e.getMessage();
		}
	}

	@Tool(name = "generateCypressE2ETest", description = "Generates a Cypress E2E (end-to-end) navigation test file for a multi-form workflow. " +
		"USE THIS only for E2E/integration tests that navigate across multiple forms. " +
		"Do NOT use this for single-form testing — use generateFormSpec instead. " +
		"Writes the .cy.ts file (default; an explicit .cy.js output name is also accepted) to jenkins-custom/e2e-test-scripts/cypress/e2e/<solutionName>/ in the Servoy workspace, " +
		"which is the standard Servoy Cloud E2E test directory structure. " +
		"Also creates cypress.config.js in jenkins-custom/e2e-test-scripts/ if it does not exist yet, " +
		"and scaffolds tsconfig.json, a package.json with pinned typescript/@types/node devDependencies and a 'typecheck' script (tsc --noEmit), and cypress/support/index.d.ts declaring the custom commands. " +
		"After writing the spec it runs the TypeScript type check and appends the result (or a 'skipped' note when dependencies are not installed yet); type errors do not fail generation. " +
		"If a same-named .cy.js exists next to the new .cy.ts a warning is appended (the runner prefers .cy.ts). " +
		"The file contains a describe block, a beforeEach that visits the app, and an it block with the navigation steps already filled in from the graph. " +
		"A TODO comment marks where scenario-specific assertions should be added. " +
		"If the solution requires authentication and login credentials are not provided, " +
		"returns a message asking for loginUrl, testUsername, testPassword, and loginSuccessSelector. " +
		"When credentials are provided, generates a reusable cy.login() command and stores credentials in a gitignored cypress.env.json. " +
		"Always-on: the generated spec reports the measured window.innerWidth and the rendered root-container width after layout settles. " +
		"Optional 'viewportWidths' (comma-separated pixel widths, e.g. '375,1024') adds one responsive cross-check block per width that sets the viewport, " +
		"asserts window.innerWidth equals the requested width (failing loudly with both numbers if not), waits for layout to settle, and logs the container width. " +
		"Use getNavigationPath first to understand the path, then call this tool to scaffold the test file.", type = "object")
	public String generateCypressE2ETest(
		@ToolParam(name = "targetForm", description = "The target form to reach and test (e.g. 'dialogform1').") String targetForm,
		@ToolParam(name = "scenario", description = "Plain-English description of what the test should verify. Embedded as a comment in the generated file.") String scenario,
		@ToolParam(name = "fromForm", description = "Form to start navigation from. Defaults to the solution main form.", required = false) String fromForm,
		@ToolParam(name = "outputFileName", description = "Output file name (e.g. 'dialog_flow.cy.ts'). Defaults to '<targetForm>.cy.ts'.", required = false) String outputFileName,
		@ToolParam(name = "baseUrl", description = "Base URL of the running Servoy app (e.g. 'http://localhost:8183'). Defaults to the server's actual port.", required = false) String baseUrl,
		@ToolParam(name = "loginUrl", description = "URL where the login form is located. Required when the solution needs authentication.", required = false) String loginUrl,
		@ToolParam(name = "testUsername", description = "Test user username for login. Required when the solution needs authentication.", required = false) String testUsername,
		@ToolParam(name = "testPassword", description = "Test user password for login. Required when the solution needs authentication. Never echoed in output.", required = false) String testPassword,
		@ToolParam(name = "loginSuccessSelector", description = "CSS selector that proves login succeeded (e.g. '#main-menu'). Required when the solution needs authentication.", required = false) String loginSuccessSelector,
		@ToolParam(name = "viewportWidths", description = "Comma-separated pixel widths for a responsive cross-check (e.g. '375,1024'). Each width " +
			"adds a block that sets the viewport, asserts window.innerWidth equals it, and logs the measured container width. Leave empty for the always-on " +
			"default-viewport reporting only.", required = false) String viewportWidths)
	{
		try
		{
			java.util.List<Integer> widths;
			try
			{
				widths = ViewportWidths.parse(viewportWidths);
			}
			catch (IllegalArgumentException e)
			{
				return "Error: " + e.getMessage();
			}
			com.servoy.eclipse.model.nature.ServoyProject servoyProject = getServoyModel().getActiveProject();
			if (servoyProject == null || servoyProject.getEditingSolution() == null)
			{
				return "Error: No active Servoy project found.";
			}
			String solutionName = servoyProject.getProject().getName();

			// detect auth requirement
			CypressLoginSupport.AuthRequirement authReq = loginSupport.detectAuth(servoyProject);
			boolean hasLoginCreds = testUsername != null && !testUsername.isBlank() && testPassword != null && !testPassword.isBlank();

			if (authReq.required() && !hasLoginCreds)
			{
				return loginSupport.buildAuthRequiredMessage(authReq);
			}

			// resolve start form
			String startForm = (fromForm != null && !fromForm.isBlank()) ? fromForm
				: navigationService.getMainFormName();
			if (startForm == null)
				startForm = "mainForm";

			// resolve base URL for cypress.config.js
			String resolvedBaseUrl;
			if (baseUrl != null && !baseUrl.isBlank())
			{
				resolvedBaseUrl = baseUrl.replaceAll("/$", "");
			}
			else
			{
				int port = com.servoy.j2db.server.shared.ApplicationServerRegistry.get().getWebServerPort();
				resolvedBaseUrl = "http://localhost:" + (port > 0 ? port : 8183);
			}

			// resolve file name
			String fileName = resolveE2EFileName(outputFileName, targetForm);

			// get navigation path and generate content
			NavigationGraph graph = navigationService.buildFullGraph();
			java.util.List<NavigationEdge> path = graph.findPath(startForm, targetForm);
			String content = navigationService.generateCypressTestContent(solutionName, resolvedBaseUrl, startForm,
				targetForm, scenario, path, widths);

			// if auth required, inject cy.login() into beforeEach
			if (authReq.required() && hasLoginCreds)
			{
				content = injectLoginIntoBeforeEach(content);
			}

			// resolve workspace root
			java.nio.file.Path workspaceRoot = java.nio.file.Paths.get(
				org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot().getLocation().toOSString());
			java.nio.file.Path e2eDir = workspaceRoot.resolve("jenkins-custom").resolve("e2e-test-scripts")
				.resolve("cypress").resolve("e2e").resolve(solutionName);
			java.nio.file.Files.createDirectories(e2eDir);

			// write the spec file
			java.nio.file.Path testFilePath = e2eDir.resolve(fileName);
			java.nio.file.Files.writeString(testFilePath, content, java.nio.charset.StandardCharsets.UTF_8);

			// scaffold cypress.config.js when it does not exist OR is stale (SVY-21619). The setupNodeEvents block
			// MUST register the svyMeasure task so the browser-side cy.task('svyMeasure', ...) reaches a Node
			// handler whose console.log is printed by `cypress run` and captured by the Java runner (cy.log is
			// not). A config left by an earlier session without that task would silently drop the SVY_MEASURE
			// markers from stdout, so rewrite it then; it is generated output under jenkins-custom, safe to overwrite.
			java.nio.file.Path scriptsDir = workspaceRoot.resolve("jenkins-custom").resolve("e2e-test-scripts");
			java.nio.file.Path configFile = scriptsDir.resolve("cypress.config.js");
			boolean configStale = false;
			if (java.nio.file.Files.exists(configFile))
			{
				try
				{
					configStale = !java.nio.file.Files.readString(configFile, java.nio.charset.StandardCharsets.UTF_8)
						.contains(com.servoy.eclipse.cypress.services.CypressSupportScaffold.SVY_MEASURE_TASK_NAME);
				}
				catch (java.io.IOException ignore)
				{
					configStale = true; // unreadable -> regenerate to be safe
				}
			}
			if (!java.nio.file.Files.exists(configFile) || configStale)
			{
				String configContent = "module.exports = {\n" + "  video: true,\n" + "  screenshotOnRunFailure: true,\n" +
					"  screenshotsFolder: 'cypress/screenshots',\n" + "  videosFolder: 'cypress/videos',\n" + "  fixturesFolder: 'cypress/fixtures',\n" +
					"  viewportWidth: 1920,\n" + "  viewportHeight: 1080,\n" + "  chromeWebSecurity: false,\n" + "  e2e: {\n" + "    baseUrl: '" +
					resolvedBaseUrl + "',\n" + "    specPattern: '" + CYPRESS_E2E_SPEC_PATTERN + "',\n" +
					com.servoy.eclipse.cypress.services.CypressSupportScaffold.setupNodeEventsDeclaration() + "  },\n" + "};\n";
				java.nio.file.Files.writeString(configFile, configContent, java.nio.charset.StandardCharsets.UTF_8);
			}

			// scaffold cypress/support files if missing
			java.nio.file.Path supportDir = scriptsDir.resolve("cypress").resolve("support");
			java.nio.file.Files.createDirectories(supportDir);

			// generate login helper, env file, and .gitignore entry when auth is required
			if (authReq.required() && hasLoginCreds)
			{
				String resolvedLoginUrl = (loginUrl != null && !loginUrl.isBlank()) ? loginUrl : resolvedBaseUrl + "/";
				String resolvedSelector = (loginSuccessSelector != null && !loginSuccessSelector.isBlank())
					? loginSuccessSelector
					: "body";
				loginSupport.writeLoginCommand(supportDir);
				loginSupport.writeCypressEnvJson(scriptsDir, resolvedLoginUrl, testUsername, testPassword,
					resolvedSelector);
				loginSupport.ensureGitignoreEntry(scriptsDir);
			}

			// Scaffold/merge the shared measureAtViewport/measureContainer commands and e2e.js (SVY-21619).
			// Runs after any cy.login() write so the merge appends idempotently and never clobbers it.
			com.servoy.eclipse.cypress.services.CypressSupportScaffold.ensureMeasurementSupport(scriptsDir);
			// SVY-21802: tsconfig.json, pinned typescript devDependency, typecheck script and Chainable declarations
			com.servoy.eclipse.cypress.services.CypressTypeScriptScaffold.ensureTypeScriptSupport(scriptsDir);

			String relativePath = workspaceRoot.relativize(testFilePath).toString().replace('\\', '/');
			ServoyLog.logInfo("[ServoyTestingServer] Generated Cypress E2E test: " + testFilePath);

			// Discover existing custom commands/helpers to include as context for the AI
			StringBuilder result = new StringBuilder();
			result.append("Created: ").append(relativePath).append("\n\n").append(content);

			// SVY-21802: warn when a same-named .cy.js exists next to the generated .cy.ts (the runner prefers .cy.ts)
			if (fileName.endsWith(".cy.ts"))
			{
				java.nio.file.Path sibling = e2eDir.resolve(fileName.substring(0, fileName.length() - ".cy.ts".length()) + ".cy.js");
				if (java.nio.file.Files.exists(sibling))
				{
					result.append("\n\nWarning: ").append(sibling.getFileName()).append(" also exists next to ").append(fileName)
						.append(". The runner prefers the .cy.ts file; remove or rename the .cy.js to avoid confusion.");
				}
			}

			// SVY-21802: type check the generated spec (type errors do not fail generation)
			String typeCheck = specRunner.typeCheckE2E(scriptsDir);
			result.append("\n\n--- Type check (tsc --noEmit) ---\n");
			result.append(typeCheck == null ? "Type check: OK" : typeCheck);

			String helpers = discoverCypressHelpers(supportDir);
			if (helpers != null && !helpers.isBlank())
			{
				result.append("\n\n--- Available Cypress custom commands (from cypress/support/) ---\n");
				result.append("Use these in the generated test instead of writing raw commands:\n\n");
				result.append(helpers);
			}

			return result.toString();
		}
		catch (Exception e)
		{
			ServoyLog.logError("Error in generateCypressE2ETest tool", e);
			return "Error: " + e.getMessage();
		}
	}

	/**
	 * Resolves the E2E test file name from the optional caller-supplied name and
	 * the target form. Package-private for unit testing.
	 */
	public static String resolveE2EFileName(String outputFileName, String targetForm)
	{
		String fileName = (outputFileName != null && !outputFileName.isBlank()) ? outputFileName
			: targetForm + ".cy.ts";
		if (!fileName.endsWith(".cy.js") && !fileName.endsWith(".cy.ts"))
			fileName = fileName.replaceAll("\\.js$|\\.ts$", "") + ".cy.ts";
		return fileName;
	}

	/**
	 * The specPattern written into the scaffolded cypress.config.js.
	 * Package-private for unit testing.
	 */
	public static final String CYPRESS_E2E_SPEC_PATTERN = "**/*.{cy.js,cy.ts,spec.cy.js,spec.js,spec.ts,test.js,test.ts}";

	String injectLoginIntoBeforeEach(String content)
	{
		String beforeEachVisit = "  beforeEach(() => {\n    cy.visit('";
		int idx = content.indexOf(beforeEachVisit);
		if (idx < 0)
		{
			return content;
		}
		String loginCall = "  beforeEach(() => {\n    cy.login();\n    cy.visit('";
		return content.substring(0, idx) + loginCall + content.substring(idx + beforeEachVisit.length());
	}

}
