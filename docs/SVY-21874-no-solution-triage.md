# Triage Report — SVY-21874 (no-solution support)

**Subject:** Let Servoy AI run without an active Servoy solution, instead of showing the `opencode-no-solution` page.

**Verdict:** PROCEED (single plausible approach. The two open design questions have recommended defaults below, so there is no NEEDS_INPUT.)

## Reported problem

The original bug (loading page hangs after creating a solution) is closed as timing. It is covered by `docs/SVY-21874-triage.md`.

The new request is a feature. With no active solution, `OpenCodeView` shows `opencode-no-solution.html`, and the user cannot chat at all. The user wants Servoy AI to work in that state.

Examples of what a user might do without a solution: ask general Servoy questions, or ask the AI to create a solution through the MCP tools.

## Root-cause assessment

"No solution means no chat" is not one bug. It is the same null check repeated at four layers, and each layer has to change.

| Layer | Location (verified by reading the code) | Current behaviour |
|---|---|---|
| Path resolution | `OpenCodeUtil.getActiveProjectPath()` (l.46-67) | Returns `null` when the model, the active project, the Eclipse project or its location URI is missing. Otherwise it returns the git root or the project dir. |
| View state machine | `OpenCodeView.initUrl()` State 4 (l.171-177) | `projectPath == null` shows the no-solution page and calls `registerActiveProjectListener()`. State 5 (l.179-199) calls `OpencodeIndexIgnorer.apply(...)`, `ensureServerStarting()`, and the url-switcher thread. |
| Server launch | `RunOpencodeCommand.run()` l.137, `chooseWorkingDirectory` l.268, `buildServerEnvironment` l.276 | Already null-safe. With a null path the cwd falls back to `opencodeDir` (the npm install folder) and `PWD` is not set. The server starts, but its cwd is not meaningful. |
| Setup job | `OpencodeFolderCreatorJob` l.245-255 (AGENTS.MD) and l.285-288 (index ignorer) | Both are null-guarded and are skipped (logged "no active project, AGENTS.MD skipped"). The skills zip is extracted to the config dir regardless, and the MCP and provider config are merged regardless. |
| BFF servlet | `OpencodeChatServlet` l.836-842 (proxy) and l.662-675 (`/file`) | `projectPathSupplier.get()` is null or empty. The proxy answers 409 `{"error":"no active solution"}` and `/file` answers 409 `no_active_solution`. The directory is injected per request from the supplier, not fixed at server start. `ServicesProvider` l.53 wires `OpenCodeUtil::getActiveProjectPath`. |

Two points decide the design:

1. The server process is not the blocker. `RunOpencodeCommand` and `OpencodeFolderCreatorJob` already tolerate a null project path. The gates are the view (State 4) and the servlet's 409 guard, which both depend on `getActiveProjectPath()` returning null.
2. The directory is resolved per request in the BFF and is not tied to the server's cwd. opencode takes the directory from the request, which is what the BFF overwrites. Switching directories later therefore needs no server restart. A chat UI reload is enough, because sessions are scoped by directory.

The simplest design keeps `getActiveProjectPath()` as the "active solution" accessor. A new `resolveWorkingDirectory()` returns the active path, or else the fallback. `OpenCodeView`, `ServicesProvider` and `RunOpencodeCommand` use the new method. `OpencodeFolderCreatorJob` stays solution-only for the AGENTS.MD update. The skilltest bundle's `WorkspaceInputs` (l.118) also calls `getActiveProjectPath()`. It should stay on the solution-only accessor, and that should be confirmed in the spec.

## Ticket premise check

- The user's wish is valid and technically feasible. The code already half-supports it, because the launch path is null-safe.
- Things that assume a solution (verified):
  - `SkillsZipExtractor.writeOrUpdateAgentsMd` writes `AGENTS.MD` into the project root, with Servoy version, Postgres version and DB names. This is already skipped when there is no project. It does not use the solution name.
  - `OpenCodeUtil.getActiveSolutionName()` is used only by `ServicesProvider` (l.54), for the status/UI. It is already null-tolerant by design. The spec should check that the status panel and the UI handle a null solution name.
  - `OpencodeIndexIgnorer.apply(gitRoot)` writes `.gitignore` in the git root and adds an Eclipse resource filter if a workspace project contains `.opencode/index`. For the fallback it is unnecessary if the directory is not a git repo or a project, and harmless if it is skipped.
- opencode does not require a git repo. `findGitRoot` already falls back to the project dir when no `.git` exists. I did not run opencode without a git repo. This is untested and should be a manual check in the spec.
- MCP tooling (`developer.mcp`):
  - Some tools explicitly return "No active solution. Open a Servoy solution first." (`CodeAnalysisService` l.96, 182, 252). Others return "Error: No active solution found" (`ServoyDevServer` l.2648, 2688).
  - `ServoyDevServer` has deliberate no-active-solution handling. `createSolution` activates the new solution when none is active (l.288-291, 890-914), and its descriptions say so.
  - So the MCP server runs without a solution. Solution-scoped tools return messages, and solution creation works. The main use case, "create a solution from chat", already works through MCP.
  - The MCP endpoint does not depend on opencode's cwd. I did not run every MCP tool without a solution.
- A hidden security constraint (verified in `WorkspaceFileReader`):
  - The `/file` reader denies `~/.servoy` (`servoyConfigDir`, l.145-157), and it is also contained to the git root of the active project.
  - If the fallback dir lived under `~/.servoy` (for example `~/.servoy/opencode` or `~/.servoy/opencode/no-solution`), every `/file` read would be denied, so file links in the chat would not open.
  - The reader's containment root must follow the working directory (the same supplier), and the denylist rule must not be loosened.
- I could not find `OpencodeChatServletGuardTest` at the path I guessed (`tests/.../tomcat/`). The test is mentioned in `AGENTS.md`. I did not locate it or confirm which assertions it makes. Whoever writes the spec must find it and update its null-supplier expectations. It likely asserts the 409 for a null supplier.
- The webui (`webui/src`) has no special handling for the "no active solution" 409. A grep found only generic 409/503 handling for forms and for session errors. After the change, the 409 is reachable only if even the fallback is unresolvable.

## Approaches considered

### A. No code change needed
Keep the no-solution page. This does not meet the user's request. It is valid only if the request is dropped.

### B. Fallback working directory, resolved per request (recommended)
Add `OpenCodeUtil.resolveWorkingDirectory()`, which returns the active project path or else the fallback dir.

- `OpenCodeView` State 4 is removed. The `initUrl` flow always goes to State 5.
- `ServicesProvider` passes the new supplier. The servlet's 409 guard stays as a last-resort guard.
- `RunOpencodeCommand` uses the new supplier for cwd and `PWD`.
- `OpencodeIndexIgnorer` and AGENTS.MD stay solution-only.
- Small change, and it matches the existing per-request directory design.

### C. Run a separate opencode instance or server for no-solution mode
This costs a second process and port. It is unnecessary because directory is per request. Rejected.

### D. Keep a dedicated "no solution" page but add a "Chat anyway" button
This lets the user decide, but still blocks the default flow. It adds UI for little value. Rejected as an alternative unless the user wants an explicit opt-in.

## Recommendation

PROCEED with approach B.

### (a) Fallback directory
Recommended default: the Eclipse workspace root (`ResourcesPlugin.getWorkspace().getRoot().getLocation()`).

Reasons:
- It is the natural "home" of a Servoy Developer session. All of the user's solutions live there, so the AI can browse and create them.
- It passes the `/file` reader denylist, since it is not under `~/.servoy`.
- It is not a git repo. `findGitRoot` returns null, so the fallback has to be returned as is and must not walk up to a parent `.git`. The implementation must not call `findGitRoot` on the workspace root. A workspace inside a repo would otherwise resolve to an unrelated parent.
- It needs no new folder.

Rejected candidates:
- `~/.servoy/opencode` is the global config dir. opencode would treat it as a project, and its `opencode.json` and skills would become project-level config instead of global. The file reader would also deny it.
- `~/.servoy/opencode/no-solution` is cleaner for opencode, but the file reader denies it as well. It is a viable fallback only if the reader gets a narrow allow-exception, which loosens a security boundary. The workspace root avoids that.

Caveats for the spec: the workspace root may hold many projects plus `.metadata`. The codebase-index plugin may crawl it and write `.opencode/index` there. This should be checked manually. If it is too heavy, switch to a dedicated folder outside `~/.servoy`, such as `<workspace>/.servoy-ai-noproject/`, or add that as a configurable property. Writing `AGENTS.MD` into the workspace root is not recommended, because it would pollute the workspace.

### (b) When a solution becomes active
Recommended default: switch automatically, with no server restart.

- The BFF resolves the directory on every request, so after the solution changes, new requests already use the new directory. Only the UI needs to reload, because it shows the old directory's session list.
- Keep an `IActiveProjectListener` registered for the view's lifetime. Today the listener is registered only in State 4 and is removed after the first activation, so it would not fire again. Register it in `createPartControl` and remove it in `dispose`.
- On a change, reload the chat UI (re-enter `initUrl`, or reload the browser URL). Also run `OpencodeIndexIgnorer.apply(...)` and the AGENTS.MD update for the new solution. The AGENTS.MD update currently runs only in the setup job at start-up. This is a gap: a solution activated later never gets AGENTS.MD, in the current code as well. The spec should decide whether to move it into the listener.
- Switching on deactivation (solution to null) should also fall back to the workspace root.
- Risk: reloading the UI mid-response interrupts the user's view of a running prompt, although the opencode session continues. Mitigation, a spec decision: reload only when no session is busy, or accept the reload since a solution switch is a rare, user-initiated event. I recommend accepting the reload.

### Suggested scope for the spec
- `OpenCodeUtil.resolveWorkingDirectory()` plus a seam so it is unit-testable.
- `OpenCodeView` State 4 removal, a persistent listener, and a UI reload.
- `ServicesProvider` supplier change, and the `/file` reader root following the supplier.
- `RunOpencodeCommand` cwd.
- Updates to the existing guard tests, plus a manual test: no solution, chat, create a solution via MCP, the UI switches.
- Webui: no change expected. Check how the status panel shows a null solution name.
- Delete or repurpose `opencode-no-solution.html` and its `AGENTS.md` mention.

## Git history findings

`git log` on `OpenCodeUtil.java` and `OpenCodeView.java` shows recent changes with no design intent against this change:
- `dfb00398` SVY-21461 replaced the opencode web view with the custom Angular chat UI.
- `cea24b04` SVY-21507 added the index-folder exclusion (the reason for `OpencodeIndexIgnorer` in State 5).
- `ec54ab9b` SVY-21691, `c1175b66` SVY-21750, `dfcb48cf` SVY-21852 and `90c8491c` SVY-21845 are unrelated: skills cleanup, secure-storage key, status panel and dark theme.

I did not run `git blame` on individual lines. Nothing in the log suggests that the no-solution page was a deliberate safety measure. It looks like a consequence of the server being solution-scoped from the start.

## Questions for the reporter

None required. The two design questions (fallback dir, switch behaviour) have recommended defaults above. If the user disagrees with using the workspace root, the dedicated-folder alternative should be chosen before the spec is written.
