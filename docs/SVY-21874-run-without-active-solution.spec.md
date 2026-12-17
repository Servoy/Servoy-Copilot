# Spec: SVY-21874 — Servoy AI runs without an active Servoy solution

## 1. Goal

Servoy AI must be usable when no Servoy solution is active. Today `OpenCodeView` shows `opencode-no-solution.html` and the BFF answers 409. After this change the chat UI opens against a fallback working directory (the Eclipse workspace root). When a solution is activated or deactivated, the UI switches directory automatically, without restarting the opencode server.

## 2. Background

The original bug (loading page hangs after creating a solution) is closed as a timing issue (`docs/SVY-21874-triage.md`). This spec covers the feature from `docs/SVY-21874-no-solution-triage.md` (approach B, approved).

"No solution means no chat" is one null check repeated in four layers (verified by reading the code):

| Layer | Location | Current behaviour |
|---|---|---|
| Path resolution | `OpenCodeUtil.getActiveProjectPath()` | `null` when there is no model, active project, Eclipse project or location URI. Otherwise the git root of the project dir, else the project dir. |
| View | `OpenCodeView.initUrl()` State 4 (l.171-177) | `null` path shows `opencode-no-solution.html` and calls `registerActiveProjectListener()`. The listener removes itself on the first non-null activation (l.213-218) and is never registered again. |
| Server launch | `RunOpencodeCommand.run()` l.137, `chooseWorkingDirectory` l.268, `buildServerEnvironment` l.276 | Null-safe: cwd falls back to the npm install dir, `PWD` is not set. Seam `getActiveProjectPath()` (l.235) is overridden by `RunOpencodeCommandRunTest` (l.179). |
| BFF | `OpencodeChatServlet` proxy l.836-842 and `/file` l.662-675 | A null/empty/throwing `projectPathSupplier` gives 409 `{"error":"no active solution"}` (proxy) or 409 `{"error":"no_active_solution"}` (`/file`). The directory is injected per request. `ServicesProvider` l.53 wires `OpenCodeUtil::getActiveProjectPath`. |

Other facts that shape the design:

- `OpencodeChatServlet.handleFile` passes the supplier's value as the `root` argument of `fileReader.read(root, path)`. The `WorkspaceFileReader` already takes the root per call, so it follows whatever supplier is wired. Its `.git` and `~/.servoy` denylists live inside the reader and stay untouched. The fallback must not be under `~/.servoy`.
- `OpencodeFolderCreatorJob` (l.245-255) writes `AGENTS.MD` into the project root and (l.285-288) runs `OpencodeIndexIgnorer.apply`. Both only at start-up. A solution activated later gets neither in the current code, except that the view runs the ignorer in State 5.
- Callers of `getActiveProjectPath()`: `OpenCodeView`, `RunOpencodeCommand`, `OpencodeFolderCreatorJob` (two places), `ServicesProvider`, and the skilltest bundle's `WorkspaceInputs` (l.118, a solution-only consumer: it reads solution inputs).
- `OpenCodeUtil.getActiveSolutionName()` is already null-safe. The webui handles a null name: `StatusService.solution()` maps null, a missing name and HTTP errors to `null`, and `status-panel.component.ts` stores `string | null` (specs cover the null case). No webui change is needed. One cosmetic point: `app.component.spec.ts` l.702-704 uses the banner text "Servoy AI is starting or no solution is active. Please wait." The text comes from the BFF/UI error handling. After this change a 409 for "no solution" is practically unreachable. Leave the text, and do not change the webui.
- MCP tools already work without a solution: solution-scoped tools return messages, and `createSolution` activates a new solution when none is active (`ServoyDevServer`). So "create a solution from chat" works once the chat opens.
- Existing servlet tests (`OpencodeChatServletGuardTest.NoActiveSolution`, `OpencodeChatServletFileGuardTest` l.130) inject the supplier directly with `() -> null`, `() -> ""` or a throwing lambda. They test the servlet guard, which stays. So their expectations do NOT change. Only the wiring in `ServicesProvider` changes, and there is no existing test of the wiring beyond `ServicesProviderTest`.
- Existing test `OpenCodeViewTest` explicitly excludes `initUrl` and the listeners as untestable. This spec adds a small seam class so the switching logic is testable (3.5).

### Git history

`git log` on `OpenCodeUtil.java` and `OpenCodeView.java` (from triage):

- `dfb00398` SVY-21461 replaced the opencode web view with the custom Angular chat UI.
- `cea24b04` SVY-21507 added the index-folder exclusion (why `OpencodeIndexIgnorer` runs in State 5).
- `ec54ab9b` SVY-21691, `c1175b66` SVY-21750, `dfcb48cf` SVY-21852 (added `getActiveSolutionName`) and `90c8491c` SVY-21845 are unrelated.

Nothing indicates the no-solution page was a deliberate safety measure. It follows from the server being solution-scoped from the start. `git blame` was not run on single lines. The implementer must run it on `OpenCodeView.initUrl` State 4 and `OpenCodeUtil.getActiveProjectPath` before editing.

## 3. Design

### 3.1 `OpenCodeUtil.resolveWorkingDirectory()`

```java
public static String resolveWorkingDirectory()
```

- Returns `getActiveProjectPath()` when non-null (unchanged behaviour: git root, else project dir).
- Otherwise returns `fallbackWorkingDirectory()`: the workspace root path, returned as is. No `findGitRoot` is applied to it, so a workspace that sits inside a git repo does not resolve to an unrelated parent.
- Returns `null` only if even the fallback cannot be resolved (workspace not available).

Testability: a package-private overload with injected collaborators, the same-package seam approach from AGENTS.md:

```java
static String resolveWorkingDirectory(Supplier<String> activeProjectPath, Supplier<String> fallback)
static String workspaceRootPath(IWorkspaceRoot root)   // null-safe: root/location null -> null
```

`resolveWorkingDirectory()` calls the overload with `OpenCodeUtil::getActiveProjectPath` and `() -> workspaceRootPath(ResourcesPlugin.getWorkspace().getRoot())`. The workspace lookup is wrapped in a `try/catch (IllegalStateException)` (workspace closed) that logs and returns `null`. Blank results count as absent (`null`).

Keeping the fallback easy to change later: all fallback logic is in the single `fallbackWorkingDirectory()` method. A later switch to a dedicated folder outside `~/.servoy` is a one-method change.

`getActiveProjectPath()` stays as the solution-only accessor, unchanged. It is still used by the AGENTS.MD update, `OpencodeIndexIgnorer` and the skilltest `WorkspaceInputs` (confirmed: it needs the solution; no change).

Caveats (documented in the Javadoc and AGENTS.md):
- The codebase-index plugin may crawl the workspace root and write `.opencode/index` there. This is checked in the manual test plan. If it is too heavy, switch the fallback to a dedicated folder outside `~/.servoy`, for example `<workspace>/.servoy-ai-noproject/`.
- No `AGENTS.MD` is written into the workspace root, and `OpencodeIndexIgnorer` is not run for it.

### 3.2 View: remove State 4

`OpenCodeView.initUrl()`:

- Remove State 4. After State 3, go to State 5 always.
- State 5 uses `OpenCodeUtil.getActiveProjectPath()` only to run `OpencodeIndexIgnorer.apply(...)` when non-null (solution-only, as today). It no longer returns early when null.
- Update the class Javadoc and the `initUrl` Javadoc state lists (remove the "No active solution" state, renumber).
- Remove the private `getActiveProjectPath()` wrapper of the view if it becomes unused.

### 3.3 Server launch and BFF wiring

- `RunOpencodeCommand`: the seam `getActiveProjectPath()` (l.235) becomes `getWorkingDirectory()` and returns `OpenCodeUtil.resolveWorkingDirectory()`. `run()` uses it for `chooseWorkingDirectory` and `PWD`. The server cwd is only the initial cwd. The BFF overrides the directory per request, so a later solution switch needs no restart. Update the Javadoc of `chooseWorkingDirectory` ("project root or fallback working directory, otherwise the install directory") and `buildServerEnvironment` ("when a working directory is known"). Their logic is unchanged.
- `ServicesProvider` l.53: `OpenCodeUtil::getActiveProjectPath` becomes `OpenCodeUtil::resolveWorkingDirectory`. `getActiveSolutionName` stays.
- `OpencodeChatServlet`: no logic change. Rename the field/parameter `projectPathSupplier` to `workingDirectorySupplier` only if the rename stays small. Otherwise keep the name and fix the Javadoc (l.207: "resolves the working directory: the active solution's directory, else the fallback"). The 409 guards stay as the last-resort guard (even the fallback is unresolvable). Update the guard Javadoc and comments.
- `WorkspaceFileReader`: no change. The containment root is the supplier value, so it follows the working directory. `.git` and `~/.servoy` denylists are untouched. The workspace root is not under `~/.servoy`.

### 3.4 Automatic switching on solution (de)activation

`OpenCodeView`:

- Register an `IActiveProjectListener` once in `createPartControl` (after `initUrl()`), and remove it in `dispose()` (already calls `unregisterActiveProjectListener()`). The registration keeps the existing reflection approach (`addActiveProjectListener` on the concrete model), because the method is not on `IServoyModel`. Do not unregister after the first event. Rename the section comment from "(no-solution path)" to "(solution switching)".
- `activeProjectChanged(ServoyProject activeProject)` fires for activation and deactivation (`null`). Remove the `if (activeProject == null) return;` check and the self-unregister. The callback may run on a non-UI thread, so it only schedules work: `PlatformUI.getWorkbench().getDisplay().asyncExec(...)` guarded by a `browser`/disposed check.
- On change:
  1. Re-enter `initUrl()`. It goes through State 5, applies the ignorer (if a solution is active), shows the loading page and navigates to the chat UI again. This is the UI reload. A running prompt's view is interrupted, but the opencode session continues. Accepted (solution switches are rare and user-initiated).
  2. In a background `Job` (not the UI thread), run the per-solution setup for the new solution when one is active: AGENTS.MD update and `OpencodeIndexIgnorer.apply` (3.6). Skip when the new active path is null.
- When the same path is reported twice (for example a re-activation of the same solution), skip the reload. Keep the last applied working directory in a field and compare it with `OpenCodeUtil.resolveWorkingDirectory()`. This also avoids a pointless reload when the chat UI is already on that directory.
- `State 1` (login) and `State 2` (not configured) are unaffected. If the listener fires while the view is in State 1/2, `initUrl()` re-evaluates and stays in that state.

### 3.5 Testable switching seam

Create a small package-private class `ActiveSolutionSwitcher` in `com.servoy.eclipse.opencode` that holds the decision logic and has no SWT or model dependency:

```java
final class ActiveSolutionSwitcher {
    ActiveSolutionSwitcher(Supplier<String> workingDirectory, Consumer<String> reload, Consumer<String> setupForSolution, Supplier<String> activeProjectPath)
    void activeProjectChanged()   // resolves dir; if equal to last, no-op; else reload + (setupForSolution if activeProjectPath != null)
}
```

`OpenCodeView` creates it with the real suppliers (`OpenCodeUtil::resolveWorkingDirectory`, a lambda doing `asyncExec(this::initUrl)`, the setup Job scheduler, `OpenCodeUtil::getActiveProjectPath`). The listener calls `switcher.activeProjectChanged()`. The initial directory is recorded when `initUrl()` enters State 5 (`switcher.markApplied(dir)`), so the first event after open is compared correctly.

### 3.6 Reusing the AGENTS.MD logic without re-running the setup job

- Extract the AGENTS.MD block of `OpencodeFolderCreatorJob` (l.225-256: open the skills zip stream, read bytes, `writeOrUpdateAgentsMd`) into a package-private static method, for example `SkillsZipExtractor.updateAgentsMdForProject(Path projectRoot)`. It returns quietly (logs info) when the zip source is missing or `shouldSkipExtraction()` is true (matching the job's `SERVOY_SKILL_OVERWRITE=false` semantics for AGENTS.MD: confirm in the code and keep the same condition). The job's call site is changed to use it for the AGENTS.MD part, and keeps its own zip extraction to the config dir.
- Add a package-private `OpenCodeUtil.applyPerSolutionSetup(String activePath)` (or a small `ActiveSolutionSetup` class) that calls `updateAgentsMdForProject` and `OpencodeIndexIgnorer.apply`. Both the listener Job and the setup job's existing code use it where it fits. The setup job keeps its current behaviour for a null path (skipped, logged).
- The workspace-root fallback never goes through this path: `applyPerSolutionSetup` is called only with the solution-only path.

### 3.7 `opencode-no-solution.html`

Delete `bundles/com.servoy.eclipse.opencode/resources/opencode-no-solution.html` after grepping for references: `OpenCodeView` (removed by 3.2), `build.properties` (bin.includes is a folder or a list entry: check), `SVY-21116` spec (historical, leave). Update `AGENTS.md`:

- Key classes table, `OpencodeChatServlet` row: the 409 guard is a last-resort guard when even the fallback working directory cannot be resolved, and `/file` follows the working directory supplier.
- `OpenCodeView`/state description: no State 4, persistent listener, automatic switching.
- Add `resolveWorkingDirectory` and the caveats (workspace-root fallback, index crawl, no AGENTS.MD in the workspace root) to the `OpenCodeUtil` row, and mention the new `ActiveSolutionSwitcher`.

### 3.8 Risks and mitigations

- opencode without a git repo: untested. Covered by the manual test plan (the workspace root is not a repo).
- The workspace root contains `.metadata` and all projects: the AI can read all solutions and write into the workspace root. This matches the intent (create solutions from chat). The `/file` denylists still apply.
- Sessions are scoped by directory, so after a switch the session list shows the new directory's sessions. This is expected.
- The listener fires during startup activation while the view is still in State 1: handled by the guarded re-entry in `initUrl()`.

## 4. Implementation plan

1. Run `git blame` on `OpenCodeView.initUrl` State 4 and `OpenCodeUtil.getActiveProjectPath`.
2. `OpenCodeUtil.java`: add `resolveWorkingDirectory()`, the package-private overload, `workspaceRootPath(IWorkspaceRoot)`, `fallbackWorkingDirectory()`. Add `org.eclipse.core.resources` imports (already imported for `IProject`; check `ResourcesPlugin`). Do not call `findGitRoot` for the fallback.
3. `SkillsZipExtractor.java` + `OpencodeFolderCreatorJob.java`: extract `updateAgentsMdForProject(Path)` and use it from the job (3.6). Keep job behaviour identical for the other steps.
4. New `ActiveSolutionSwitcher.java` (3.5) and a helper to run the per-solution setup in a background `Job` from the view.
5. `OpenCodeView.java`: remove State 4, update Javadocs, register the persistent listener in `createPartControl`, remove the self-unregister, route events through `ActiveSolutionSwitcher`, remove the unused `getActiveProjectPath()` wrapper.
6. `RunOpencodeCommand.java`: rename the seam to `getWorkingDirectory()` using `resolveWorkingDirectory()`. Update the Javadocs.
7. `tomcat/ServicesProvider.java`: wire `OpenCodeUtil::resolveWorkingDirectory`. Update the class Javadoc. `OpencodeChatServlet.java`: update the Javadocs/comments only (and the supplier name if cheap).
8. Delete `resources/opencode-no-solution.html`. Check `build.properties`. Update `AGENTS.md` (3.7).
9. Tests (section 5 checklist; all in the production package unless an existing test lives elsewhere):
   - `OpenCodeUtilTest` (existing location, or a new same-package test): `resolveWorkingDirectory` overload: active path wins; null active returns the fallback as is; fallback not git-walked (a temp dir inside a temp `.git` repo returns itself); both null returns null; blank is treated as absent. `workspaceRootPath` null-safe cases with a Mockito `IWorkspaceRoot`.
   - `ActiveSolutionSwitcherTest`: activation reloads and runs setup; deactivation reloads without setup; same directory twice reloads once; `markApplied` baseline is respected.
   - `RunOpencodeCommandRunTest`: rename the overridden seam (l.179) to `getWorkingDirectory()`. Add a case where the seam returns the fallback path and the cwd and `PWD` follow it.
   - `SkillsZipExtractorTest`: `updateAgentsMdForProject` with a missing zip source (no-op) and a real zip into a temp dir.
   - `ServicesProviderTest`: still passes (`getServletInstances("")` returns one instance). Optionally assert via a servlet test that a supplier returning the fallback path no longer gives 409 (existing guard tests need no change).
   - `OpenCodeViewTest`: keep as is. Update its Javadoc if it mentions `getActiveProjectPath`.
10. Verification: `getCompilationErrors`, plain JUnit tests of the opencode tests project (`runClassTests` per class, then the plainjunit package), and the manual test plan.

## 5. Acceptance criteria

- [ ] With no active solution (and login done, Servoy AI configured), the Servoy AI view shows the chat UI, not `opencode-no-solution.html`, and prompts work.
- [ ] `OpenCodeUtil.resolveWorkingDirectory()` returns the active project path when a solution is active, the workspace root otherwise, and `null` only when the workspace is unavailable.
- [ ] The fallback is returned unchanged: it is not walked up to a parent `.git`.
- [ ] `getActiveProjectPath()` is unchanged and still solution-only (AGENTS.MD update, `OpencodeIndexIgnorer`, skilltest `WorkspaceInputs`).
- [ ] The BFF proxies with the fallback directory when no solution is active, and `/file` serves files under the workspace root. `.git` and `~/.servoy` stay denied.
- [ ] The servlet's 409 guards still answer 409 when the supplier returns null or empty (existing guard tests unchanged and green).
- [ ] The opencode server starts with the working directory as cwd and `PWD` when no solution is active.
- [ ] Activating a solution switches the chat UI to the solution directory with no server restart. Deactivating falls back to the workspace root. Further activations keep switching (the listener is not removed after the first event).
- [ ] After activation of a solution, `AGENTS.MD` is updated in its root and `OpencodeIndexIgnorer` runs. Neither runs for the fallback directory. The AGENTS.MD update runs off the UI thread.
- [ ] The listener is registered once in `createPartControl` and removed in `dispose` (no leak after closing and reopening the view).
- [ ] `opencode-no-solution.html` is deleted and nothing in the bundle references it. `AGENTS.md` is updated.
- [ ] The status panel shows a sensible state when `GET solution` returns `{"name":null}` (no webui change).
- [ ] New and updated plain-JUnit tests pass; the opencode bundle compiles with zero errors.

### Manual test plan

1. Clean workspace, no solution: open Servoy AI. The chat UI loads, a prompt answers, a general Servoy question works. Click a file link in an answer (with a file under the workspace root): `/file` opens it.
2. In the chat ask the AI to create a solution through MCP. After activation the UI reloads onto the solution directory, the session list shows that directory's sessions, and `AGENTS.MD` exists in the solution root. The status panel shows the solution name.
3. Deactivate the solution (or close the active one): the UI reloads on the workspace-root directory and chat still works. The status panel shows no name.
4. File links work in both modes. `.git` and `~/.servoy` paths are still refused.
5. First run on a clean workspace with a fresh Eclipse state dir (no previous opencode install): the setup job runs, the server starts with the workspace root as cwd, no no-solution page appears.
6. Check that `.opencode/index` is not created in the workspace root (or note the impact). Run with the workspace inside a git repo and confirm the working directory is still the workspace root.
7. Close and reopen the view several times, then switch solutions: exactly one reload per switch (no listener leak).

## 6. Out of scope

- Webui changes (including the banner text on a 409).
- A dedicated no-solution folder, or a user setting for the fallback (only the single-method seam for a later change).
- Restarting the opencode server on solution switch.
- Writing `AGENTS.MD` or running the index ignorer for the workspace root.
- Changing the skilltest `WorkspaceInputs`, or the other MCP tools' no-solution messages.
- Preserving a running prompt's on-screen state across the UI reload.

## 7. Open questions

| Question | Owner | Status |
|---|---|---|
| Is the workspace root acceptable as the default fallback, given the codebase-index crawl and the AI seeing all projects? Alternative: `<workspace>/.servoy-ai-noproject/`. | Product / reporter | Assumed yes (approved approach); verify in manual test 6 |
| Should the AGENTS.MD update on switch honour `SERVOY_SKILL_OVERWRITE=false` exactly as the setup job does? | Developer | Assumed yes; confirm against `shouldSkipExtraction()` usage |
| Does opencode behave correctly with a non-git directory as its working directory? | Developer | Untested; manual test 1 and 5 |
| Rename `projectPathSupplier` to `workingDirectorySupplier` in the servlet (touches several tests' helpers)? | Developer | Open; default: keep the name and fix the Javadoc |

## 8. Follow-up (review)

- `/servoy_ai/file` denies the Eclipse workspace metadata folder `.metadata` like `.git` (lexical, 8.3 alias `METADA~n`, real path and link/junction aliases; 403). Needed because without a solution the root is the workspace root. Unit-tested in `WorkspaceFileReaderTest`.
- The no-arg `OpenCodeUtil.resolveWorkingDirectory()` and the `ServicesProvider` wiring are covered by the integration test `NoActiveSolutionWorkingDirectoryTest` (real workspace and Servoy model, solution deactivated and restored).
- The same test proves `/file` works with no active solution: a probe file in the workspace root is served (200) and `.metadata/.log` is refused (403). `/file` is not behind the opencode readiness gate, so no opencode is needed.
