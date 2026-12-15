Owner: **Servoy-Copilot** (bundle `com.servoy.eclipse.developer.mcp`, `JSUnitRunnerService`), so the fix can be done in this lts_2026 checkout; no switch to master is needed.

# Triage Report — SVY-21858

**Subject:** Servoy AI: error "Running unit tests" when the active solution changes right after a test run

**Verdict:** PROCEED

## Reported problem
After an agent test run (e.g. cloudSync_test, "52 passed"), the agent switches the active solution back right away. Developer then shows:
`An internal error occurred during: "Running unit tests". Cannot invoke "ClientInfo.getUserUid()" because the return value of "AbstractApplication.getClientInfo()" is null`.
Acceptance criteria: no such error after a switch right after a run, and the next run works normally.
Proposed solution in the ticket: Copilot should return the result only after the test client has closed. No comments, links or attachments.

## Root-cause assessment
Race between the Copilot tool returning and the core job's cleanup.

1. **The "Running unit tests" job is core** (servoy-eclipse, both lts_2026 and master): `com.servoy.eclipse.jsunit.smart.RunClientTests.initializeAndRun` creates `new Job("Running unit tests")` (`waitForSolutionToLoad`). Its `run` calls `runJUnitClass(...)`, `writeCoverageIfAvailable()`, and in `finally` `cleanUpAfterPrepare()`. That cleanup does, inside `testApp.invokeAndWait`: `closeSolution(false)`, `Thread.sleep(1000)`, `closeSolution(true)`, `testApp.logout(null)`, `testApp.getClientInfo().clearUserInfo()`, then `testApp.stopTesting()`. So it takes at least ~1 s after the last test result.
2. **Copilot returns before that cleanup.** `JSUnitRunnerService.runForTarget` launches the config and returns from `waitForSessionByLaunch` as soon as the DLTK session reports `started >= total` (`isTerminalRun`). That is when the last test result arrives, which is before the core job has even entered its `finally`. The `finally` in `runForTarget` only calls `launch.terminate()`, which does not wait for the job.
3. **The NPE.** Switching the active solution goes through `com.servoy.eclipse.core.Activator` (line ~812) → `DebugClientHandler.setSolution` (servoy-client `servoy_debug`), which calls `shutDown(true)` on every custom debug client, including the JSUnit `DebugTestClient`. `ClientState.shutDown` sets `clientInfo = null` (ClientState.java line 1204). The still-running cleanup then calls `AbstractApplication.logout` (line 214: `if (getClientInfo().getUserUid() != null)`) or `getClientInfo().clearUserInfo()` and throws NPE; Eclipse reports it as an internal error of the "Running unit tests" job.

Version difference in core (checked both checkouts):
- **lts_2026** (`git_2026.3/servoy-eclipse`, last change to the file 2735576065, 2026-07-24): `cleanUpAfterPrepare` has **no** null guard.
- **master** (`git_master/servoy-eclipse`): commit 82a3053115 (2026-10-28, SVY-21680) added `if (testApp.getClientInfo() != null)` around `logout` / `clearUserInfo`. This narrows the window but does not close it: the check and the `logout` call are not atomic, and `shutDown` runs on another thread, so a switch landing during `logout` can still NPE (inside `logout` line 214 itself, or at `clearUserInfo` right after). It also was not backported to lts_2026.

So on lts_2026 the error is easy to hit (the whole ~1 s+ window); on master it is rarer but still possible. In both cases the trigger is the same: Copilot hands the result to the agent while the core cleanup is still running.

## Ticket premise check
The premise holds. The ticket's proposal (return the result only after the test client has closed) is the right fix and it belongs to Copilot: the core job is correct on its own for an interactive user, who does not switch solutions within a second of the last result; the agent does, because Copilot tells it the run is over too early. A core hardening is reasonable as a follow-up, but it is not needed for the acceptance criteria and it would only help Servoy versions that get the change, while Copilot must work on all supported versions.

## Approaches considered
1. **Copilot: after the result is known, wait for the core job via its scheduling rule (recommended).** Both jobs of `RunClientTests` use `com.servoy.eclipse.model.util.SerialRule.INSTANCE`. In `runForTarget`, after `waitForSessionByLaunch` returns, schedule a no-op `Job` with rule `SerialRule.INSTANCE` and `join` it with a bounded timeout (or `Job.getJobManager().beginRule(SerialRule.INSTANCE, monitor)` + `endRule`). The job manager only runs it once "Running unit tests" (and its `finally` cleanup, which ends with `stopTesting()`) has finished.
   - Pros: Copilot-only; uses API that is identical on both supported versions (`SerialRule` is the same file in `git_2026.3` and `git_master` servoy-eclipse, `INSTANCE` is used by both jobs in both `RunClientTests`); `com.servoy.eclipse.model` is already in the bundle's `Require-Bundle` (`[2026.3.3,2027.6.0)`) and `org.eclipse.core.jobs` comes with `org.eclipse.core.runtime`. No core change, no new seam. Precise: waits exactly for the cleanup, not a guessed delay.
   - Cons: `SerialRule.INSTANCE` is a shared rule; any other job using it (only `RunClientTests` uses it today on both branches, checked with grep) would also be waited for. Needs a timeout so a hung cleanup cannot hang the tool call (then return the result with a note). The no-op job must not be scheduled from a thread that already holds a conflicting rule (the MCP request thread holds none).
2. **Copilot: find the job by name and join it** (`Job.getJobManager().find(null)`, filter `getName().equals("Running unit tests")`, `join`). Pros: Copilot-only, works on both versions. Cons: depends on a UI string, and `find(null)` races with the job not yet being found or already gone; weaker than the rule.
3. **Copilot: wait on the test client's testing flag** (`com.servoy.eclipse.jsunit.Activator.getDefault().getJSUnitClient()`, then `startTesting()` + `stopTesting()`; `startTesting` blocks until the core cleanup calls `stopTesting`). Pros: exact signal, same API on both versions. Cons: `startTesting` has no timeout (a hung cleanup hangs the MCP call forever); briefly takes the client's lock, which could make a concurrent user-started run wait; `getJSUnitClient()` may create a debug client. Not recommended.
4. **Fixed sleep after the result.** Rejected: guesswork (the cleanup has a hard 1 s sleep plus solution close and logout, duration varies), slows every run.
5. **Core only (servoy-eclipse / servoy-client), e.g. make `cleanUpAfterPrepare` robust against a concurrent `shutDown` (catch/skip when the client was shut down, or backport the master null guard to lts_2026).** Pros: fixes the race for interactive users too. Cons: would require switching to master plus backports; the master guard already exists and still leaves a check-then-act race; does not help older supported builds; Copilot would still report "done" before the client is closed.
6. **No code change.** Pros: none beyond zero effort. Cons: the acceptance criteria fail on lts_2026 (no guard at all) and are not guaranteed on master; agents switch back right after testing (per the ticket; the skills' wording was not checked), so users keep seeing the dialog.

## Recommendation
PROCEED with approach 1 in **Servoy-Copilot** (`bundles/com.servoy.eclipse.developer.mcp/.../services/JSUnitRunnerService.java`, `runForTarget`): after `waitForSessionByLaunch` returns (also on timeout, since the job keeps running then), wait for `SerialRule.INSTANCE` to be free with a bounded timeout, then return. This makes both acceptance criteria hold on lts_2026 and master: the result reaches the agent only after the core cleanup (including `stopTesting()`) has finished, so a solution switch can no longer hit a half-closed client, and the next run starts with a free client. No core API beyond what Copilot already depends on, no change in servoy-eclipse/servoy-client, no switch to master.

Keep it minimal per the user constraint: no new production seam just for tests. Testing: the wait itself needs the Eclipse job manager and the real `RunClientTests` job, so verify it in the existing `integrationpde` JSUnit runner test (run, then switch active solution immediately, assert no error job status / the next run passes) and manually with the ticket's example. A plain-JUnit test is only worth it if a small pure helper emerges (e.g. the timeout-note formatting); do not mock `SerialRule`/jobs in plain JUnit (runs without OSGi on Jenkins).

Alternatives: approach 2 if the rule wait turns out to wait on unrelated jobs; approach 5 as an **optional core follow-up** (separate Jira, servoy-eclipse master + lts_2026 backport): make `RunClientTests.cleanUpAfterPrepare` tolerate a concurrent shutdown (the master guard from SVY-21680 is check-then-act and not in lts_2026). That is good hygiene for interactive users but not needed for this ticket.

## Git history findings
- Copilot `JSUnitRunnerService`: completion detection evolved in SVY-21241 (dc25c930, d2084b1e: correlate session by launch, wait for children) and SVY-21414 (febafe85, 3a0b4580: `started >= total` instead of `COMPLETED`/launch termination); SVY-21659 (7378d35c) added the prompt suppressor around the launch. None of them waited for the core job's cleanup; the Javadoc of `isTerminalRun` even notes the launch is only terminated after the wait returns. This ticket is the missing last step of that design, not a revert of an intentional decision.
- servoy-eclipse master 82a3053115 (2026-10-28, SVY-21680) added the `getClientInfo() != null` guard in `RunClientTests.cleanUpAfterPrepare` (reason given: solution failed to load). Not present in lts_2026 (last change 2735576065, 2026-07-24). The cleanup's sleep/close/logout sequence dates from SVY-19610 (6dcd9c9915, 2024) and SVY-11725 (d67107c55e, 2024).
- `SerialRule` is unchanged and identical on both branches; `SerialRule.INSTANCE` is used only by `RunClientTests` on both.
