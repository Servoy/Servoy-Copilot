# Triage Report — SVY-21866

**Subject:** Servoy AI: move a form, relation, valuelist or scope to another module

**Verdict:** PROCEED

## Reported problem

New Feature (component Servoy AI, fix version 2027.3, no comments, attachments or links).
An agent asked to "move this form to the shared module" cannot do it safely:

- No MCP tool moves a solution object to another module. `moveResource`
  (`ServoyCoderServer.moveResource`) only moves a file inside one project, and
  `duplicatePersist` (`PersistDuplicateService`, SVY-21138) copies, leaving the original and its
  references behind.
- When the agent moves the files by hand, Developer assigns new UUIDs to the moved methods, and
  form events bound to them stop working.

Acceptance criteria from the ticket:
1. After the move, every reference to the item, in every module, still works.
2. Form events bound to a moved scope's methods still fire.
3. A move to a module that a caller cannot see is refused, with the callers named.
4. The solution has no new markers after the move.

Proposed solution (ticket + user context): one MCP tool that moves a form, relation, valuelist or
scope to another module of the active solution "the way the Solution Explorer's Move actions do",
specifically following `MovePersistAction`.

## Root-cause assessment

This is a missing capability, not a bug. The core already implements the move in the UI layer of
servoy-eclipse (`com.servoy.eclipse.ui`, package `...views.solutionexplorer.actions`). Identical
logic exists on `lts_2026` (checked in `C:\Users\vosti\git_2026.3\servoy-eclipse`) and `master`
(`C:\Users\vosti\git_master\servoy-eclipse`): `AbstractMovePersistAction` and `Location` are
byte-identical, and `MovePersistAction`/`MoveScopeAction` differ only cosmetically (an image loader
call, and a removed cast).

### How `MovePersistAction` moves forms, relations, valuelists (and media, in-memory datasources)

`AbstractPersistSelectionAction.run()` → `MovePersistAction.doWork(IPersist[], IValidateName)`:

1. **Destination** (`AbstractMovePersistAction.askForNewLocation`, UI): an `OptionDialog` lists
   `getModulesOfActiveProject()` minus the persist's own solution. Then
   `nameValidator.checkName(name, uuid, new ValidatorSearchContext(type), false)` runs and a
   `MessageDialog` is shown when the name already exists. **This check only runs when the dialog
   path is used.** When `location` is preset (the only programmatic caller,
   `CreateLoginSolutionQuickFix.MoveForm`), `doWork` skips `askForNewLocation`, so no name check
   runs.
2. **Close editors:** `EditorUtil.closeEditor(persist)` uses
   `PlatformUI.getWorkbench().getActiveWorkbenchWindow()`. It must run on the SWT thread and returns
   null (NPE) off it.
3. **Workspace runnable**, scheduled asynchronously as a `RunInWorkspaceJob`
   (`IWorkspace.run(..., root rule, AVOID_UPDATE)`), with two passes:
   - **Pass 1: reset UUIDs and fix references.** For each persist, take the editing node
     (`servoyProject.getEditingPersist(uuid)`):
     - non-media: `AbstractPersistFactory.resetUUIDSRecursively(editingNode, EclipseRepository, true)`
       gives each node and its children a new UUID and returns an old→new map (SVY-17131,
       servoy-eclipse `afaa403fee`/`729f56b939`, 2022, "Link to methods is broken when a form is
       moved to a module"). The fresh UUIDs avoid the deserializer's duplicate-UUID handling
       (`SolutionDeserializer.POSSIBLE_DUPLICATE_UUID` → `ServoyBuilder.DUPLICATE_UUID` markers /
       resets) when the same UUID briefly appears in two projects;
     - media: `PersistCloner.duplicatePersist` into the destination, saved immediately;
     - `updateReferences(editingNode, uuidMap)` visits the **editing solution of every module of the
       active project** and rewrites (a) `WebComponent` handler properties that hold a mapped UUID,
       (b) `WebCustomType` child properties that hold one, (c) for every other persist, each
       `ContentSpec` property of type `IRepository.ELEMENTS` that holds one. Each changed module is
       saved with `saveEditingSolutionNodes(solution, true, false)`, and the moved node itself is
       saved when its own project did not change.
   - **Pass 2: `moveFiles`.** `SolutionSerializer.getFilePath(node, true)` gives the object file
     (`.frm`/`.rel`/`.val`) and `getScriptPaths(node, true)` the script files (form `.js`; for a
     TableNode the calc and foundset `.js`). Both are moved with
     `WorkspaceFileAccess.move(from, to)` (`IFile.move`), after `wsa.delete(target)`. The in-memory
     model is then re-parented: `editingNode.getParent().removeChild(node)` and
     `destination.getEditingSolution().addChild(node)`. For media the source object is deleted
     instead (`EclipseRepository.deleteObject` + save).
4. **Errors** go to `ServoyLog` plus a `MessageDialog`/`UIUtils.reportError` via
   `Display.asyncExec`. Nothing is returned to the caller.

Note: `moveFiles` moves only the object file and the script file(s). A form's `.less` and `.sec`
files are not moved explicitly. (`PersistDuplicateService.copyFormFiles` copies them by hand, which
suggests serialization does not cover them.) Cypress spec files named `<solution>.<form>.*` are not
touched either. Both need checking for the move tool.

### How scopes are moved: `MoveScopeAction` (not `MovePersistAction`)

Scopes are not persists with a file of their own, so `MovePersistAction` does not handle them.
`SolutionExplorerView` registers `MoveScopeAction` for `UserNodeType.GLOBALS_ITEM`. It:
- picks the destination with `NewScopeAction.askNewProject` (dialog over
  `NewScopeAction.getModules(project)` = `getModulesOfActiveProject()` minus the current one);
- builds `SolutionSerializer.getRelativePath(solution, false) + scopeName + ".js"` for source and
  target;
- refuses (information dialog) if the target file exists, otherwise calls
  `WorkspaceFileAccess.move(old, new)`, a single atomic `IFile.move`.

No UUID reset and no reference rewrite. Method/variable UUIDs travel inside the `.js` file
(`@properties={typeid:24,uuid:"..."}`), so form events that point at those UUIDs keep working
**provided the deserializer keeps the UUIDs**. With an atomic move there is never a moment where
the UUID exists in two projects. When an agent writes the new file before deleting the old one,
`SolutionDeserializer` sees a duplicate UUID and resets it, which is the ticket's symptom. Script
references (`scopes.pricing.*`) are by name and survive any move between modules of the same
flattened solution. This is the most likely root cause of the reported broken events, but I have
not verified it at runtime. An integration test must confirm that method UUIDs survive the move.

### Can the MCP bundle reuse the action without UI?

Partly, and not cleanly:
- `com.servoy.eclipse.developer.mcp` already `Require-Bundle`s `com.servoy.eclipse.ui`
  (`[2026.3.3,2027.6.0)`) and already uses `PersistCloner` from that package in
  `PersistDuplicateService`.
- The quick-fix pattern (subclass, set the protected `location`, call `doWork`; see
  `CreateLoginSolutionQuickFix.MoveForm`) works technically, but:
  - `doWork` calls `EditorUtil.closeEditor` directly, so it must run on the SWT thread. MCP tools
    run off it, so `Display.syncExec` would be needed;
  - the work runs as an async Job, so the tool cannot report success, failure or the new state;
  - errors appear as modal dialogs (a `null` shell in the quick-fix case), which would hang or
    disturb a headless or agent flow;
  - the name-clash check is skipped when `location` is preset, and `persistString` is null, so
    messages are broken;
  - `MoveScopeAction` cannot be driven without a `SolutionExplorerView`/selection at all.
- The reusable non-UI building blocks are all public and UI-free:
  `AbstractPersistFactory.resetUUIDSRecursively`, `SolutionSerializer.getFilePath`/`getScriptPaths`/
  `getRelativePath`, `WorkspaceFileAccess.move`, `ServoyProject.getEditingPersist`/
  `saveEditingSolutionNodes`, `EclipseRepository`, `PersistCloner.duplicatePersist`, and
  `IDeveloperServoyModel.getModulesOfActiveProject()`/`getNameValidator()`.

### Existing MCP side

- `ServoyDevServer.renameFile` → `PersistRenameService.renameByName` (SVY-21136/21179) and
  `ServoyDevServer.duplicatePersist` → `PersistDuplicateService` (SVY-21138). Both are thin `@Tool`
  wrappers over a service with a `protected getServoyModel()` seam (commit `31561387`) and
  plain-JUnit + Mockito tests. A new `PersistMoveService` plus a `movePersist` tool fits that shape.
- `ServoyArtifactCreationService.resolveTargetProject(String)` (SVY-21842, `412c5bb2`) resolves a
  solution name to the active solution or one of `getModulesOfActiveProject()`. It throws a clear
  error for a workspace solution outside the active set and for unknown names. This is the right
  validation for the destination module, and the same list `MovePersistAction` offers.
- Look up the source item in the active project's **editing flattened solution** (AGENTS.md §1c:
  `getEditingFlattenedSolution().getForm/getRelation/getValueList`). The owning module is then
  `persist.getRootObject().getName()`. Do not use `getEditingSolution()` as
  `PersistDuplicateService`/`PersistRenameService` do. For scopes: `FlattenedSolution.getScopeNames()`
  or a probe of `<module>/<scope>.js` across the modules (a scope name may exist in several modules,
  and then it is ambiguous).
- `ServoyIdeServer.findReferences` exists for method/variable references. It may help find callers
  for criterion 3.

## Ticket premise check

- **Need:** valid. The gap is real: there is no cross-module move tool, and doing it by hand breaks
  UUID links.
- **"Do it the way MovePersistAction does":** right for forms, relations and valuelists (UUID reset
  plus reference rewrite across all modules, then the file move and model re-parent). It does
  **not** cover scopes. Those follow `MoveScopeAction` (atomic `.js` file move, no UUID reset), so
  the tool needs two code paths.
- **Calling the action directly** is not a good fit (SWT thread, async job, modal error dialogs, no
  result, skipped name check). The logic should be replicated in a UI-free MCP service that runs
  synchronously in `IWorkspace.run(..., root, AVOID_UPDATE)`, mirrors `MovePersistAction` step by
  step, and closes open editors through `Display.syncExec`. Or the core should get a UI-free helper
  (see approaches).
- **Acceptance criterion 3 (refuse when a caller cannot see the destination, and name the
  callers)** goes **beyond** what the Solution Explorer does. Neither action checks module
  visibility. Example: moving a form from module `orders` to `shared` is fine if `orders` includes
  `shared`. Moving `pricing` into module `X` breaks callers in module `Y` when `Y` does not have
  `X` in its module tree, and the Solution Explorer silently lets that happen (markers appear
  afterwards). This needs new logic:
  1. collect the referencing solutions (persist references from the same visitor pass by UUID; by
     name for relations/valuelists/forms in persist properties; script references from
     `findReferences` or the DLTK index);
  2. check that the destination is in each referrer's own module closure;
  3. refuse before changing anything.

  The exact scope of "caller" (persist properties only, or also JS code) is a spec decision. It
  does not block triage.
- **Acceptance criterion 4 (no new markers):** reachable if the tool waits for the build after the
  move and compares problem markers before and after across the active modules. That also makes a
  cheap safety net and gives the agent a report.
- **Media and in-memory datasources** are supported by `MovePersistAction` but not asked for. Media
  is cheap to add through the same path (`PersistCloner.duplicatePersist` + delete). The spec should
  decide; the default is to stay with the ticket's four kinds.

## Approaches considered

1. **New UI-free `PersistMoveService` + `movePersist` MCP tool in Copilot that replicates
   `MovePersistAction` (forms/relations/valuelists) and `MoveScopeAction` (scopes), run
   synchronously.** Find the item via the editing flattened solution, resolve and validate the
   destination via `resolveTargetProject`, refuse moves to the same module and name clashes in the
   destination, close editors via `syncExec`, then in one `IWorkspace.run` (root rule,
   `AVOID_UPDATE`): `resetUUIDSRecursively` + reference rewrite over
   `getModulesOfActiveProject()`, file moves via `WorkspaceFileAccess`, model re-parent. Also move
   the `.less`/`.sec` (and Cypress spec) companions. Add the visibility pre-check (criterion 3) and
   the marker diff (criterion 4). Return structured JSON.
   - Pros: works on every supported Servoy branch with no core release; synchronous with a real
     result; testable with the existing seam + Mockito pattern; matches
     `PersistRenameService`/`PersistDuplicateService`.
   - Cons: duplicates about 150 lines of core logic that can drift from `MovePersistAction`;
     mitigate with a Javadoc cross-reference and an integration canary.
2. **Extract a UI-free mover into servoy-eclipse core** (e.g. a `PersistMover` in
   `com.servoy.eclipse.core`/`.model` used by both `MovePersistAction` and `MoveScopeAction`) and
   call it from the MCP tool.
   - Pros: one implementation; the Solution Explorer gets the same visibility check.
   - Cons: a cross-repo change; Copilot's `com.servoy.eclipse.ui` range starts at 2026.3.3, so the
     helper would have to ship on `lts_2026` and `release` too, or the tool would need a fallback;
     larger blast radius.
3. **Subclass `MovePersistAction` from the MCP side** (quick-fix pattern) inside
   `Display.syncExec`.
   - Pros: least code.
   - Cons: async job and no result; modal error dialogs; name check skipped; no scope support;
     cannot meet criteria 3 or 4.
4. **No code change**: keep telling the agent to ask the user to use the Solution Explorer.
   - Pros: zero risk.
   - Cons: the ticket's case stays unsolved, and agents keep trying manual file moves that break
     event bindings.

## Recommendation

**PROCEED with approach 1.** Add `PersistMoveService` in `com.servoy.eclipse.developer.mcp.services`
with a `protected getServoyModel()` seam, and a `movePersist` `@Tool` on `ServoyDevServer` with
parameters `persistType` (form|relation|valuelist|scope), `name`, `destinationSolution` and an
optional source `solutionName` for disambiguation. Base it on the code paths named above:
`MovePersistAction` for forms/relations/valuelists and `MoveScopeAction` for scopes. Run
synchronously in a workspace runnable, close editors via `Display.syncExec`, reuse
`resolveTargetProject` for the destination, and resolve the source via the editing flattened
solution. Treat the module-visibility check (criterion 3) and the before/after marker comparison
(criterion 4) as new logic the spec must define.

Points the spec must settle:
- the definition of "caller" for criterion 3 (persist references only, or also JS code);
- whether `.less`/`.sec`/Cypress spec files move with a form;
- behaviour when a scope with the same name already exists in the destination (MoveScopeAction
  refuses; keep that);
- whether media is included.

Tests: plain JUnit + Mockito for guards, validation and dispatch, plus a thin `integrationpde`
canary that moves a form and a scope between real modules. The canary must assert:
- the `.frm`/`.js` files end up in the target project;
- form event handler UUIDs still resolve (the scope's method UUIDs are kept);
- no new markers appear.

Alternative 2 (core extraction) is the better long-term home, so raise it as a separate servoy-eclipse
case. It should not block this feature.

## Git history findings

- servoy-eclipse `MovePersistAction`:
  - `afaa403fee`/`729f56b939` (2022-06-07, SVY-17131) added the UUID reset and the cross-module
    handler/ELEMENTS reference rewrite;
  - `6a8ce09835` (2025-08-20, SVY-20296) switched from persist ids to UUIDs;
  - `98447e0b3a`/`1c4cce862e` (SVY-20655) and `703adaf924` (2025-11-13) changed the saves to
    `saveEditingSolutionNodes(..., true, false)` to fix a `CountDownLatch` deadlock in
    `EclipseRepository.updateNodesInWorkspace` when called inside the workspace runnable. **The MCP
    implementation must use the same non-waiting save variant inside its runnable.**
- servoy-eclipse `MoveScopeAction`: `efdcf656c8` (2024-03-11, SVY-18980) was the last functional
  update.
- Copilot:
  - `4a5ee006` (SVY-21138) `duplicatePersist`;
  - `0baa5530`/`aef7bd18`/`b3e7fc21` (SVY-21136/21179) rename;
  - `31561387` added the model seams;
  - `412c5bb2` (SVY-21842) `resolveTargetProject`/module targeting.
- No earlier move tool or move spec in `docs/`. No dependency changes are relevant.
