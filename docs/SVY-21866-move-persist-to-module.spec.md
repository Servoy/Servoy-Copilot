# Spec: SVY-21866 — Servoy AI: move a form, relation, valuelist or scope to another module

Jira: SVY-21866 (New Feature, component Servoy AI, fix version 2027.3, status In Progress; no
comments, attachments or links). Triage report: `docs/SVY-21866-triage.md` (verdict PROCEED,
approach 1 approved).

## 1. Goal

"Move this form to the shared module" is a normal request, but today an agent cannot do it: no MCP
tool moves a solution object to another module, and moving the files by hand breaks references
(Developer gives the moved methods new UUIDs, so form events bound to them stop working). This
feature adds one MCP tool, `movePersist`, that moves a **form, relation, valuelist, scope or media**
from one module of the active solution to another, the way the Solution Explorer's *Move* actions
do (`MovePersistAction` for forms/relations/valuelists/media, `MoveScopeAction` for scopes; user
context: "see movepersistaction for how the move should be done"). The tool runs synchronously,
refuses moves that would leave a referencing solution unable to see the item, and reports any
problem markers the move introduced.

## 2. Background

### 2.1 Ticket acceptance criteria (verbatim intent)

1. After the move, every reference to the item, in every module, still works.
2. Form events bound to a moved scope's methods still fire.
3. A move to a module that a caller cannot see is refused, with the callers named.
4. The solution has no new markers after the move.

Example from the ticket: the agent moves scope `pricing` from module `orders` to `shared`. Every
`scopes.pricing.*` call still works, and the buttons whose `onAction` points at a `pricing` method
still run it.

### 2.2 What the MCP side has today

- `ServoyCoderServer.moveResource` moves a file inside one project only.
- `ServoyDevServer.duplicatePersist` → `PersistDuplicateService` (SVY-21138) copies; the original and
  its references stay behind.
- `ServoyDevServer.renameFile` → `PersistRenameService` (SVY-21136/21179), which also renames the
  Cypress spec/setup files of a form via `com.servoy.eclipse.cypress.services.FormSpecGenerator`.
- `ServoyArtifactCreationService.resolveTargetProject(String)` (SVY-21842) resolves a solution name to
  the active solution or one of `getModulesOfActiveProject()` (active solution, its modules, its
  import hooks) and throws `RepositoryException` with clear messages otherwise.
- Model seam pattern: `protected IDeveloperServoyModel getServoyModel()` on the services
  (`PersistDuplicateService`, `ServoyArtifactCreationService`, `CodeAnalysisService`).
- `IdeStateService` already has the marker and build seams this feature needs as a pattern:
  `protected IMarker[] findMarkers(IResource)` and `protected void joinAutoBuild()`
  (`Job.getJobManager().join(ResourcesPlugin.FAMILY_AUTO_BUILD, null)`).

### 2.3 How the core moves forms, relations, valuelists, media (`MovePersistAction`)

servoy-eclipse `com.servoy.eclipse.ui/.../views/solutionexplorer/actions/MovePersistAction.java`
(identical logic on `lts_2026` and `master`):

1. Destination: `AbstractMovePersistAction.askForNewLocation` (dialog over
   `getModulesOfActiveProject()` minus the own solution) plus a `nameValidator.checkName(...)` name
   check, **only on the dialog path**.
2. `EditorUtil.closeEditor(persist)` (needs the SWT thread; `PlatformUI.getWorkbench()
   .getActiveWorkbenchWindow()` is null off it). It closes **without saving**.
3. A `RunInWorkspaceJob` (root rule) running an `IWorkspaceRunnable` with two passes:
   - Pass 1, per persist, on the editing node `servoyProject.getEditingPersist(uuid)`:
     - non-media: `AbstractPersistFactory.resetUUIDSRecursively(editingNode, (EclipseRepository)
       root.getRepository(), true)` → map old UUID string → new UUID string (SVY-17131);
     - media: `PersistCloner.duplicatePersist(editingNode, name, destinationProject,
       DummyValidator.INSTANCE)`, map `{oldUuid → duplicateUuid}`, save the duplicate with
       `saveEditingSolutionNodes(new IPersist[]{duplicate}, true, false)`;
     - `updateReferences(editingNode, uuidMap)`: visit the editing solution of **every**
       `getModulesOfActiveProject()` project and rewrite (a) `WebComponent` handler properties (from
       its `WebObjectSpecification.getHandlers()`) holding a mapped UUID, (b) properties of
       `WebCustomType` children holding one, (c) for any other persist, every non-metadata,
       non-deprecated `ContentSpec` element of type `IRepository.ELEMENTS` holding one. Each changed
       module is saved with `saveEditingSolutionNodes(new IPersist[]{editingSolution}, true, false)`;
       the moved node is saved itself when its own project did not change.
   - Pass 2, `moveFiles`: `SolutionSerializer.getFilePath(node, true)` (object file) and
     `getScriptPaths(node, true)` (script files), moved with `WorkspaceFileAccess.move` after
     `wsa.delete(target)`; then `node.getParent().removeChild(node)` and
     `destination.getEditingSolution().addChild(node)`. Media: `EclipseRepository.deleteObject(node)` +
     save of the source instead.
4. Errors: `ServoyLog` + modal dialogs; nothing is returned.

### 2.4 How the core moves scopes (`MoveScopeAction`)

Scopes have no object file. `MoveScopeAction` builds
`SolutionSerializer.getRelativePath(solution, false) + scopeName + SolutionSerializer.JS_FILE_EXTENSION`
for source and target, refuses when the target exists, otherwise calls `WorkspaceFileAccess.move`
(one atomic `IFile.move`). No UUID reset, no reference rewrite: the method/variable UUIDs travel in the
`.js` file (`@properties={typeid:24,uuid:"..."}`), and script references (`scopes.pricing.*`) are by
name. Because the move is atomic, the UUID never exists in two projects at once, so
`SolutionDeserializer` does not reset it (writing the new file before deleting the old one is what
triggers the reset — the ticket's symptom).

### 2.5 Companion files

- Form `.less` (`SolutionSerializer.FORM_LESS_FILE_EXTENSION`) and `.sec`
  (`DataModelManager.SECURITY_FILE_EXTENSION_WITH_DOT`) files sit next to the `.frm`
  (`getFilePath(form, ...).getLeft() + formName + ext`). `MovePersistAction.moveFiles` does not move
  them; `PersistDuplicateService.copyFormFiles` copies them by hand.
- Cypress form specs live **outside** the solution projects, in the workspace folder
  `<workspace>/jenkins-custom/e2e-test-scripts/cypress/cy-form/` (`*.spec.cy.js|ts`) and
  `.../cypress/cy-form-spec/` (setup `*.spec.js|ts`), named `<solution>.<form><ext>`
  (`FormSpecGenerator.findExistingSpecFile` / `findExistingSetupFile`, `SPEC_CY_EXTENSIONS`,
  `SPEC_SETUP_EXTENSIONS`). The file name carries the **owning solution** as prefix, so after a move
  `<source>.<form>.*` must become `<destination>.<form>.*` (same folder, same extension) — the same
  shape `PersistRenameService.renameFormSpecFiles` uses for a rename.

## 3. Design

### 3.1 Tool surface (`ServoyDevServer.movePersist`)

New section in `ServoyDevServer` after `duplicatePersist`:

```java
// -------------------------------------------------------------------------
// SVY-21866: movePersist MCP tool
// -------------------------------------------------------------------------

private final PersistMoveService persistMoveService = new PersistMoveService();

@Tool(name = "movePersist", description = "Moves a form, relation, valuelist, scope or media to another module of the active solution, "
		+ "the way the Solution Explorer's Move actions do: references to it in every module are kept working "
		+ "(forms/relations/valuelists get new UUIDs and every reference is rewritten; a scope's .js file is moved atomically, "
		+ "so its method UUIDs and form event bindings stay valid). A form's .less/.sec files and its Cypress spec files move with it. "
		+ "Refuses the move when a solution that references the item does not have the destination in its module tree, and names those solutions. "
		+ "Waits for the build and reports problem markers that are new after the move. Never use moveResource or file writes to move these objects.", type = "object")
public String movePersist(
		@ToolParam(name = "persistType", description = "Type to move: 'form', 'relation', 'valuelist', 'scope' or 'media'.", required = true) String persistType,
		@ToolParam(name = "name", description = "Name of the form, relation, valuelist, scope (e.g. 'pricing') or media (e.g. 'logo.png').", required = true) String name,
		@ToolParam(name = "solutionName", description = "Solution that currently holds the item. Optional; needed only when a scope name exists in more than one module.", required = false) String solutionName,
		@ToolParam(name = "destinationSolution", description = "Solution to move it to: the active solution or one of its modules.", required = true) String destinationSolution) {
	return persistMoveService.movePersist(persistType, name, solutionName, destinationSolution);
}
```

Brace/format style of `ServoyDevServer` (K&R, tabs) is kept; do not reformat the file.

### 3.2 `PersistMoveService` (new, `com.servoy.eclipse.developer.mcp.services`)

Public entry point `public String movePersist(String persistType, String name, String solutionName, String destinationSolution)`
(same parameter order as `duplicatePersist`: persistType, name, source solutionName, destinationSolution).
UI-free, synchronous. Class Javadoc names `MovePersistAction` / `MoveScopeAction` (servoy-eclipse
`com.servoy.eclipse.ui ...views.solutionexplorer.actions`) as the logic it mirrors and says that a
change there must be mirrored here until the follow-up core extraction (section 6) lands.

Flow (each step returns an `Error: ...` string on failure; nothing is changed before step 6):

1. **Validate parameters** — `persistType`, `name`, `destinationSolution` non-blank; `persistType`
   (trimmed, lower-case) in {form, relation, valuelist, scope, media}.
2. **Resolve the destination** with `resolveTargetProject(destinationSolution)` of a
   `ServoyArtifactCreationService` obtained through a seam (`protected ServoyArtifactCreationService
   getArtifactCreationService()`, whose default returns a `new ServoyArtifactCreationService()`
   whose own `getServoyModel()` delegates to this service's `getServoyModel()`, so one model mock
   drives both in tests). A `RepositoryException` becomes `"Error: " + e.getMessage()`.
3. **Resolve the source** (AGENTS.md §1c):
   - `activeProject = getServoyModel().getActiveProject()`; `fs = activeProject.getEditingFlattenedSolution()`.
   - form/relation/valuelist/media: `fs.getForm(name)` / `fs.getRelation(name)` / `fs.getValueList(name)` /
     `fs.getMedia(name)`. Source solution = `persist.getRootObject().getName()`, source project =
     `getServoyModel().getServoyProject(thatName)`. If `solutionName` is given it must equal the owner,
     else "not found in solution" error. The editing node is `sourceProject.getEditingPersist(persist.getUUID())`.
   - scope: probe every project of `getModulesOfActiveProject()` for the file
     `SolutionSerializer.getRelativePath(project.getEditingSolution(), false) + name + SolutionSerializer.JS_FILE_EXTENSION`
     through the file-access seam (`exists`). Zero hits → not found; more than one and no
     `solutionName` → ambiguous; `solutionName` given → that project must have the file.
4. **Guards**
   - same module: source solution name equals destination project name → refuse.
   - name clash in the destination's editing solution: form/relation/valuelist/media with the same name
     and a different UUID (`getForm`/`getRelation`/`getValueList`/media lookup on
     `destProject.getEditingSolution()`); scope: destination `.js` file already exists (as
     `MoveScopeAction`). This replaces the name check `MovePersistAction` only does in its dialog.
5. **Visibility pre-check (criterion 3)** — see 3.3. Refuse when any referrer cannot see the destination.
6. **Marker baseline** (3.5), then **close editors** (3.6), then **run the move** in the workspace
   runnable (3.4), then **wait for the build and diff markers** (3.5), then return the result (3.7).

Brace style: follow `PersistDuplicateService` (K&R, tabs, the closest neighbour). Never call
`formatFile` on any file; match each edited file's existing brace style.

### 3.3 Module-visibility pre-check (criterion 3) — persist references only

Definition (decided at the triage gate): a **caller** is a persist in a solution of
`getModulesOfActiveProject()` — other than the moved item and its own descendants — whose stored
properties reference the item. JavaScript code references are **not** part of this check (they are
covered by the marker diff, 3.5).

Target set for the scan:
- form/relation/valuelist/media: the UUID strings of the item and all its descendants (collected with
  `acceptVisitor` on the editing node, before any reset), plus the item's name.
- scope: the UUID strings of the scope's methods and variables owned by the source module
  (`fs.getScriptMethods(name, false)` / `fs.getScriptVariables(name, false)`, filtered on
  `getRootObject().getName()` = source), plus the name.

A persist `o` references the item when (one reusable visitor, the same traversal shape as
`MovePersistAction.updateReferences`):
- **by UUID**: a `WebComponent` handler property (`WebObjectSpecification.getHandlers()`), a property
  of a `WebCustomType` child (`getPropertyDescription().getProperties()`), any other spec property
  of the `WebComponent`, or a non-metadata, non-deprecated `ContentSpec` element of type
  `IRepository.ELEMENTS` holds (via `Utils.getAsUUID(value, false)` / string compare) one of the target
  UUIDs;
- **by name** (string-valued properties only):
  - relation: a property named `relationName` or `dataProviderID` (or a `WebComponent` spec property
    of type relation/dataprovider) whose value, split on `.`, has the relation name as one of its
    segments other than the last (or equals it, for `relationName`);
  - form / valuelist / media: a `WebComponent` spec property of type form / valuelist / media whose
    value equals the name (older forms store these by name);
  - scope: a `dataProviderID` (or dataprovider-typed spec property) starting with
    `scopes.<scope>.`.

For every referrer solution `R` (the root object name of `o`), compute its module closure: the names
of `getServoyModel().getServoyProject(R).getModules()` (includes `R` itself, transitive). `R` can see
the destination when the destination name is in that closure. The **source solution counts as a
referrer too** when it holds references (e.g. a form of `orders` using a relation that is moved out of
`orders` to a module `orders` does not include).

Any `R` that cannot see the destination → refuse before changing anything (error message in 3.8),
listing each such solution with up to 5 referrer descriptions per solution
(`form 'orderDetail'`, `element 'btnPrice' of form 'orderDetail' (onAction)`, `relation 'x'`, ...),
at most 20 descriptions overall, then `... and N more`.

Keep the scan a package-visible-for-reading, side-effect-free method (e.g.
`protected Map<String, List<String>> findInvisibleReferrers(...)`) so tests drive it with mocked
persists and a seam for the content spec (`protected ContentSpec getContentSpec()`, default
`((EclipseRepository)ApplicationServerRegistry.get().getDeveloperRepository()).getContentSpec()`).

### 3.4 The move itself

All inside **one** runnable passed to a seam:

```java
protected void runInWorkspace(IWorkspaceRunnable runnable) throws CoreException {
	IWorkspace ws = ResourcesPlugin.getWorkspace();
	ws.run(runnable, ws.getRoot(), IWorkspace.AVOID_UPDATE, null);
}
```

Synchronous (not a `RunInWorkspaceJob`). Every save inside it uses
`saveEditingSolutionNodes(nodes, true, false)` — the non-waiting variant (SVY-20655 deadlock in
`EclipseRepository.updateNodesInWorkspace`). File operations go through a seam
`protected IFileAccess getFileAccess()` returning `new WorkspaceFileAccess(ResourcesPlugin.getWorkspace())`.

**Form / relation / valuelist** (mirror `MovePersistAction` pass 1 + 2 for one persist):
1. `uuidMap = resetUUIDs(editingNode)` — seam `protected Map<? extends Object, ? extends Object> resetUUIDs(IPersist node)`
   wrapping `AbstractPersistFactory.resetUUIDSRecursively(node, (EclipseRepository)node.getRootObject().getRepository(), true)`.
2. `updateReferences(editingNode, uuidMap)` — the same three rewrite rules and save logic as
   `MovePersistAction.updateReferences` over `getModulesOfActiveProject()`; count rewritten properties
   per solution for the result.
3. `moveFiles`: same as `MovePersistAction.moveFiles` (`getFilePath(node, true)`,
   `getScriptPaths(node, true)`, `delete(target)` then `move`, relative path from
   `node.getRootObject().getName() + '/'` to `destProject.getSolution().getName() + '/'`), then
   re-parent `node.getParent().removeChild(node)` / `destProject.getEditingSolution().addChild(node)`.
4. Form only — companions, in the same runnable, after the `.frm`/`.js` move: for `.less` and `.sec`,
   if `<sourceDir><form><ext>` exists and the destination path does not, `move` it; record moved paths.
   (If a step shows the serializer already moved one of them, skip it silently — existence decides.)

**Media** (mirror the media branch of `MovePersistAction`):
1. `duplicate = PersistCloner.duplicatePersist(editingNode, media.getName(), destProject, DummyValidator.INSTANCE)`
   (seam `protected IPersist duplicateMedia(...)`), save it with `saveEditingSolutionNodes(..., true, false)`
   on the **source** project as the core does;
2. `updateReferences(editingNode, singletonMap(oldUuid, duplicateUuid))`;
3. delete the source: `((EclipseRepository)root.getRepository()).deleteObject(editingNode)` + save
   (seam `protected void deleteSourceMedia(...)`), no file move.

**Scope** (mirror `MoveScopeAction`): one `getFileAccess().move(oldScriptPath, newScriptPath)`. No UUID
reset, no reference rewrite, no `removeChild/addChild` (the deserializer reloads both projects).

**Cypress companions (forms only)** — after the runnable succeeded, through a seam
`protected List<String> moveCypressSpecFiles(String formName, String sourceSolution, String destSolution)`:
using `FormSpecGenerator.findExistingSpecFile` / `findExistingSetupFile(form, source)`, rename only a
file whose name starts with `<source>.` to `<dest>.<form><same extension>` in the same folder when the
target does not exist (`java.nio.file.Files.move`), as `PersistRenameService.renameFormSpecFiles` does.
Unprefixed legacy spec files (`<form>.spec.cy.js`) are left alone. Failures are logged
(`ServoyLog.logWarning`) and reported in the result, not fatal.

Failure inside the runnable: catch, `ServoyLog.logError`, return the "failed" error (3.8). There is no
rollback (same as the core); the message says the workspace may be partially changed.

### 3.5 Marker diff (criterion 4)

- Seams: `protected IMarker[] findProblemMarkers(IProject project) throws CoreException`
  (`project.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE)`) and
  `protected void joinAutoBuild()` (as `IdeStateService`).
- Scope: the projects of `getModulesOfActiveProject()` (they include source and destination).
- Baseline: `joinAutoBuild()` then collect before step 6's editor close.
- After: `joinAutoBuild()` (the runnable's resource changes trigger the auto-build), collect again.
- Only severity `ERROR` and `WARNING` count. Marker key = `type | severity | message | path inside the
  solution` (project-relative path with the first segment of the workspace path dropped, so a marker
  that just moved with its file from `orders/forms/f.frm` to `shared/forms/f.frm` is **not** new)
  `| line`. New = after keys minus before keys (multiset by key).
- Report up to 50 new markers in the result (`solution`, `path`, `line`, `severity`, `message`) and the
  total count. New markers do not turn the result into an error; `status` stays `ok` with a
  `warning` field (the move is already done — the agent must fix or report them).

### 3.6 Editors

Seam `protected boolean closeOpenEditors(IPersist persist, String workspaceRelativeScriptPath)`:
default runs in `Display.getDefault().syncExec`, walks `PlatformUI.getWorkbench()
.getActiveWorkbenchWindow().getPages()` editor references (same match as `EditorUtil.closeEditor`:
`editor.getAdapter(IPersist.class)` equals the persist, or — scope — the editor input's `IFile`
adapter has that workspace path). If any matching editor is **dirty**, close nothing and return
false; otherwise close them with `page.closeEditor(editor, false)` and return true. A `false` result
refuses the move (error in 3.8). This deliberately differs from `MovePersistAction`, which closes
without saving and silently drops unsaved changes. `MoveScopeAction` does not close editors; closing
the scope's editor here avoids an editor on a moved file.

### 3.7 Result (JSON, same hand-built style as `PersistDuplicateService.successJson`, escaped)

```json
{"status":"ok","moved":"pricing","persistType":"scope","from":"orders","to":"shared",
 "movedFiles":["orders/pricing.js -> shared/pricing.js"],
 "updatedReferences":[{"solution":"orders","properties":3}],
 "newMarkers":[{"solution":"orders","path":"forms/x.frm","line":-1,"severity":"ERROR","message":"..."}],
 "newMarkerCount":1,
 "warning":"The move introduced 1 new problem marker(s); see newMarkers."}
```

`updatedReferences` is empty for scopes; `newMarkers`/`warning` are omitted (or empty / absent) when
there are none; Cypress renames are listed in `movedFiles`; a Cypress failure adds
`"cypressWarning":"..."`.

### 3.8 Error messages (exact)

| Case | Message |
|---|---|
| missing persistType | `Error: persistType is required.` |
| missing name | `Error: name is required.` |
| missing destination | `Error: destinationSolution is required.` |
| bad type | `Error: Unsupported persistType '<t>'. Supported: form, relation, valuelist, scope, media.` |
| destination invalid / no active solution | `Error: ` + `resolveTargetProject` message (e.g. `No active Servoy solution project found`, `Solution 'x' not found in the workspace.`, `Solution 'x' is not the active solution or one of its modules ...`) |
| solutionName given but invalid | same `resolveTargetProject` messages, for `solutionName` |
| not found | `Error: <Type> '<name>' not found in the active solution or its modules.` (`<Type>` = Form, Relation, ValueList, Scope, Media) |
| not found in given source | `Error: <Type> '<name>' not found in solution '<solutionName>'.` |
| ambiguous scope | `Error: Scope '<name>' exists in more than one module (<a>, <b>). Pass solutionName to choose one.` |
| same module | `Error: <Type> '<name>' is already in solution '<dest>'.` |
| name clash | `Error: A <type> named '<name>' already exists in solution '<dest>'.` |
| scope clash | `Error: Scope '<name>' already exists in solution '<dest>' (<dest>/<name>.js).` |
| invisible callers | `Error: Cannot move <type> '<name>' from '<src>' to '<dest>': it is referenced from solutions that do not have '<dest>' in their module tree: <R1> (<desc>, <desc>); <R2> (<desc>). Add '<dest>' as a module of those solutions, or choose another destination.` |
| dirty editor | `Error: <Type> '<name>' has unsaved changes in an open editor. Save or close the editor first.` |
| failure during move | `Error: Moving <type> '<name>' from '<src>' to '<dest>' failed: <message>. The workspace may be partially changed; check solutions '<src>' and '<dest>'.` |

`<type>` lower-case (`form`, `relation`, `valuelist`, `scope`, `media`).

### 3.9 Git history (from the triage report)

- servoy-eclipse `MovePersistAction`: `afaa403fee`/`729f56b939` (2022-06-07, SVY-17131) UUID reset +
  cross-module reference rewrite; `6a8ce09835` (2025-08-20, SVY-20296) ids → UUIDs;
  `98447e0b3a`/`1c4cce862e`/`703adaf924` (SVY-20655, 2025-11-13) switched saves to
  `saveEditingSolutionNodes(..., true, false)` to fix a `CountDownLatch` deadlock inside the workspace
  runnable — **this implementation must use that variant**.
- servoy-eclipse `MoveScopeAction`: `efdcf656c8` (2024-03-11, SVY-18980) last functional change.
- Copilot: `4a5ee006` (SVY-21138) duplicatePersist; `0baa5530`/`aef7bd18`/`b3e7fc21` rename;
  `31561387` model seams; `412c5bb2` (SVY-21842) `resolveTargetProject`.

## 4. Implementation plan

1. **`bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/services/PersistMoveService.java`**
   (new): everything in 3.2–3.8. Protected seams (all needed so the plain tests never reach a bundle
   `Activator`, `PlatformUI`, `Display`, `ResourcesPlugin` or `ApplicationServerRegistry`):
   `getServoyModel()`, `getArtifactCreationService()`, `getFileAccess()`, `getContentSpec()`,
   `resetUUIDs(IPersist)`, `duplicateMedia(...)`, `deleteSourceMedia(...)`,
   `runInWorkspace(IWorkspaceRunnable)`, `closeOpenEditors(IPersist, String)`,
   `findProblemMarkers(IProject)`, `joinAutoBuild()`, `moveCypressSpecFiles(String, String, String)`.
   No `EditorUtil` call (it reaches `com.servoy.eclipse.ui.Activator`/`PlatformUI`); editor logic only
   inside the `closeOpenEditors` default.
2. **`ServoyDevServer.java`**: field + `@Tool movePersist` (3.1). Keep the instance-field style of
   `persistDuplicateService`; add a `protected PersistMoveService getPersistMoveService()` seam only if
   the wrapper test needs it (plain bundle tests can subclass).
3. **MANIFEST.MF** of `com.servoy.eclipse.developer.mcp`: verify (do not assume) that every needed
   package/bundle is already reachable: `com.servoy.eclipse.model` (`WorkspaceFileAccess`,
   `SolutionSerializer`, `EclipseRepository`, `DataModelManager`), `com.servoy.eclipse.ui`
   (`PersistCloner`), `com.servoy.eclipse.cypress` (`FormSpecGenerator`), `org.eclipse.ui`,
   `org.sablo` (`WebObjectSpecification`, `PropertyDescription`). Add only what is missing; keep the
   72-byte line rule.
4. **Plain-JUnit test** `tests/com.servoy.eclipse.developer.mcp.tests/src/test/java/com/servoy/eclipse/developer/mcp/plainjunit/services/PersistMoveServiceTest.java`
   (that test bundle is a plain bundle, so the test subclasses the service and overrides the
   protected seams; no reflection) — see 5.2.
5. **Integration canary** `.../integrationpde/PersistMoveIntegrationTest.java` (new; no existing move
   test fits — `PersistDuplicateIntegrationTest` is about copies) — see 5.3.
6. Run `getCompilationErrors` after each edit (same `execute` script), fix SpotBugs high/highest in the
   new code, run the plain tests with `eclipse-ide` `runJUnitTests` (package
   `com.servoy.eclipse.developer.mcp.plainjunit.services` / the class), the canary with
   `eclipse-pde runJUnitPluginTests` (launcher `PDEIntegrationTestsBaseCopy-lts_2026` or `-release`
   matching the workspace branch).
7. Update the test catalogue in `AGENTS.md` if it lists the persist services' tests (one line).

## 5. Acceptance criteria

### 5.1 Functional

- [ ] `movePersist` moves a form (`.frm`, `.js`, `.less`, `.sec`, prefixed Cypress spec/setup files) from
      one module to another; files end up in the destination project and are gone from the source.
- [ ] After a form/relation/valuelist move, every persist reference in every module (handler properties,
      custom-type properties, `ELEMENTS` properties such as `extendsID`, tab `containsFormID`,
      `valuelistID`, method ids) points at the new UUIDs; the form's own event handlers still resolve.
- [ ] A scope move is one atomic `.js` move; the scope's method/variable UUIDs are unchanged, and form
      events bound to them still resolve (criterion 2).
- [ ] Media moves via duplicate-in-destination + delete-from-source, with references rewritten.
- [ ] Move refused (nothing changed) when a referencing solution does not have the destination in its
      module tree; the message names those solutions and the referrers (criterion 3).
- [ ] Same-module moves, name clashes, unknown names, ambiguous scopes, invalid destinations and dirty
      editors are refused with the messages in 3.8.
- [ ] The tool waits for the build and reports new ERROR/WARNING markers across the active modules;
      a clean move reports none (criterion 4).
- [ ] Runs synchronously, uses `saveEditingSolutionNodes(..., true, false)` inside one
      `IWorkspace.run(root, AVOID_UPDATE)` runnable, never shows a dialog.

### 5.2 Plain-JUnit tests (`PersistMoveServiceTest`, Jupiter + Mockito)

**Lesson from previous cases (must hold):** plainjunit tests run on Jenkins under plain Maven
surefire **without OSGi**. No plain test may reach a bundle `Activator.getDefault()`/`getInstance()`
(e.g. `com.servoy.eclipse.ui.Activator`), `PlatformUI`, `EditorUtil`, `Display`, `ResourcesPlugin`,
`ApplicationServerRegistry` or `ServoyModelManager`, directly or transitively, unless it is mocked or
behind one of the seams of item 4.1. Every test therefore overrides **all** of: `getServoyModel`,
`getArtifactCreationService` (or lets it delegate to the mocked model), `getFileAccess`,
`getContentSpec`, `resetUUIDs`, `runInWorkspace` (runs the runnable inline with a null monitor),
`closeOpenEditors`, `findProblemMarkers`, `joinAutoBuild`, `moveCypressSpecFiles`, and the media seams.
Tests go through the public `movePersist(...)` entry point (plus the protected scan method for the
reference matrix); no reflection.

Cases (each `@DisplayName` on the method only):
- parameter validation (blank/null each required parameter, unsupported type, case-insensitive type);
- destination errors pass `resolveTargetProject` messages through; no active project;
- source resolution through the **flattened** solution (an item owned by a module is found; verify the
  active solution's own `getEditingSolution().getForm` is not what decides), `solutionName` mismatch;
- scope resolution: not found, found in one module, ambiguous without/with `solutionName`;
- same-module refusal, name clash (form/relation/valuelist/media) and scope target-exists refusal;
- visibility check: UUID handler reference from an invisible module → refused with solution + referrer
  named; reference from a module whose closure contains the destination → allowed; relation by name in
  `dataProviderID` (`rel.col`, `a.rel.col`) and `relationName`; scope `scopes.x.var` dataprovider; the
  source solution itself as referrer; the item's own descendants are not referrers; truncation
  (`... and N more`); **nothing** was moved/saved when refused (verify no `move`/`save`/`runInWorkspace`);
- dirty editor → refused, `runInWorkspace` never called;
- form move: `resetUUIDs` result drives rewrites of handler, custom-type and `ELEMENTS` properties;
  changed modules saved with `(…, true, false)`; moved node saved when its own project unchanged;
  `delete(target)` before `move` of `.frm`, `.js`, `.less`, `.sec`; re-parent calls;
- scope move: exactly one `move(old, new)`, no `resetUUIDs`, no save;
- media move: duplicate + reference rewrite + delete source;
- exception inside the runnable → "failed" message, logged;
- marker diff: a moved marker (same solution-relative path) is not new; a new ERROR is reported;
  INFO ignored; cap at 50; `joinAutoBuild` called before baseline and after the move;
- JSON escaping of names with quotes/backslashes;
- `ServoyDevServer.movePersist` delegates its four arguments (existing `ServoyDevServer*` plain test
  pattern, e.g. `ServoyDevServerArtifactBranchesTest`).

### 5.3 Integration canary (`integrationpde/PersistMoveIntegrationTest`, extends `TestUtilitiesClassCopy`)

Thin, happy-path only; it exists to catch drift between this replica and `MovePersistAction` /
`MoveScopeAction` / the serializer. Setup as `PersistDuplicateIntegrationTest` (`@BeforeAll
deleteProjectsBeforeClass`, `waitForAppServer`, `ensureTestSolutionInWorkspace`, `ensureActiveProject`)
plus two modules created with `devServer.createSolution(<mod>, "ng_module", "false", "false", <parent>)`
(as `CreateArtifactsIntegrationTest`), shaped so `modA` includes `shared`. Use
`waitForWorkspaceBuildJobs`/`pumpEventsUntil`, never `Thread.sleep`. Asserts:
- **form + relation + valuelist move** (`modA` → `shared`): the `.frm`/`.js` (and `.less`) files exist in
  the `shared` project and not in `modA`; another form in `modA` that extends the moved form / uses the
  valuelist / the relation still resolves to it after the move (references rewritten to the new UUIDs,
  checked on the editing flattened solution);
- **scope move**: a form in `modA` whose button `onAction` points at a method of the scope still resolves
  that handler (same UUID) after moving the scope `.js` to `shared`;
- **no new markers**: the result's `newMarkerCount` is 0 and `getCompilationErrors`-style marker check
  on both modules shows no new Servoy errors;
- one refusal canary: moving to a module the referrer does not include returns the "Cannot move" error
  and changes no file.

## 6. Out of scope

- **Approach 2 — extracting a UI-free mover into servoy-eclipse core** (used by `MovePersistAction`,
  `MoveScopeAction` and this tool, giving the Solution Explorer the visibility check too). To be raised as
  a separate servoy-eclipse case; it must ship on every supported branch (`lts_2026`, `release`,
  `master`) before Copilot can drop the replica.
- JavaScript-code references in the visibility check (criterion 3 is persist references only; JS issues
  surface through the marker diff).
- Checking the moved item's **own** dependencies (e.g. a moved form whose relation stays in a module the
  destination does not include) beyond reporting the resulting markers.
- In-memory datasources and table nodes (supported by `MovePersistAction`, not requested).
- Moving several items in one call, and rollback of a partially failed move (the core has none either).
- Changes to the Solution Explorer actions themselves.

## 7. Open questions

| Question | Owner | Status |
|---|---|---|
| Does the serializer already move/handle a form's `.less`/`.sec` when the `.frm` moves? The design moves them only when they still exist at the source; the canary should confirm which happens. | Dev | open |
| Exact property names that hold relation/form/valuelist/media **names** in legacy (non-WebComponent) persists beyond `relationName`/`dataProviderID`; extend the by-name rules if the canary or review finds more. | Dev | open |
| Should new markers make the result an error instead of `ok` + `warning`? Assumed `ok` + `warning` because the move is already applied. | PM / user | decided: ok + warning |
| Refusing on dirty editors deviates from `MovePersistAction` (which discards changes). Assumed acceptable as the safer behaviour for an agent. | PM / user | decided: refuse |
| Allowing an import hook as destination: `resolveTargetProject` accepts it; the visibility check refuses whenever there are referrers. Keep? | PM | decided: keep |
