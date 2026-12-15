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
package com.servoy.eclipse.developer.mcp.services;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.dltk.testing.DLTKTestingPlugin;
import org.eclipse.dltk.testing.model.ITestCaseElement;
import org.eclipse.dltk.testing.model.ITestElement;
import org.eclipse.dltk.testing.model.ITestElementContainer;
import org.eclipse.dltk.testing.model.ITestRunSession;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.swt.widgets.Display;

import com.servoy.eclipse.core.ServoyModelManager;
import com.servoy.eclipse.jsunit.actions.RunJSUnitHandler;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.model.test.TestTarget;
import com.servoy.eclipse.model.util.SerialRule;
import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.j2db.FlattenedSolution;
import com.servoy.j2db.persistence.Form;
import com.servoy.j2db.persistence.ScriptMethod;
import com.servoy.j2db.persistence.Solution;
import com.servoy.j2db.util.Pair;

/**
 * Service for launching JSUnit test runs and collecting results via the DLTK testing model.
 * Wraps the existing Servoy JSUnit Eclipse launch infrastructure.
 */
@Creatable
@SuppressWarnings("restriction")
public class JSUnitRunnerService
{
	private static final long POLL_INTERVAL_MS = 500;

	/**
	 * Getters for which {@link #readIntNoThrow} already logged an unavailability warning, so the
	 * (SVY-21414) terminal-condition degradation is reported once rather than every 500 ms poll.
	 */
	private static final java.util.Set<String> loggedMissingCounterGetters = java.util.concurrent.ConcurrentHashMap.newKeySet();

	public String runTests(String scopeOrAll, int timeoutSeconds)
	{
		return appendNote(runTestsInternal(scopeOrAll, timeoutSeconds), errorMarkerNote());
	}

	private String runTestsInternal(String scopeOrAll, int timeoutSeconds)
	{
		ServoyProject activeProject = getActiveProject();
		if (activeProject == null)
			return "Error: No active Servoy project found. Please open a Servoy solution.";

		Solution activeSolution = activeProject.getSolution();
		if (activeSolution == null)
			return "Error: No active Servoy solution found.";

		try
		{
			if ("MODULES".equalsIgnoreCase(scopeOrAll != null ? scopeOrAll.trim() : ""))
			{
				FlattenedSolution flattenedSolution = activeProject.getEditingFlattenedSolution();
				Solution[] modules = flattenedSolution != null ? flattenedSolution.getModules() : null;
				if (modules == null || modules.length == 0)
					return "No modules found in the active solution.";

				List<String> moduleNames = new ArrayList<>();
				List<RunResult> moduleResults = new ArrayList<>();
				for (Solution module : modules)
				{
					RunResult runResult = runForTarget(new TestTarget(module), timeoutSeconds);
					moduleNames.add(module.getName());
					moduleResults.add(runResult);
				}

				String[] result = new String[1];
				Display.getDefault().syncExec(() -> result[0] = formatGroupedResults("Modules", moduleNames, moduleResults));
				return result[0];
			}

			if ("FORMS".equalsIgnoreCase(scopeOrAll != null ? scopeOrAll.trim() : ""))
			{
				List<String> formNames = new ArrayList<>();
				List<RunResult> formRuns = new ArrayList<>();

				Iterator<Form> formIt = activeSolution.getForms(null, true);
				while (formIt != null && formIt.hasNext())
				{
					Form form = formIt.next();
					RunResult runResult = runForTarget(new TestTarget(form), timeoutSeconds);
					formNames.add(form.getName());
					formRuns.add(runResult);
				}

				if (formNames.isEmpty())
					return "No forms found in the active solution.";

				String[] result = new String[1];
				Display.getDefault().syncExec(() -> result[0] = formatGroupedResults("Forms", formNames, formRuns));
				return result[0];
			}

			// ALL (or null): run the active solution's own tests in a SINGLE test run, without
			// descending into its referenced modules. TestTarget(activeSolution, true) sets the
			// excludeModules flag, which SolutionJSUnitSuiteCodeBuilder honours by skipping the
			// module-inspection block — so the whole main solution (globals + forms) runs as one
			// suite/session (the same shape the classic "Run all" produces), just without the
			// "Modules" sub-suite. This replaces an earlier per-scope/per-form fan-out that
			// produced one launch per scope/form (fragmented sessions and N cold starts).
			if (scopeOrAll == null || "ALL".equalsIgnoreCase(scopeOrAll.trim()))
			{
				RunResult runResult = runForTarget(new TestTarget(activeSolution), timeoutSeconds);

				if (runResult.session() == null)
					return "Error: Test run timed out after " + timeoutSeconds + " seconds. " +
						"Ensure the Servoy Application Server is running and the solution starts in JSUnit mode.";

				String incompleteRunDetails = "";
				if (!runResult.finishedBeforeTimeout())
				{
					incompleteRunDetails = "Error - Timed out while running! Partial results follow:\n";
				}

				String[] result = new String[1];
				Display.getDefault().syncExec(() -> result[0] = formatResults(runResult.session()));
				return incompleteRunDetails + result[0];
			}

			TestTarget target = buildTestTarget(scopeOrAll, activeProject);
			RunResult runResult = runForTarget(target, timeoutSeconds);

			if (runResult.session() == null)
				return "Error: Test run timed out after " + timeoutSeconds + " seconds. " +
					"Ensure the Servoy Application Server is running and the solution starts in JSUnit mode.";

			String incompleteRunDetails = "";
			if (runResult.session() != null && !runResult.finishedBeforeTimeout())
			{
				incompleteRunDetails = "Error - Timed out while running! Partial results follow:\n";
			}

			String[] result = new String[1];
			Display.getDefault().syncExec(() -> result[0] = formatResults(runResult.session()));
			return incompleteRunDetails + result[0];
		}
		catch (CoreException e)
		{
			ServoyLog.logError("Error creating or launching JSUnit configuration", e);
			return "Error launching JSUnit tests: " + e.getMessage();
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
			return "Error: Test run was interrupted.";
		}
	}

	public String runTestMethod(String testMethodName, String scopeOrAll, int timeoutSeconds)
	{
		if (testMethodName == null || testMethodName.isBlank())
			return "Error: testMethodName must not be empty.";
		return appendNote(runTestMethodInternal(testMethodName, scopeOrAll, timeoutSeconds), errorMarkerNote());
	}

	private String runTestMethodInternal(String testMethodName, String scopeOrAll, int timeoutSeconds)
	{
		if (testMethodName == null || testMethodName.isBlank())
			return "Error: testMethodName must not be empty.";

		ServoyProject activeProject = getActiveProject();
		if (activeProject == null)
			return "Error: No active Servoy project found. Please open a Servoy solution.";

		Solution activeSolution = activeProject.getSolution();
		if (activeSolution == null)
			return "Error: No active Servoy solution found.";

		try
		{
			TestTarget target = narrowToMethod(buildTestTarget(scopeOrAll, activeProject), testMethodName, activeProject);
			RunResult runResult = runForTarget(target, timeoutSeconds);

			if (runResult.session() == null)
				return "Error: Test run timed out after " + timeoutSeconds + " seconds, before really starting. " +
					"Ensure the Servoy Application Server is running and the solution starts in JSUnit mode.";
			
			String incompleteRunDetails = "";
			if (runResult.session() != null && !runResult.finishedBeforeTimeout())
			{
				incompleteRunDetails = "Error - Timed out while running! Partial results follow:\n";
			}

			List<ITestCaseElement> allCases = new ArrayList<>();
			Display.getDefault().syncExec(() -> collectTestCases(runResult.session().getChildren(), allCases));

			List<ITestCaseElement> matches = matchByName(allCases, testMethodName);

			if (matches.isEmpty())
			{
				String available = allCases.stream()
					.map(ITestCaseElement::getTestName)
					.collect(java.util.stream.Collectors.joining(", "));
				return "Error: No test named '" + testMethodName + "' found in scope '" + scopeOrAll +
					"'. Tests found: " + available + "\n" + incompleteRunDetails;
			}

			String[] result = new String[1];
			Display.getDefault().syncExec(() -> result[0] = formatSingleMethodResult(testMethodName, matches));
			return incompleteRunDetails + result[0];
		}
		catch (CoreException e)
		{
			ServoyLog.logError("Error creating or launching JSUnit configuration", e);
			return "Error launching JSUnit tests: " + e.getMessage();
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
			return "Error: Test run was interrupted.";
		}
	}

	/** The test cases whose name equals {@code testMethodName} (trimmed, case-insensitive), not merely contains it. */
	static List<ITestCaseElement> matchByName(List<ITestCaseElement> allCases, String testMethodName)
	{
		return allCases.stream()
			.filter(t -> t.getTestName() != null && t.getTestName().equalsIgnoreCase(testMethodName.trim()))
			.collect(java.util.stream.Collectors.toList());
	}

	private String formatSingleMethodResult(String methodName, List<ITestCaseElement> matches)
	{
		StringBuilder sb = new StringBuilder();
		sb.append("**runTestMethod: ").append(methodName).append("**\n\n");

		boolean multipleMatches = matches.size() > 1;

		for (ITestCaseElement testCase : matches)
		{
			ITestElement.Result result = testCase.getTestResult(false);

			String resultLabel;
			if (result == ITestElement.Result.OK)
				resultLabel = "PASS";
			else if (result == ITestElement.Result.FAILURE)
				resultLabel = "FAIL";
			else if (result == ITestElement.Result.ERROR)
				resultLabel = "ERROR";
			else
				resultLabel = "IGNORED";

			if (multipleMatches)
				sb.append(testCase.getTestName()).append(": ");

			sb.append("Result: ").append(resultLabel).append("\n");

			ITestElement.FailureTrace trace = testCase.getFailureTrace();
			if (trace != null)
			{
				if (result == ITestElement.Result.FAILURE && trace.getExpected() != null)
				{
					sb.append("   Expected: ").append(trace.getExpected()).append("\n");
					sb.append("   Actual:   ").append(trace.getActual()).append("\n");
				}
				String traceText = trace.getTrace();
				if (traceText != null)
				{
					String[] lines = traceText.split("\n", 6);
					for (int i = 0; i < Math.min(lines.length, 5); i++)
					{
						sb.append("   ").append(lines[i].trim()).append("\n");
					}
				}
			}
		}

		return sb.toString();
	}

	/**
	 * Launches the tests of {@code target}, waits for the results and then waits (at most
	 * {@link #TEST_CLIENT_CLOSE_TIMEOUT_MS}) until the core "Running unit tests" job has finished its test client
	 * cleanup, so a solution switch right after the run does not hit a half-closed client (SVY-21858).
	 * Must not run on the SWT UI thread (it polls with {@code Thread.sleep}, uses {@code Display.syncExec} and joins a job).
	 *
	 * @return the test run session if it was found; and the boolean is true if the session finished running; false if it was stopped after the timeout
	 */
	RunResult runForTarget(TestTarget target, int timeoutSeconds) throws CoreException, InterruptedException
	{
		ILaunchConfiguration config = new RunJSUnitHandler().findSmartClientTestLaunchConfiguration(target);

		// No user is at the dialog for an agent-requested run: without this the launch can open
		// "Errors in project - Are you sure you want to launch?" (or a save-dirty-editors prompt)
		// and the tool call waits until someone clicks it (SVY-21659). The error markers are
		// reported in the tool result instead (errorMarkerNote).
		LaunchPromptSuppressor prompts = getLaunchPromptSuppressor();
		RunResult result;
		prompts.acquire();
		try
		{
			ILaunch launch = config.launch(ILaunchManager.RUN_MODE, null);
			try
			{
				result = waitForSessionByLaunch(launch, timeoutSeconds * 1000L);
			}
			finally
			{
				if (!launch.isTerminated())
				{
					try
					{
						launch.terminate();
					}
					catch (Exception ignored)
					{
						ServoyLog.logWarning("Could not terminate JSUnit launch after tests", null);
					}
				}
			}
		}
		finally
		{
			// the prompts only need suppressing around our own launch, not while waiting below
			prompts.release();
		}
		// the core job still runs its cleanup (close solution, logout) after the last result, also after a timeout
		if (!waitForTestClientClosed(TEST_CLIENT_CLOSE_TIMEOUT_MS))
		{
			ServoyLog.logWarning("JSUnit runner: the test client was still closing " + TEST_CLIENT_CLOSE_TIMEOUT_MS +
				" ms after the test run; returning the result anyway (SVY-21858)", null);
		}
		return result;
	}

	/**
	 * How long {@link #runForTarget} waits, after the last result arrived, for the core "Running unit tests" job to
	 * finish its test client cleanup (close solution, logout, stopTesting; SVY-21858). The cleanup takes ~1 s plus
	 * the solution close/logout; 30 s covers a slow machine but never hangs the tool call.
	 */
	private static final long TEST_CLIENT_CLOSE_TIMEOUT_MS = 30_000L;

	/**
	 * Waits until {@link SerialRule#INSTANCE} is free, i.e. until the core "Running unit tests" job (which runs with
	 * that rule, including its cleanup) has finished, by scheduling a no-op job with the same rule and joining it.
	 * Must not be called while holding a scheduling rule or on the UI thread.
	 * <p>
	 * Limit: the core "Running unit tests" job is only scheduled from inside the "Starting unit test client" job. When a
	 * run times out before the client even started, this no-op job can run between the two and return too early;
	 * that result is already an error, so this is accepted.
	 *
	 * @param timeoutMs the maximum time to wait
	 * @return true if the core job had finished within the timeout, false otherwise
	 * @throws InterruptedException if the waiting thread is interrupted
	 */
	private static boolean waitForTestClientClosed(long timeoutMs) throws InterruptedException
	{
		Job job = new Job("Waiting for the JSUnit test client to close")
		{
			@Override
			protected IStatus run(IProgressMonitor monitor)
			{
				return Status.OK_STATUS;
			}
		};
		job.setSystem(true);
		job.setRule(SerialRule.INSTANCE);
		job.schedule();
		boolean done = job.join(timeoutMs, null);
		if (!done)
		{
			// a waiting job that is cancelled is removed from the queue, so it never runs later
			job.cancel();
		}
		return done;
	}

	/** Seam: the prompt suppressor used around each launch, shared by all runs. */
	protected LaunchPromptSuppressor getLaunchPromptSuppressor()
	{
		return SharedLaunchPrompts.INSTANCE;
	}

	/** Lazy holder, so the preference nodes are only touched when a launch actually happens. */
	private static final class SharedLaunchPrompts
	{
		static final LaunchPromptSuppressor INSTANCE = LaunchPromptSuppressor.forInstanceScope();
	}

	/** Seam: the active project (a plain unit test cannot load {@link ServoyModelManager}). */
	protected ServoyProject getActiveProject()
	{
		return ServoyModelManager.getServoyModelManager().getServoyModel().getActiveProject();
	}

	/** Seam: the active solution and its modules, whose error markers the launch would have prompted about. */
	protected ServoyProject[] getProjectsToCheckForErrors()
	{
		return ServoyModelManager.getServoyModelManager().getServoyModel().getModulesOfActiveProject();
	}

	/** At most this many error markers are listed in the note. */
	static final int MAX_LISTED_ERROR_MARKERS = 10;

	/**
	 * @return a note listing the error markers of the active solution and its modules, or
	 *         {@code null} when there are none (or they cannot be read)
	 */
	protected String errorMarkerNote()
	{
		try
		{
			ServoyProject[] projects = getProjectsToCheckForErrors();
			if (projects == null) return null;
			List<String> lines = new ArrayList<>();
			int total = 0;
			for (ServoyProject sp : projects)
			{
				IProject project = sp != null ? sp.getProject() : null;
				if (project == null || !project.isAccessible()) continue;
				for (IMarker marker : project.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE))
				{
					if (marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO) != IMarker.SEVERITY_ERROR) continue;
					total++;
					if (lines.size() < MAX_LISTED_ERROR_MARKERS)
					{
						IResource res = marker.getResource();
						int line = marker.getAttribute(IMarker.LINE_NUMBER, -1);
						lines.add((res != null ? res.getFullPath().toString() : project.getName()) + (line > 0 ? ":" + line : "") +
							" " + marker.getAttribute(IMarker.MESSAGE, ""));
					}
				}
			}
			return formatErrorMarkerNote(lines, total);
		}
		catch (CoreException | RuntimeException e)
		{
			ServoyLog.logWarning("JSUnit runner: could not read the solution's error markers", e);
			return null;
		}
	}

	/**
	 * Formats the error-marker note appended to a run result. Worded so the skill-test result parser
	 * does not read it as a test failure: no line starts with FAIL/ERROR and there is no
	 * "&lt;n&gt; error(s)" phrase.
	 *
	 * @param lines the listed markers ({@code path[:line] message}), at most {@link #MAX_LISTED_ERROR_MARKERS}
	 * @param total the total number of error markers
	 * @return the note, or {@code null} when {@code total} is 0
	 */
	public static String formatErrorMarkerNote(List<String> lines, int total)
	{
		if (total <= 0) return null;
		StringBuilder sb = new StringBuilder();
		sb.append("**Note:** the active solution or its modules have problem markers of severity error (count: ").append(total)
			.append("). The launch confirmation for them was skipped; they may affect the results:\n");
		for (String line : lines)
		{
			sb.append("- ").append(line.replace('\n', ' ').replace('\r', ' ')).append("\n");
		}
		if (total > lines.size()) sb.append("- ... and ").append(total - lines.size()).append(" more\n");
		return sb.toString();
	}

	/**
	 * @return {@code result} followed by {@code note} (a blank line between), or {@code result} when
	 *         there is no note
	 */
	public static String appendNote(String result, String note)
	{
		if (note == null || note.isBlank()) return result;
		if (result == null || result.isBlank()) return note;
		return result + (result.endsWith("\n") ? "\n" : "\n\n") + note;
	}

	/**
	 * Narrows a form or global scope target to the single named test method, so that only that test (with the
	 * setUp/tearDown of its form or scope) is launched, like running one test from the Script Unit Test view.
	 * ALL/null and module targets, and names that are not a method of that form/scope, keep the wide target;
	 * the result is then filtered by name.
	 */
	private TestTarget narrowToMethod(TestTarget target, String testMethodName, ServoyProject activeProject)
	{
		String methodName = testMethodName.trim();
		Form form = target.getFormToTest();
		if (form != null)
		{
			ScriptMethod method = form.getScriptMethod(methodName);
			return method != null ? new TestTarget(form, method) : target;
		}

		Pair<Solution, String> scope = target.getGlobalScopeToTest();
		FlattenedSolution flattenedSolution = activeProject.getEditingFlattenedSolution();
		if (scope != null && flattenedSolution != null)
		{
			ScriptMethod method = flattenedSolution.getScriptMethod(scope.getRight(), methodName);
			return method != null ? new TestTarget(scope.getRight(), method) : target;
		}
		return target;
	}

	private TestTarget buildTestTarget(String scopeOrAll, ServoyProject activeProject)
	{
		Solution activeSolution = activeProject.getSolution();

		// Note: here ALL/null resolves to the whole flattened solution (main + modules) on
		// purpose — buildTestTarget backs runTestMethod, where the caller wants to locate a named
		// method anywhere in the solution tree. This is deliberately NOT the same as runTests'
		// ALL, which narrows to the main solution's own scopes/forms (see runTests). Do not
		// "unify" the two.
		if (scopeOrAll == null || "ALL".equalsIgnoreCase(scopeOrAll.trim()))
			return new TestTarget(activeSolution);

		String scopeName = scopeOrAll.trim();
		if (scopeName.endsWith(".js"))
			scopeName = scopeName.substring(0, scopeName.length() - 3);

		int lastSlash = scopeName.lastIndexOf('/');
		if (lastSlash >= 0)
			scopeName = scopeName.substring(lastSlash + 1);

		int lastDot = scopeName.lastIndexOf('.');
		if (lastDot >= 0)
			scopeName = scopeName.substring(lastDot + 1);

		Form form = null;
		FlattenedSolution flattenedSolution = activeProject.getEditingFlattenedSolution();
		if (flattenedSolution != null)
		{
			form = flattenedSolution.getForm(scopeName);
		}
		if (form == null)
		{
			Iterator<Form> it = activeSolution.getForms(null, true);
			while (it.hasNext())
			{
				Form candidate = it.next();
				if (scopeName.equals(candidate.getName()))
				{
					form = candidate;
					break;
				}
			}
		}
		if (form != null)
			return new TestTarget(form);

		if (flattenedSolution != null)
		{
			Solution[] modules = flattenedSolution.getModules();
			if (modules != null)
			{
				for (Solution module : modules)
				{
					if (scopeName.equalsIgnoreCase(module.getName()))
						return new TestTarget(module);
				}
			}
		}

		return new TestTarget(new Pair<>(activeSolution, scopeName));
	}

	/**
	 * Waits for the DLTK test run session associated with the given launch to be populated with
	 * results (children). Correlates by the launch object itself via
	 * {@code DLTKTestingModel.getTestRunSession(ILaunch)}, so it is robust against interleaved
	 * runs of other launches.
	 * <p>
	 * The smart client startup (start client + wait for solution to load + runJUnitClass) can take
	 * significantly longer than a single test's timeout under a cold headless launch, so this waits
	 * up to a generous ceiling for the session to appear and get populated.
	 * <p>
	 * Terminal condition: the run is only reported as finished once the session has <b>children
	 * AND every planned test has reported a result</b> ({@code startedCount >= totalCount}, with
	 * {@code totalCount > 0}) — see {@link #isTerminalRun(int, int, int)}. DLTK bridges results
	 * into the session <i>incrementally</i> for large multi-batch suites, so neither
	 * {@code ProgressState.COMPLETED} (flips true per sub-suite batch) nor {@code launch}
	 * termination (only happens after this wait returns) is a reliable whole-run signal; the
	 * started/total counters are (they are what the Script Unit Test view shows). The
	 * "children present" guard preserves the SVY-21241 fix (a freshly-created empty session with
	 * {@code total=0} is not treated as done).
	 */
	private RunResult waitForSessionByLaunch(ILaunch launch, long timeoutMs) throws InterruptedException
	{
		// Correlate session by launch object; robust against interleaved runs.
		// Use the caller-provided timeout (with a modest floor). The caller is responsible for
		// passing a value large enough to cover a cold smart-client startup + solution load.
		long effectiveTimeout = Math.max(timeoutMs, 30_000L);
		long deadline = System.currentTimeMillis() + effectiveTimeout;

		while (System.currentTimeMillis() < deadline)
		{
			ITestRunSession[] found = new ITestRunSession[1];
			int[] childCount = new int[1];
			// counts: [0]=startedCount, [1]=totalCount
			int[] counts = new int[2];

			Display.getDefault().syncExec(() -> {
				ITestRunSession session = DLTKTestingPlugin.getModel().getTestRunSession(launch);
				if (session != null)
				{
					found[0] = session;
					ITestElement[] children = session.getChildren();
					childCount[0] = children == null ? 0 : children.length;
					// getStartedCount / getTotalCount live on the internal TestRunSession, not the
					// ITestRunSession interface, so read them reflectively (no hard restriction dep).
					counts[0] = readIntNoThrow(session, "getStartedCount");
					counts[1] = readIntNoThrow(session, "getTotalCount");
				}
			});

			// Return only once every planned test has reported a result. The DLTK session's
			// started/total counters are exactly what the Script Unit Test view shows as
			// "Runs: started/total"; started>=total (with total>0) is the true end of the WHOLE
			// run. This was chosen over two signals that proved wrong in practice (SVY-21414):
			//   - getProgressState()==COMPLETED flips true at the end of EACH sub-suite batch
			//     (ScriptUnitTestRunNotifier fires testTerminated per notifier), so it read
			//     COMPLETED mid-run and returned a partial count; and
			//   - launch.isTerminated() never becomes true during the run (the launch is only
			//     terminated by this class's own finally, AFTER this wait returns), so waiting on
			//     it just ran to the timeout and returned partial.
			// total is known up front and only grows as the tree is bridged, while started climbs
			// to meet it, so started>=total does not false-trigger early.
			if (found[0] != null && isTerminalRun(childCount[0], counts[0], counts[1]))
			{
				return new RunResult(found[0], true);
			}

			Thread.sleep(POLL_INTERVAL_MS);
		}

		ITestRunSession[] fallback = new ITestRunSession[1];
		Display.getDefault().syncExec(() -> fallback[0] = DLTKTestingPlugin.getModel().getTestRunSession(launch));
		return new RunResult(fallback[0], false);
	}

	/**
	 * Pure terminal-condition decision for the poll loop, extracted so it can be unit-tested
	 * without an Eclipse workbench / DLTK model / {@code Display}.
	 * <p>
	 * A run is a terminal success only when the DLTK session has children ({@code childCount > 0})
	 * AND every planned test has reported a result ({@code totalCount > 0 && startedCount >=
	 * totalCount}). {@code startedCount}/{@code totalCount} are the same numbers the Script Unit
	 * Test view shows as "Runs: started/total"; {@code total} is known up front and only grows as
	 * the suite tree is bridged in, while {@code started} climbs to meet it, so
	 * {@code started >= total} becomes true only at the true end of the WHOLE run — it does not
	 * false-trigger between sub-suite batches.
	 * <p>
	 * <b>Why not the progress state or the launch (SVY-21414, confirmed by a logged run):</b>
	 * <ul>
	 * <li>{@code ProgressState.COMPLETED} flips true at the end of EACH sub-suite batch — the
	 * Servoy bridge ({@code ScriptUnitTestRunNotifier}) fires {@code testTerminated} per notifier —
	 * so it read COMPLETED mid-run and returned a partial count (243 of 667).</li>
	 * <li>{@code launch.isTerminated()} never becomes true during the run: the launch is only
	 * terminated by this class's own {@code finally}, AFTER this wait returns. A logged 658-test
	 * run showed {@code launchTerminated=false} for 20+ seconds after {@code started=658/total=658},
	 * i.e. waiting on it just runs to the timeout and returns partial.</li>
	 * </ul>
	 * The {@code childCount > 0} guard also preserves the SVY-21241 fix (a freshly-created empty
	 * session that reports {@code total=0} must not be treated as done).
	 *
	 * @param childCount   number of children currently bridged into the session
	 * @param startedCount number of tests that have reported a result so far
	 * @param totalCount   number of planned tests (0 until the tree starts bridging in)
	 * @return {@code true} if the whole run should be reported as finished now
	 */
	public static boolean isTerminalRun(int childCount, int startedCount, int totalCount)
	{
		if (childCount <= 0)
			return false;
		return totalCount > 0 && startedCount >= totalCount; // whole-run done: all planned tests reported
	}

	/**
	 * Reflectively reads a zero-arg {@code int}-returning getter (e.g. {@code getStartedCount},
	 * {@code getTotalCount}) off the DLTK session implementation. The counters are declared on the
	 * internal {@code org.eclipse.dltk.internal.testing.model.TestRunSession}, not on the
	 * {@link ITestRunSession} interface, so read them without a hard restriction dependency.
	 * Returns {@code -1} if the getter is unavailable.
	 */
	private static int readIntNoThrow(Object target, String getter)
	{
		if (target == null)
			return -1;
		try
		{
			Object v = target.getClass().getMethod(getter).invoke(target);
			return v instanceof Integer ? ((Integer)v).intValue() : -1;
		}
		catch (Exception ex)
		{
			// SVY-21414: the whole-run terminal condition (started >= total) depends on these
			// reflective counters. If a getter is gone (DLTK version/API change), isTerminalRun can
			// never be satisfied and every run degrades to a misleading timeout, so warn (once per
			// getter) to make that failure mode diagnosable instead of silent.
			if (loggedMissingCounterGetters.add(getter))
			{
				ServoyLog.logWarning(
					"JSUnit runner: could not read DLTK session counter '" + getter + "' reflectively; " +
						"run-completion detection may fall back to the timeout and report partial results.",
					ex);
			}
			return -1;
		}
	}

	private String formatGroupedResults(String groupType, List<String> names, List<RunResult> moduleRunResults)
	{
		StringBuilder sb = new StringBuilder();
		sb.append("**JSUnit Test Results - ").append(groupType).append("**\n\n");

		long totalPassed = 0, totalFailed = 0, totalErrors = 0, totalIgnored = 0;
		List<String> details = new ArrayList<>();

		for (int i = 0; i < names.size(); i++)
		{
			String name = names.get(i);
			RunResult runResult = moduleRunResults.get(i);

			if (runResult.session() == null)
			{
				details.add("\n**" + name + "** Error - timed out before really starting.");
				continue;
			}

			if (runResult.session() != null && !runResult.finishedBeforeTimeout())
			{
				details.add("\n**" + name + "** Error - timed out while running! Partial results follow:\n");
			}

			List<ITestCaseElement> testCases = new ArrayList<>();
			collectTestCases(runResult.session().getChildren(), testCases);

			long passed = testCases.stream().filter(t -> t.getTestResult(false) == ITestElement.Result.OK).count();
			long failed = testCases.stream().filter(t -> t.getTestResult(false) == ITestElement.Result.FAILURE).count();
			long errors = testCases.stream().filter(t -> t.getTestResult(false) == ITestElement.Result.ERROR).count();
			long ignored = testCases.stream().filter(t -> t.getTestResult(false) == ITestElement.Result.IGNORED).count();

			totalPassed += passed;
			totalFailed += failed;
			totalErrors += errors;
			totalIgnored += ignored;

			StringBuilder detail = new StringBuilder();
			detail.append("\n**").append(name).append("** - ");
			detail.append("Passed: ").append(passed).append("  Failed: ").append(failed).append("  Errors: ").append(errors);
			if (ignored > 0) detail.append("  Ignored: ").append(ignored);

			for (ITestCaseElement testCase : testCases)
			{
				ITestElement.Result result = testCase.getTestResult(false);
				if (result != ITestElement.Result.FAILURE && result != ITestElement.Result.ERROR)
					continue;

				String icon = result == ITestElement.Result.FAILURE ? "FAIL" : "ERROR";
				detail.append("\n  ").append(icon).append(" ").append(testCase.getTestName());

				ITestElement.FailureTrace trace = testCase.getFailureTrace();
				if (trace != null)
				{
					if (trace.getExpected() != null)
					{
						detail.append(" - expected: ").append(trace.getExpected())
							.append(", actual: ").append(trace.getActual());
					}
					else if (trace.getTrace() != null)
					{
						String[] lines = trace.getTrace().split("\n", 3);
						if (lines.length > 0) detail.append(": ").append(lines[0].trim());
					}
				}
			}
			details.add(detail.toString());
		}

		sb.append("| Passed | Failed | Errors | Ignored |\n");
		sb.append("|:------:|:------:|:------:|:-------:|\n");
		sb.append("| **").append(totalPassed).append("**");
		sb.append(" | **").append(totalFailed).append("**");
		sb.append(" | **").append(totalErrors).append("**");
		sb.append(" | **").append(totalIgnored).append("** |\n");
		sb.append("\n**Per ").append(groupType.toLowerCase()).append(":**");
		for (String detail : details)
			sb.append(detail).append("\n");

		return sb.toString();
	}

	private String formatResults(ITestRunSession session)
	{
		List<ITestCaseElement> testCases = new ArrayList<>();
		collectTestCases(session.getChildren(), testCases);

		long passed = testCases.stream().filter(t -> t.getTestResult(false) == ITestElement.Result.OK).count();
		long failed = testCases.stream().filter(t -> t.getTestResult(false) == ITestElement.Result.FAILURE).count();
		long errors = testCases.stream().filter(t -> t.getTestResult(false) == ITestElement.Result.ERROR).count();
		long ignored = testCases.stream().filter(t -> t.getTestResult(false) == ITestElement.Result.IGNORED).count();

		StringBuilder sb = new StringBuilder();
		sb.append("**JSUnit Test Results**\n\n");

		sb.append("| Passed | Failed | Errors | Ignored |\n");
		sb.append("|:------:|:------:|:------:|:-------:|\n");
		sb.append("| **").append(passed).append("**");
		sb.append(" | **").append(failed).append("**");
		sb.append(" | **").append(errors).append("**");
		sb.append(" | **").append(ignored).append("** |\n");

		if (failed == 0 && errors == 0)
		{
			sb.append("\nAll ").append(passed).append(" test(s) passed!");
			return sb.toString();
		}

		sb.append("\n**Failed / Error tests:**\n");
		for (ITestCaseElement testCase : testCases)
		{
			ITestElement.Result result = testCase.getTestResult(false);
			if (result != ITestElement.Result.FAILURE && result != ITestElement.Result.ERROR)
				continue;

			String icon = result == ITestElement.Result.FAILURE ? "FAIL" : "ERROR";
			sb.append("\n").append(icon).append(" ").append(testCase.getTestName()).append("\n");

			ITestElement.FailureTrace trace = testCase.getFailureTrace();
			if (trace != null)
			{
				if (trace.getExpected() != null)
				{
					sb.append("   Expected: ").append(trace.getExpected()).append("\n");
					sb.append("   Actual:   ").append(trace.getActual()).append("\n");
				}
				String traceText = trace.getTrace();
				if (traceText != null)
				{
					String[] lines = traceText.split("\n", 6);
					for (int i = 0; i < Math.min(lines.length, 5); i++)
					{
						sb.append("   ").append(lines[i].trim()).append("\n");
					}
				}
			}
		}

		return sb.toString();
	}

	private void collectTestCases(ITestElement[] elements, List<ITestCaseElement> results)
	{
		for (ITestElement element : elements)
		{
			if (element instanceof ITestElementContainer container)
				collectTestCases(container.getChildren(), results);
			else if (element instanceof ITestCaseElement testCase)
				results.add(testCase);
		}
	}
}
