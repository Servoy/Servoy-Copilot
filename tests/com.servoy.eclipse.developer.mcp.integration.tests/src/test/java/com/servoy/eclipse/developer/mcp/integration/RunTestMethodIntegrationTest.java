/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 2026 Servoy BV

 This program is free software; you can redistribute it and/or modify it under
 the terms of the GNU Affero General Public License as published by the Free
 Software Foundation; either version 3 of the License, or (at your option) any
 later version.
*/
package com.servoy.eclipse.developer.mcp.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.swt.widgets.Display;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.developer.mcp.integration.utils.ServoyRunnerTestBaseCopy;
import com.servoy.eclipse.developer.mcp.services.JSUnitRunnerService;

/**
 * Integration tests for {@link JSUnitRunnerService#runTestMethod(String, String, int)}.
 * <p>
 * <b>Prerequisites (all required):</b>
 * <ol>
 * <li>Run as a JUnit Plugin Test inside Eclipse IDE with Servoy and DLTK plugins active.</li>
 * <li>Servoy Application Server must be running (ApplicationServerRegistry.exists() == true).</li>
 * <li>At least one ServoyProject must exist in the workspace (setUp activates it automatically).</li>
 * </ol>
 * <p>
 * The active solution ({@code test_pilot_suite}) contains exactly one test:
 * {@code test_pilot_passesAlways()} which always passes.
 * <p>
 * These tests are <em>excluded from the Maven/Tycho headless build</em> (see pom.xml surefire excludes), but run in a PDE ui verision of tycho junit tests.
 * Run manually from Eclipse using {@code PDEIntegrationTestsBaseCopy.launch} or variants of it.
 */
public class RunTestMethodIntegrationTest extends ServoyRunnerTestBaseCopy
{
	private static final String TEST_SOLUTION = "test_pilot_suite";
	private static final String SERVOY_RESOURCES = "servoy_resources";

	/**
	 * The known-passing test method in {@code test_pilot_suite/globals.js}.
	 * This function is always present.
	 */
	private static final String KNOWN_PASSING_METHOD = "test_pilot_passesAlways";

	private JSUnitRunnerService runner;

	public RunTestMethodIntegrationTest() {
		super(TEST_SOLUTION, SERVOY_RESOURCES);
	}

	@BeforeAll
	public static void deleteProjectsBeforeClass() throws Exception
	{
		deleteProjects(TEST_SOLUTION, SERVOY_RESOURCES);
		waitForWorkspaceBuildJobs();
	}

	@BeforeEach
	public void setUp() throws Exception
	{
		runner = new JSUnitRunnerService();

		// 1. SWT must be available.
		assertNotNull(Display.getDefault(), "No Display available - test requires a running Eclipse UI");

		// 2. Wait for the Servoy ApplicationServer singleton.
		waitForAppServer();

		// 3. Ensure the test Servoy projects exist and are active.
		ensureActiveServoyProject();
	}

	// -----------------------------------------------------------------------
	// Null / blank input guard tests
	// These exercise the service's own validation; no headless client needed.
	// -----------------------------------------------------------------------

	@Test
	public void testRunTestMethod_nullMethodName_returnsError()
	{
		String result = runner.runTestMethod(null, "ALL", TIMEOUT_SECONDS);
		assertNotNull(result);
		assertEquals("Error: testMethodName must not be empty.", result,
			"Null method name should return the exact validation error");
	}

	@Test
	public void testRunTestMethod_blankMethodName_returnsError()
	{
		String result = runner.runTestMethod("   ", "ALL", TIMEOUT_SECONDS);
		assertNotNull(result);
		assertEquals("Error: testMethodName must not be empty.", result,
			"Blank method name should return the exact validation error");
	}

	// -----------------------------------------------------------------------
	// Live headless-client tests
	// -----------------------------------------------------------------------

	@Test
	public void testRunTestMethod_knownMethod_returnsNonNullResult() throws Exception
	{
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, "ALL", TIMEOUT_SECONDS));

		assertNotNull(result, "runTestMethod must never return null");
	}

	@Test
	public void testRunTestMethod_knownMethod_doesNotReturnGenericError() throws Exception
	{
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, "ALL", TIMEOUT_SECONDS));

		assertNotNull(result);
		assertFalse(result.startsWith("Error:"),
			"runTestMethod should not return a runner-level error for a known method; got: " + result);
	}

	@Test
	public void testRunTestMethod_knownMethod_resultContainsMethodName() throws Exception
	{
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, "ALL", TIMEOUT_SECONDS));

		assertNotNull(result);
		assertFalse(result.startsWith("Error:"), "runTestMethod must not return a runner-level error");
		assertTrue(
			result.toLowerCase().contains(KNOWN_PASSING_METHOD.toLowerCase()),
			"Output must reference the test method name '" + KNOWN_PASSING_METHOD + "'; got:\n"
				+ result.substring(0, Math.min(result.length(), 200)));
	}

	@Test
	public void testRunTestMethod_knownMethod_passedResultContainsPassed() throws Exception
	{
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, "ALL", TIMEOUT_SECONDS));

		assertNotNull(result);
		assertFalse(result.startsWith("Error:"), "runTestMethod must not return a runner-level error");
		// The known method always passes; output must contain the PASS result label.
		assertTrue(
			result.contains("Result: PASS"),
			"Output for an always-passing method should indicate it passed; got:\n"
				+ result.substring(0, Math.min(result.length(), 200)));
	}

	@Test
	public void testRunTestMethod_knownMethod_noJavaStackTrace() throws Exception
	{
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, "ALL", TIMEOUT_SECONDS));

		assertNotNull(result);
		assertFalse(result.startsWith("Error:"), "runTestMethod must not return a runner-level error");
		assertFalse(result.contains("at java."),
			"Output must not contain raw Java stack-trace lines (\"at java.\"); got:\n"
			+ result.substring(0, Math.min(result.length(), 200)));
	}

	/**
	 * SVY-21857 canary: a scope-scoped single test is launched as a method-level target and only that test is
	 * reported, not the similarly named sibling. The result is filtered by name, so the launched count itself is
	 * not observable here.
	 */
	@Test
	public void testRunTestMethod_scopeScoped_runsOnlyThatTest() throws Exception
	{
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, "globals", TIMEOUT_SECONDS));

		assertNotNull(result);
		assertFalse(result.startsWith("Error:"), "got: " + result);
		assertTrue(result.contains("Result: PASS"), "got: " + result);
		assertFalse(result.contains(KNOWN_PASSING_METHOD + "Too"), "sibling must not be returned; got: " + result);
	}

	/**
	 * SVY-21857 canary: a single-test run must not break running the whole scope afterwards. The fixture scope
	 * {@code globals} has two tests, so the whole-scope run must report both, with no failure left over from the
	 * single run.
	 */
	@Test
	public void testRunTestMethod_thenRunTestsSameScope_runsAllTests() throws Exception
	{
		String single = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, "globals", TIMEOUT_SECONDS));
		assertFalse(single.startsWith("Error:"), "single run failed; got: " + single);
		assertTrue(single.contains("Result: PASS"), "got: " + single);
		assertFalse(single.contains(KNOWN_PASSING_METHOD + "Too"), "sibling must not be in the single result; got: " + single);

		String whole = runOnBackgroundThread(() -> runner.runTests("globals", TIMEOUT_SECONDS));
		assertFalse(whole.startsWith("Error"), "whole-scope run failed; got: " + whole);
		assertTrue(whole.contains("All 2 test(s) passed!"), "both tests of the scope must run and pass; got: " + whole);
	}

	@Test
	public void testRunTestMethod_unknownMethodName_returnsNotFoundError() throws Exception
	{
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod("nonExistentMethod_xyz_abc_123", "ALL", TIMEOUT_SECONDS));

		assertNotNull(result);
		assertTrue(
			result.startsWith("Error: No test named 'nonExistentMethod_xyz_abc_123' found in scope 'ALL'."),
			"Unknown method name should produce a 'not found' error message; got:\n"
				+ result.substring(0, Math.min(result.length(), 200)));
	}

	@Test
	public void testRunTestMethod_withScopeAll_returnsValidOutput() throws Exception
	{
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, "ALL", TIMEOUT_SECONDS));

		assertNotNull(result, "runTestMethod with scope=ALL must not return null");
		assertFalse(result.isBlank(), "runTestMethod with scope=ALL should not return empty string");
	}

	@Test
	public void testRunTestMethod_withNullScope_returnsValidOutput() throws Exception
	{
		// null scope falls through to ALL inside buildTestTarget()
		String result = runOnBackgroundThread(
			() -> runner.runTestMethod(KNOWN_PASSING_METHOD, null, TIMEOUT_SECONDS));

		assertNotNull(result, "runTestMethod with scope=null must not return null");
		assertFalse(result.isBlank(), "runTestMethod with scope=null should not return empty string");
	}

	// -----------------------------------------------------------------------
	// Helpers
	// -----------------------------------------------------------------------

	/**
	 * Ensures {@code test_pilot_suite} is the active Servoy project.
	 */
	private void ensureActiveServoyProject() throws Exception
	{
		ensureTestSolutionInWorkspace(null, (solPrj, monitor) -> {
			try {
				writeProjectFile(solPrj, "globals.js",
						"/**\n * @properties={typeid:24,uuid:\"f1e2d3c4-b5a6-7890-fedc-ba9876543210\"}\n */\n"
							+ "function test_pilot_passesAlways() {\n\t// no-op: always passes\n}\n\n"
							+ "/**\n * @properties={typeid:24,uuid:\"a1b2c3d4-e5f6-7890-abcd-ef0123456789\"}\n */\n"
							+ "function test_pilot_passesAlwaysToo() {\n\t// similarly named sibling\n}\n",
						monitor);
			} catch (CoreException e) {
				fail("Can't create the globals.js file: " + e.getMessage());
			}
		});
		ensureActiveProject();
	}

}
