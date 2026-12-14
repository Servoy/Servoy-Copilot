# Triage Report — SVY-21874

**Subject:** Servoy AI doesn't start on a clean workspace

**Verdict:** NEEDS_INPUT

## Reported problem
Servoy 2026.12, new install and new workspace, no active solution. Opening the Servoy AI perspective shows the expected "no active solution" page. After a solution is created, opening the perspective again shows the loading page forever. The ticket has no logs, attachments or comments.

## Root-cause assessment
I could not pin down one root cause from the code and the ticket. I did not reproduce it. This is what the code does on that path.

`OpenCodeView.initUrl()` (the state machine):
- With no active project, it shows `opencode-no-solution.html` and registers an `IActiveProjectListener` through reflection. This matches the first half of the report.
- With an active project (state 5), it calls `Activator.ensureServerStarting()`. That schedules `OpencodeFolderCreatorJob` once per session, guarded by the `setupStarted` flag. It then shows `opencode-loading.html` and starts the `opencode-url-switcher` thread.
- The switcher thread calls `waitForServer(120_000)` and ignores the boolean result. It only navigates to the chat UI after that wait returns. So the loading page stays up until the server is ready or the 120 s timeout expires.

On a brand-new install, the setup job has to do several things before the server can start:
1. Wait for the Node.js extraction (`createNPMCommand` waits internally).
2. Run a full `npm install` of `@opencode/cli`. The marker file and sentinel are absent on a clean workspace, so this is the first install.
3. Write the config.
4. Launch `RunOpencodeCommand`, which has its own watchdog and at most `MAX_RETRIES` retries.

Several silent failure paths in this flow end in an endless loading page. None of them is shown to the user:
- `OpencodeFolderCreatorJob.run` returns early with a WARNING or ERROR on any of these:
  - the ngclient.ui activator is missing
  - `npm install` fails or exits non-zero
  - the native binary is a placeholder (the SVY-21679 case)
  
  In each case `RunOpencodeCommand` is never scheduled, `serverState` is never signalled, and `setupStarted` stays `true`. The job is never rescheduled in this session. The page then stays on loading for 120 s. After that the switcher navigates to the chat UI anyway, and the BFF answers `{"restarting":true}` (503) on every API call. To the user this looks like "keeps loading".
- A slow first install, such as Node extraction plus `npm install` on a fresh machine, can exceed the 120 s wait. The same endless "restarting" state follows until the server comes up.
- `RunOpencodeCommand` can exhaust its retries. It only writes to the AI console and gives no UI feedback.

Candidate causes that are not ruled out:
- (a) The first setup is failing or slow on a clean install. This is independent of the "no solution first" ordering and would reproduce with a solution that was active from the start.
- (b) Something specific to a newly created solution. For example, `getActiveProjectPath()` resolves the project location and walks up to the git root. A newly created solution in a fresh workspace may have no `.git`, and the path then falls back to the project dir. I saw no failure there.
- (c) View lifecycle or visibility. If the listener fires while the view is hidden, or the reopened view hits `pendingUrl` / `registerPartVisibleListener`, the navigation could be skipped. The visible-check path looks correct on reading, but it is unverified.

(a) and (b)/(c) lead to materially different fixes, and the ticket does not tell them apart.

## Ticket premise check
The ticket proposes no solution, only symptoms. The first half ("expected message") works as designed. The problem is limited to the transition to the running state. The cause could be this project's code, or it could be environmental: Node/npm unavailable, offline or proxy, slow first install. It is not clearly a regression. The view/Activator logic was last touched by SVY-21845, SVY-21643 and SVY-21507, none of which relate to it.

## Approaches considered
1. Harden the start-up flow:
   - Surface setup-job and server-start failures in the view with an error page.
   - Allow a retry (reset `setupStarted` on failure).
   - Do not navigate on a `waitForServer` timeout.
   - Pros: fixes the whole class of "loads forever" symptoms and makes failures diagnosable.
   - Cons: it is a guess until the real cause is known, and it is a larger change.
2. Fix a specific bug once logs identify it (for example the Node extraction wait, the npm install, or a view-state race).
   - Pros: targeted.
   - Cons: blocked until diagnostics are available.
3. No code change:
   - Pros: if the cause is a slow first install or a missing network, no change is needed.
   - Cons: the user-visible symptom, an infinite loading page with no error, is still poor UX.

## Recommendation
Ask the reporter for diagnostics first (below). Do not implement speculative fixes. If the logs show the setup job returning early or failing, approach 1 (at minimum the retry and error surfacing) is justified. If the logs show it was only a slow install, no change or a small UX improvement is enough.

## Git history findings
- Recent commits touching `OpenCodeView` and `Activator`: SVY-21845 (theme), SVY-21643 (shutdown), SVY-21691, SVY-21750, SVY-21507, and the V2 upgrade `fa23b90a`. None relates to start-up gating.
- The comment in `Activator.start` says setup is deferred until login and an active solution, and `ensureServerStarting` is idempotent. That is a deliberate design from the custom chat UI rewrite (`dfb00398`).
- `OpencodeFolderCreatorJob` has no retry or failure signalling by design. `RunOpencodeCommand` has retries only after the process has launched.
- No earlier spec in docs/ covers this case.

## Questions for the reporter
1. Please attach the Eclipse `.log` and the "Servoy AI" console output from the failing run. In particular, look for "Servoy AI setup:", "npm install failed", "npm install for opencode exited", "did not produce a real native binary", "Launching server on port", and "OpenCode server ready".
2. How long did you wait? Was it more than 2 minutes, and did the view ever change from the loading page to the chat UI or to a blank page?
3. Does it reproduce when the solution is active before the Servoy AI view is opened for the first time, in a fresh workspace?
4. Does it work after restarting Servoy Developer on the same workspace?
5. Was the machine online, and was a proxy involved? The first start needs `npm install` of `@opencode/cli`.
6. Is the Servoy AI view opened as a perspective switch, or was it already open (possibly hidden) when the solution was created?
