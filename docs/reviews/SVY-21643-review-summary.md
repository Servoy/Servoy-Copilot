# Review Summary — SVY-21643: graceful opencode shutdown (Windows `serve --stdio`, POSIX SIGTERM)

**Risk: LOW.** No finding has runtime evidence of a breakage.

**Follow-up commit `f427dbf6` (emera, 2026-12-17)** addresses the review:
- `stopServer` records opencode and its children before signalling and force-kills survivors after the grace window (`RunExecutableCommand.snapshotProcessTree` / `reapSurvivors`).
- The debug log writes only the executable name.
- opencode is launched directly, without `setsid`; the group-leader code and its test are removed.

Checked locally: 0 compile errors, `RunExecutableCommandTest` 23/23 and `ShutdownDiagnosticsTest` 20/20 pass. The reaper was not run against a real opencode with MCP servers. The commit message's reason for dropping `setsid` (that it forks when the JVM leads its group) is the claim disproved below; removing it is still fine. The spec's new revision note repeats that wrong reason. Full unit-test project: 941/941 pass. `reapSurvivors` stays inside the grace window, and `ProcessHandle.destroyForcibly()` checks the process start time first (JDK `ProcessHandleImpl_unix.c`), so a reused pid is not killed.

**Dropped 2026-12-17: the `setsid` fork finding was wrong.** util-linux `setsid` forks only when `getpgrp() == getpid()` of the `setsid` process itself, not of its parent. A child started by `ProcessBuilder` inherits the JVM's group, so it is never a leader and `setsid` always exec()s in place, keeping the tracked pid. Tested in WSL Ubuntu (util-linux 2.31.1): with a group-leader launcher and with a non-leader launcher, the tracked pid was in both cases the real process, now its own session and group leader. Limit: the launcher was a shell, not a JVM, because WSL has no Java; the JDK child-process source shows the same fork+exec with no new group.

**Re-verified 2026-12-17 (Windows, opencode 2.5.1):** `opencode serve --stdio --port 4196 --hostname 127.0.0.1` answered HTTP 200 at once, stayed alive while stdin was open, and exited with code 0 52 ms after stdin EOF, releasing the port. Its stdout is `{"url":"http://127.0.0.1:4196"}`. That run had no MCP servers configured, so child cleanup was not exercised.

**Scope:** Servoy-Copilot, `master`: `66d95d12`, `df4c7594`, `c2e61f5e`, `9f0d218a`, `525b209a`, plus follow-up `f427dbf6`.

**Release target:** `INDETERMINATE`. Fix Version 2026.12 (unreleased). The bundle is on the extension numbering scheme (`Bundle-Version 2026.3.2.qualifier`), and no live branch of this repo maps to 2026.12. Confirm that `master` ships in 2026.12.

## Manual test plan

**Verifying the fix**
1. Windows: start Developer, open Servoy AI, start a long-running turn, quit Developer. Confirm `opencode.exe`/`bun.exe` are gone, the port is free, and the log shows "stdin lease closed" then "exited gracefully".
2. Windows: restart Developer. The interrupted chat must show as cancelled, not "still working".
3. Linux/macOS: repeat 1 and 2. The log should show "sent SIGTERM to opencode pid" and "exited gracefully". No opencode/bun/MCP process may remain (`ps`).
4. Done 2026-12-17 (see "Re-verified" above): run `opencode.exe serve --stdio --port 4096 --hostname 127.0.0.1` by hand from `node_modules/@opencode/cli/bin`. HTTP must answer, and closing stdin must make it exit.

**Regression checks**
1. (Withdrawn: the group-leader `setsid` check, see the dropped finding above.)
2. Local MCP server that ignores SIGTERM and does not reference the install dir: quit Developer, check whether it survives.
3. Make opencode ignore the signal (e.g. suspend it) and time the Developer exit.
4. The npm-exec fallback launch still shuts down via the brute-force path.
5. Run `Jenkinsfile.skilltest` with the debug flag, read the `[opencode-shutdown-diag]` lines, and confirm the Jenkins controller is no longer killed.

The manual test plan was also posted to the Jira case (comment 235891). Comment 235933 withdraws its regression check 1.

## Possible improvements / follow-ups
- **`--stdio` (Low, was Medium):** works with 2.5.1 (see above). Still add a `serve --help` flag check to the `update-opencode` skill, since it diffs the HTTP API but not the CLI flags, and a later pin bump could drop the flag.
- **Exit latency (Low):** an unresponsive opencode costs the full grace (5 s on Windows, 2.5 s on POSIX) before the old kill path, and the sweep runs twice on the fallback path.
- **Test gap:** nothing covers `terminateGracefully`, the bounded wait, `forceKillTree`, `stopServer` ordering or the POSIX sweep.
- **Documentation drift:** `docs/SVY-21643-triage.md:185` and the spec (`:84`) say pin 2.1.1 (it is 2.5.1). `ShutdownDiagnostics.java:112` still calls a group kill "safe". AGENTS.md does not mention `--stdio`, the grace windows or the diagnostics flag.
- Resolved by `f427dbf6`: tree kill skipped after a graceful root exit, command lines in the diagnostics log, leftover group-leader code.

## Author questions (posted to Jira as comment 235934; review of `f427dbf6` in comment 235936)
1. Open: has the `--stdio` teardown been checked with MCP servers configured? Do they stop when stdin closes? (Survivors are now force-killed after the grace window either way.)
2. Answered by `f427dbf6`: should the tree kill still run when opencode exits inside the grace window, so child processes outside the install directory are stopped too?
3. Answered by `f427dbf6` (removed): should `verifyIsGroupLeader`, `isSafeOwnGroupLeader` and `RunExecutableCommandPgidTest` stay, now that no group signal is sent?
4. Answered by `f427dbf6`: should the shutdown debug log leave out the command-line arguments of child processes?

Security: low relevance. The external `kill`/`pkill` calls (where `-<pgid>` became `kill(-1)`) are removed. Spotbugs was not run.

No proof tests were run.
