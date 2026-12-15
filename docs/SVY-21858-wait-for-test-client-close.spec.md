# Spec: SVY-21858 — Servoy AI: error "Running unit tests" when the active solution changes right after a test run

## 1. Goal
The Copilot JSUnit tools (`runTests`, `runTestMethod`) must hand the test result to the agent only after Servoy's
test client has finished closing. Today the result comes back while the core "Running unit tests" job is still
cleaning up the test client; an agent that switches the active solution in that moment makes Developer show an
internal-error dialog. After this change a solution switch right after a run is safe and the next run works normally.

## 2. Background

### 2.1 The Jira issue (SVY-21858, Bug, Servoy AI)
Error shown in Developer:
```
An internal error occurred during: "Running unit tests".
Cannot invoke "com.servoy.j2db.dataprocessing.ClientInfo.getUserUid()" because the return value of
"com.servoy.j2db.server.headlessclient.AbstractApplication.getClientInfo()" is null
```
Requested change: the result comes back only after the test client has closed.

Acceptance criteria (from the ticket):
- Switching the active solution right after a test run never shows the "Running unit tests" error above.
- The next test run works normally after such a switch.

Example (from the ticket): an agent runs the tests of `cloudSync_test`, gets "52 passed", and switches back to its
original solution in the same step. Today Developer shows the error; after the fix nothing appears.

The issue has no comments, links or attachments.

### 2.2 Root cause (from `docs/SVY-21858-triage.md`, authoritative)
- The "Running unit tests" job is core (servoy-eclipse `com.servoy.eclipse.jsunit.smart.RunClientTests`), created in
  `initializeAndRun`/`waitForSolutionToLoad`, scheduled with rule `com.servoy.eclipse.model.util.SerialRule.INSTANCE`.
- Its `run` calls `runJUnitClass(...)`, `writeCoverageIfAvailable()` and in `finally` `cleanUpAfterPrepare()`, which
  (inside `testApp.invokeAndWait`) does `closeSolution(false)`, `Thread.sleep(1000)`, `closeSolution(true)`,
  `testApp.logout(null)`, `getClientInfo().clearUserInfo()`, then `stopTesting()`: at least ~1 s after the last result.
- Copilot's `JSUnitRunnerService.runForTarget` returns as soon as `waitForSessionByLaunch` sees `started >= total`
  (`isTerminalRun`), i.e. when the last result arrives, before the core job even enters its `finally`. The `finally`
  in `runForTarget` only calls `launch.terminate()`, which does not wait for the job.
- A solution switch goes through `com.servoy.eclipse.core.Activator` → `DebugClientHandler.setSolution`, which
  `shutDown(true)`s every custom debug client including the JSUnit `DebugTestClient`; `ClientState.shutDown` sets
  `clientInfo = null`. The still-running cleanup then NPEs in `AbstractApplication.logout` / `clearUserInfo`.
- lts_2026 core has no null guard in `cleanUpAfterPrepare`; master (82a3053115, SVY-21680) has a check-then-act guard
  that narrows but does not close the window. Background only: no core change is part of this ticket (decided).
- `SerialRule` is identical on lts_2026 and master; `SerialRule.INSTANCE` is used only by `RunClientTests` on both.
  `com.servoy.eclipse.model` is already in the bundle's `Require-Bundle`; `org.eclipse.core.jobs` comes with
  `org.eclipse.core.runtime`. So the fix needs no new dependency and runs on every supported Servoy version.

### 2.3 Git history (from the triage)
- SVY-21241 (dc25c930, d2084b1e): session correlated by launch, wait for children.
- SVY-21414 (febafe85, 3a0b4580): terminal condition `started >= total` instead of `COMPLETED`/launch termination.
- SVY-21659 (7378d35c): `LaunchPromptSuppressor` around the launch.
- None of them waited for the core job's cleanup; this ticket is the missing last step, not a revert.

## 3. Design

### 3.1 Wait for the core job via its scheduling rule
In `JSUnitRunnerService.runForTarget`, after `waitForSessionByLaunch` has returned (normally **and** when it returned on
its own timeout, since the core job keeps running then) and after the existing `launch.terminate()` `finally`, wait
until `SerialRule.INSTANCE` is free, then return. The job manager runs a job with that rule only after the running
"Running unit tests" job (including its `finally` cleanup ending with `stopTesting()`) has finished.

Mechanism (chosen): **schedule a no-op `Job` with rule `SerialRule.INSTANCE` and `join(timeout, null)` it.**
- New private method, e.g. `private static boolean waitForTestClientClosed(long timeoutMs) throws InterruptedException`:
  create a `Job` (name e.g. `"Waiting for the JSUnit test client to close"`), `setSystem(true)`, `setRule(SerialRule.INSTANCE)`,
  `run` returns `Status.OK_STATUS`; `schedule()`; `boolean done = job.join(timeoutMs, null)`; if `!done`, `job.cancel()`
  (a waiting job that is cancelled is removed from the queue, so nothing lingers or runs later); return `done`.
- Why not `beginRule`/`endRule`: `IJobManager.beginRule` has no timeout, so a hung core cleanup would hang the tool call
  forever (cancelling it needs a second thread watching the monitor), and while held the rule would block the next core
  job. `Job.join(long, IProgressMonitor)` gives the bound directly and returns `false` on timeout.
- Why not find the job by name: depends on a UI string and races (triage approach 2).
- Rule conflicts: the calling thread holds no scheduling rule (the MCP request thread, the skill-test verifier and the
  integration tests' background thread never begin a rule), so joining cannot self-deadlock. `SerialRule.INSTANCE` is
  used only by `RunClientTests`, so only that job is waited for.
- Threading precondition: `runForTarget` must never run on the SWT UI thread (it already polls with `Thread.sleep` and
  `Display.syncExec`; all current callers are background threads). Document this in the method's Javadoc; no new guard.
- If `waitForSessionByLaunch` throws (interrupt), skip the wait and propagate as today. `InterruptedException` from
  `join` propagates the same way (callers already map it to "Error: Test run was interrupted.").
- The wait runs after `prompts.release()`: the launch prompts only need suppressing around our own launch, not for up
  to 30 s while waiting (a user launch in that window would otherwise get no prompts).

### 3.2 Timeout: a log warning only
- Constant in `JSUnitRunnerService`: `private static final long TEST_CLIENT_CLOSE_TIMEOUT_MS = 30_000L;` (with a
  Javadoc saying why: the cleanup takes ~1 s plus solution close/logout; 30 s covers a slow machine but never hangs).
- On timeout `runForTarget` logs one `ServoyLog.logWarning` ("the test client was still closing ... returning the result
  anyway") and returns the result unchanged. Nothing is added to the tool result: a slow cleanup does not change the
  test outcome, so it is not something for the agent or the chat UI (decided at review, replacing the earlier
  `RunResult.testClientClosed` flag and result note). `RunResult`, `runTestsInternal` and `runTestMethodInternal` stay
  unchanged.

### 3.3 Run paths covered
All go through `runForTarget`, so all get the wait:
- `runTests("ALL")` / `runTests(null)`: one run of the active solution.
- `runTests("MODULES")`: one run per module (grouped); each run waits, which also guarantees the next module's launch
  starts with a free client.
- `runTests("FORMS")`: one run per form (grouped), same.
- `runTests(<scope/form/module name>)`: via `buildTestTarget`.
- `runTestMethod(...)`: via `buildTestTarget`.
- Indirect callers: `ServoyTestingServer` MCP tools, `JsUnitVerifier` (skill test), the legacy `IRunJsUnitTestsTool`.

### 3.4 Unchanged
`waitForSessionByLaunch`, `isTerminalRun`, the launch-terminate `finally`, `LaunchPromptSuppressor`, result formatting,
`errorMarkerNote`, the MCP tool signatures. No change in servoy-eclipse/servoy-client, no MANIFEST change, no new seam.

## 4. Implementation plan
1. `bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/services/JSUnitRunnerService.java`:
   - add `TEST_CLIENT_CLOSE_TIMEOUT_MS` and `waitForTestClientClosed(long)`;
   - restructure `runForTarget`: keep the inner `try { result = waitForSessionByLaunch(...) } finally { terminate }`,
     release the launch prompts, then wait with `waitForTestClientClosed(TEST_CLIENT_CLOSE_TIMEOUT_MS)`, log a warning
     on timeout and return the result; extend its Javadoc (waits for the core cleanup; must not run on the UI thread).
   - imports (add by hand, keep the existing sorted groups): `org.eclipse.core.runtime.IProgressMonitor`,
     `org.eclipse.core.runtime.IStatus`, `org.eclipse.core.runtime.Status`, `org.eclipse.core.runtime.jobs.Job`,
     `com.servoy.eclipse.model.util.SerialRule` (only those actually used).
3. Compile check with `getCompilationErrors` on both changed files in the same `execute` script as the edit.

Implementation rules:
- Never run `formatFile`. Match the file's existing style: Allman braces (opening brace on its own line), tabs.
- Add imports by hand in sorted position; no wildcard imports; no unused imports.
- Check **warnings** (not only errors) on every changed file and fix any new ones; keep SpotBugs high-severity clean.
- Only API present unchanged on lts_2026 and master (`SerialRule.INSTANCE`, `Job`, `Job.join(long, IProgressMonitor)`).
- No production seam added only for tests.

## 5. Tests

### 5.1 Integration canary (integrationpde, full workbench)
Add one test method to the existing
`tests/com.servoy.eclipse.developer.mcp.integration.tests/src/test/java/com/servoy/eclipse/developer/mcp/integration/JSUnitRunnerIntegrationTest.java`
(active solution `test_pilot_suite`, one always-passing test; base `ServoyRunnerTestBaseCopy`, which already offers
`runOnBackgroundThread` and `ensureActiveProject`). Suggested name `runTests_thenSwitchSolutionImmediately_noRunningUnitTestsError`.
1. Register an `IJobChangeListener` (`JobChangeAdapter`) with `Job.getJobManager().addJobChangeListener(...)` that, on
   `done(IJobChangeEvent)`, records the event when `event.getJob().getName()` is `"Running unit tests"` and
   `event.getResult().getSeverity() == IStatus.ERROR` (thread-safe list). Remove the listener in a `finally`.
2. `runOnBackgroundThread(() -> runner.runTests("ALL", TIMEOUT_SECONDS))`; assert it passed (same assertions as the
   existing "ALL" test).
3. Immediately after it returns, switch the active solution: deactivate/activate via the Servoy model
   (`ServoyModelManager.getServoyModelManager().getServoyModel().setActiveProject(otherOrNull, true)` on the UI thread,
   the same way `TestUtilitiesClassCopy.ensureActiveProject` does it), then re-activate `test_pilot_suite` with
   `ensureActiveProject()`. A second solution is not required: switching to none and back exercises the same
   `DebugClientHandler.setSolution` → `shutDown` path; if the developer finds it does not, create a tiny second
   solution in the test workspace.
4. Wait for the job manager to be idle for `SerialRule.INSTANCE` (e.g. join a no-op job with that rule, bounded), then
   assert the recorded error list is empty. Also assert no `"Running unit tests"` job is still running at the moment
   `runTests` returned (record `Job.getJobManager().find(null)` names right after the return): this is the direct proof
   of the fix and fails without it, independent of timing luck.
5. Run `runTests("ALL", ...)` again and assert it passes (acceptance criterion 2).

Run it with `eclipse-pde_runJUnitPluginTests`, launcher `PDEIntegrationTestsBaseCopy-lts_2026` (and `-release` when
the workspace is on release), `className` = the test class; also re-run `JSUnitRunnerGroupedTest`,
`JSUnitRunnerLayer4Test` and `RunTestMethodIntegrationTest` as regression (grouped module runs, runTestMethod).

### 5.2 Plain JUnit
None: with the note dropped there is no pure piece left. Do **not** unit-test `waitForTestClientClosed` or mock
`Job`/`SerialRule`/`Display` (plain tests run without OSGi on Jenkins).

### 5.3 Manual
The ticket example: run the tests of `cloudSync_test` through the AI chat and let the agent switch back to its solution
in the same step; no "Running unit tests" error dialog appears and the next run works.

## 6. Acceptance criteria
- [ ] Switching the active solution right after a test run (runTests / runTestMethod) never shows the
      "Running unit tests" internal error (`ClientInfo.getUserUid()` NPE).
- [ ] The next test run after such a switch works normally.
- [ ] `runForTarget` returns only after the core "Running unit tests" job has finished, or after at most
      `TEST_CLIENT_CLOSE_TIMEOUT_MS` (30 s); on that timeout a warning is logged, the result is returned unchanged,
      and the tool call never hangs.
- [ ] Applies to runTests ALL/null, MODULES, FORMS, named scope, and runTestMethod.
- [ ] Works on Servoy lts_2026 and master (only `SerialRule.INSTANCE` + `Job` API used; no MANIFEST change).
- [ ] The canary in `JSUnitRunnerIntegrationTest` passes; existing JSUnit integration and plain tests stay green.
- [ ] Zero compilation errors and no new warnings in the changed files.

## 7. Out of scope
- Any servoy-eclipse / servoy-client change, including hardening `RunClientTests.cleanUpAfterPrepare` or backporting
  the SVY-21680 null guard to lts_2026. No core follow-up case (decided at the triage gate).
- Changing the terminal condition of `waitForSessionByLaunch` or the result format.
- Interactive (non-agent) test runs from the Script Unit Test view.

## 8. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Does "deactivate then re-activate the same solution" reliably reach `DebugClientHandler.setSolution` → `shutDown` of the test client in the canary, or is a second solution needed? | developer (verify while writing the canary) | open |
| Is 30 s the right bound for `TEST_CLIENT_CLOSE_TIMEOUT_MS`? Assumed: cleanup is normally ~1-2 s. | developer / reviewer | assumed |
| If the waiting no-op job is cancelled after a timeout while the core job is still running, confirm it is dropped and never runs later (Eclipse: cancelling a WAITING job removes it). | developer | assumed |
