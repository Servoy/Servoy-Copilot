# Spec: SVY-21842 — Servoy AI - Developer agent activated a module after creation

## 1. Goal

When the Developer agent creates a module of the active solution and then fills it with forms, valuelists and relations, the active solution must never change. A module of the active solution loads with it, so it never needs activating. Today the MCP tools push the agent the other way. `createSolution` reports a module as "activated", and it really does switch the active solution when the parent it is added to is not the active one. It also copies the default NG web packages into the module, which duplicates them. And `createForm` / `createValueList` / `createRelation` can only write into the active solution, so the only way the agent can put an artifact in a module is to activate that module. This case makes `createSolution` behave like the New Solution wizard for modules, makes its result text truthful, and adds an optional target `solutionName` to the three create tools so an agent can create artifacts in a module without activating anything.

## 2. Background

### 2.1 Jira

- Reported in SVY-21842 (status In Progress, no comments, no links). Attachment `build-demo-module-with-form-2026-11-23.md` is the agent transcript.
- What the agent reported: "`createSolution` activated `demo_module` automatically". It then called `setTarget("demo_module")` itself to recreate files that had landed in `btn_fixture`, and switched back to `btn_fixture` when the user objected.
- The user's constraint, quoted in the ticket: "do NOT activate `demo_module` or switch the active solution. A module of the active solution `btn_fixture` loads with it, so it needs no activation."

### 2.2 Root cause (from the triage report, authoritative)

See `docs/SVY-21842-triage.md`. In short:

1. `ServoyDevServer.createSolution` (`bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/servers/ServoyDevServer.java`, around lines 785-859):
   - For `module`/`ng_module` with no `addToSolution`, the parent defaults to the active project, and the module is added to the parent's `modulesNames`.
   - With `activate` defaulting to `true`, the code calls `doActivateSolution(parent, true)`. When the parent is already active this is a no-op, but the result is still hard-coded to `"Created and activated solution '<module>'..."`. The agent trusted that false claim.
   - When `addToSolution` names a parent that is **not** active, `doActivateSolution(parent)` really does switch the active solution.
   - When the requested project **already exists**, the code calls `doActivateSolution(solutionName)` with `activate` defaulting to true, whatever the type. So re-running `createSolution` for an existing module activates **the module itself**. That is a real activation path, and this spec closes it as well.
2. `createForm` / `createValueList` / `createRelation` (lines about 1621, 1705, 1785) and `ServoyArtifactCreationService.createForm` / `createFormWithFields` / `createRelation` / `createValueList` / `applyEventsToForm` all write into `getActiveProject().getEditingSolution()`. There is no way to target a module.
3. `createEclipseProjects` always runs `copyNgPackages` (line 202, `NG_PACKAGES` line 105: `12grid`, `bootstrapcomponents`, `fontawesome`, `servoyextra`), for every solution type.

### 2.3 Reference behaviour: `NewSolutionWizard` (servoy-eclipse)

`com.servoy.eclipse.ui/src/com/servoy/eclipse/ui/wizards/NewSolutionWizard.java`, verified:

- `shouldAddAsModule(activeEditingSolution)` (lines 845-850) is `activeEditingSolution != null && type ∈ {MODULE, NG_MODULE, PRE_IMPORT_HOOK, POST_IMPORT_HOOK}`.
- `performFinish` (lines 305-378):
  - If `shouldAddAsModule` is true, the wizard appends the new project to the **active** solution's `modulesNames`. It skips duplicates and saves with `activeProject.saveEditingSolutionNodes(..., false)`. It does **not** call `setActiveProject`.
  - Otherwise it calls `servoyModel.setActiveProject(newProject, true)`.
- Web-package import (line 390) is skipped only for `MODULE` and `NG_MODULE`. Import hooks and `service` still get the packages.

### 2.4 Flattened solution / module list (AGENTS.md section 1c)

- Root objects must be resolved against the active project's **editing flattened solution** (`ServoyProject.getEditingFlattenedSolution()`), which includes all modules. Do not use the active solution's own editing solution for this.
- `IDeveloperServoyModel.getModulesOfActiveProject()` (`AbstractServoyModel` line 248) returns the active project, its flattened-solution modules and the active solution's import hooks. That is the set of solutions the user can work with without changing activation. Import hooks are not part of the flattened solution.

### 2.5 Related prior change: do not regress

- SVY-21898 (commit `3cc2b70`) limited the theme/manifest media in `createSolutionArtifacts` to the main `ng_client` type, via `static boolean shouldAddDefaultTheme(int, boolean)`.
- That logic and its tests must stay untouched: `ServoyDevServerTest.DefaultThemeGuard` and `CreateSolutionIntegrationTest.testCreateSolution_moduleWithDefaultTheme_hasNoThemeMedia` / `..._ngClientWithDefaultTheme_hasThemeMedia`.

### 2.6 Git history

- `createSolution` came in with SVY-21083 (`a78915a0`, `a01e5351`). The "activate the parent but report the module as activated" logic and the `activate=true` default date from then, so this is not a regression.
- `b682004a` routed model access through the `getServoyModel()` seam, with no behaviour change. That seam is what the unit tests below use.
- `3cc2b70a` (SVY-21898) did not touch activation, the result message or `copyNgPackages`.

## 3. Design

### 3.1 `createSolution`: module-like types never activate anything

Define two classifications of the parsed `type` (`int` from `parseSolutionType`). Make them private/package-private static helpers next to `shouldAddDefaultTheme`:

- `isModuleLike(type)` is `type ∈ {MODULE, NG_MODULE, PRE_IMPORT_HOOK, POST_IMPORT_HOOK}`. It mirrors `shouldAddAsModule` without the active-solution part, and it decides "add to a parent, never activate".
- `shouldCopyNgPackages(type)` is `type != MODULE && type != NG_MODULE`. It mirrors wizard line 390, so import hooks, `service` and `ng_client` keep getting the packages.

New flow of `createSolution` (the name-required check is unchanged):

1. **Existing project.** If the requested project already exists:
   - **Module-like type requested:** never activate. Return `"Solution '<name>' already exists. Not activated: a module (or import hook) is never activated; it loads with the active solution (<active or (none)>)."`
   - **Non-module type:** behaviour unchanged (activate when `activate` is not false).
   - The type of the existing project is not inspected. The decision is made on the *requested* `solutionType`. This is an open question, see section 7.
2. Create the projects: call `createEclipseProjects(solutionName, type)`, which skips the ng-packages step when `!shouldCopyNgPackages(type)`. Then call `createSolutionArtifacts` (unchanged) and run git init (unchanged).
3. **Module-like type:**
   - **Parent:** `addToSolution` if not blank, otherwise the active project's name. If there is neither, there is no parent.
   - **Adding:** if there is a parent, call `addModuleToSolution(module, parent)` (unchanged, including its warning texts).
   - **Activation:** never call `doActivateSolution` / `setActiveProject`, for any value of `activate`.
     - **Parent is not the active solution:** the parent is still updated, but the active solution is not switched (decision for the "non-active parent" case). The module then only loads once that parent is part of what is active, which the result text says.
     - **Exception, no active solution and no `addToSolution`:** match the wizard (`shouldAddAsModule` is false there, so it calls `setActiveProject`). There is no active solution that could change, so the new module is activated through `doActivateSolution(module, true)`, unless `activate` is `"false"`. Decided at the spec gate (section 7, Q1).
   - **Result header:**
     - **With a parent that was added successfully:**
       - Parent is the active solution: `"Created module '<name>' (type: <typeName>) and added it to solution '<parent>'; active solution unchanged (<active>)."`
       - Parent is not the active solution: `"Created module '<name>' (type: <typeName>) and added it to solution '<parent>', which is not the active solution; active solution unchanged (<active or (none)>). The module loads only when '<parent>' is (part of) the active solution."`
     - **No parent (no active solution, no `addToSolution`):** if activated: `"Created and activated module '<name>' (type: <typeName>); there was no active solution, so it was activated like the New Solution wizard does."`; with `activate=false`: `"Created module '<name>' (type: <typeName>); not added to any solution and not activated (no active solution)."`. This is the only case where a module-like result may say "activated", because it is true.
     - **`addModuleToSolution` returned a warning** (parent not found, editing solution null, save failure): the header is `"Created module '<name>' (type: <typeName>); active solution unchanged (<active or (none)>)."`, followed by the warning line as today.
     - **"already in modules list" message:** treat it as a successful add. The header uses the "added it to" wording and the message line is kept.
   - **Explicit `activate=true` while there is an active solution:** add the detail line `"Note: 'activate' is ignored for modules and import hooks; they are never activated while a solution is active."`
   - Except for the no-active-solution case above, the header must **never** contain the words "activated solution" or "and activated" for a module-like type.
4. **Non-module types** (`ng_client`, `service`): behaviour unchanged. Today `addToSolution` is only documented for modules but is honoured for any type. Keep it honoured, but for non-module types also keep the current activate semantics (activate the parent if one was given, else the new solution). Keep the text `"Created and activated solution ..."` / `"Created solution ... (..., not activated)."`, so the result prefix `"Created solution 'x'"` that `DefaultThemeGuard` relies on stays the same.
   - Correction for accuracy: when a non-module solution is activated, the header must name the solution that was actually activated (`doActivateSolution`'s target). That is the new solution when there is no parent, which is the only case covered by today's tests. Leave that unchanged.

Determine `<active>` with `getServoyModel().getActiveProject()` (project name, or `(none)`). Read it **after** the module was added, so the text reflects the real state.

**`@Tool` / `@ToolParam` text:**

- `activate`: "Whether to activate the new solution after creation. Only applies to 'ng_client' and 'service'. Modules ('module', 'ng_module') and import hooks are never activated when there is an active solution: they are added to the parent solution (addToSolution, default the active solution) and load with it. Only when there is no active solution and no addToSolution is the new module activated (as the New Solution wizard does). Default: true."
- `addToSolution`: "Parent solution to add this module or import hook to (default: the active solution). The active solution is never changed, even if this parent is not the active solution."
- Tool description: replace "and optionally activates the solution" with "and activates a main solution ('ng_client'/'service') unless activate=false. A module or import hook is added to its parent and is never activated, and the active solution does not change (only with no active solution at all is a new module activated, as in the New Solution wizard). Default NG web packages are copied for every type except 'module'/'ng_module'." Keep the SVY-21898 theme sentence.

### 3.2 `createEclipseProjects`: skip NG packages for modules

- Change the signature to `createEclipseProjects(String solutionName, int solutionType)`.
- The `ng_web_packages/` folder is still created for all types: an empty folder is harmless and matches the wizard's project template. Only `copyNgPackages(...)` is skipped when `!shouldCopyNgPackages(solutionType)`.
- Make `copyNgPackages` `protected` (a seam) so a unit test can observe whether it was invoked without touching `com.servoy.eclipse.ui.Activator` state on disk.
- If it turns out to be cleaner, hoist the "folder + packages" step into a `protected void installNgWebPackages(IProject sol, int solutionType, IProgressMonitor)`. Either is fine as long as the decision is test-observable through the public `createSolution`.

### 3.3 Optional `solutionName` target on `createForm` / `createValueList` / `createRelation`

**MCP tool signatures (`ServoyDevServer`):** add one optional `@ToolParam` as the **last** parameter of each tool:

```java
@ToolParam(name = "solutionName", description = "Solution to create the <form|valuelist|relation> in: the active solution (default) or one of its modules. "
    + "Use this to create in a module; never activate a module (setTarget/activateSolution) for this. Does not change the active solution.", required = false) String solutionName
```

Tool descriptions change from "Creates a new Servoy X in the active solution." to "Creates a new Servoy X in the active solution, or (with solutionName) in one of its modules, without changing the active solution."

**Target resolution.** Add one helper in `ServoyArtifactCreationService` (public, since the server and the tests use it; the service is already public API in the bundle):

```java
public ServoyProject resolveTargetProject(String solutionName) throws RepositoryException
```

- No active project: throw `RepositoryException("No active Servoy solution project found")`, the existing message.
- `solutionName` null/blank: return the active project. Behaviour is unchanged.
- Otherwise find the entry of `getServoyModel().getModulesOfActiveProject()` whose `getProject().getName()` equals `solutionName.trim()` (exact match, the same as Servoy project names). This set is the active solution plus its flattened modules plus its import hooks, i.e. what the user can edit without changing activation (section 2.4).
- Found, but `getEditingSolution()` is null: `RepositoryException("Cannot get editing solution for '<name>'")`.
- Not found and `getServoyModel().getServoyProject(name) != null`: `RepositoryException("Solution '<name>' is not the active solution or one of its modules (active solution: '<active>'). Add it as a module of '<active>' first; do not activate it.")`.
- Not found at all: `RepositoryException("Solution '<name>' not found in the workspace.")`.
- The server tool methods already turn exceptions into `"Error: " + e.getMessage()`.

**Creation in the target.** In `createForm`, `createFormWithFields`, `createRelation`, `createValueList` and `applyEventsToForm`:

- Replace `servoyModel.getActiveProject()` with `resolveTargetProject(solutionName)`.
- Use the target's `getEditingSolution()` for `createNewForm` / `createNewRelation` / `createNewValueList`.
- Save through the **target** project: `target.saveEditingSolutionNodes(...)`.
- Nothing calls `setActiveProject`.
- Add the new `solutionName` as the last parameter. Keep the current signatures as thin overloads delegating with `null`, so existing callers/tests that don't care keep compiling. The server always calls the new overloads.

**`applyEventsToForm`.**
- Resolves the form via the active project's editing flattened solution (it already does, so module forms are found).
- Must save via the project that **owns** the form: the target passed in. When `solutionName` is null, resolve the owner by matching `form.getSolution().getName()` against `getModulesOfActiveProject()`, falling back to the active project.
- Today it saves through the active project, which would be wrong for a module form.
- The server's `createForm` passes `solutionName` through to `applyEventsToForm`.

**Name uniqueness / existence (consistent with Servoy).** Servoy requires root-object names to be unique across the flattened solution, so a form in a module may not clash with a form in the parent or in a sibling module.

- **Primary check:** `fs = activeProject.getEditingFlattenedSolution()`, then `fs.getForm(name)` / `fs.getRelation(name)` / `fs.getValueList(name)`.
- **Secondary check, for import-hook targets** (not part of the flattened solution): the target's own `getEditingSolution().getX(name)`.
- This replaces today's `project.getEditingSolution().getX(name)` checks, both in the service (`createForm`, `createFormWithFields`) and in the server pre-checks (`createRelation`, `createValueList`).
- **Messages** (name the solution that owns the clash, via `existing.getRootObject()`/`getSolution()` name, e.g. `'btn_fixture'`):
  - Form: `"Form '<name>' already exists in solution '<owner>'."`. Keep the prefix `"Form '<name>' already exists"`, because `ServoyDevServer.createForm` uses that prefix to skip event wiring.
  - Relation / valuelist (server pre-check): `"Error: Relation '<name>' already exists in solution '<owner>'."` and `"Error: ValueList '<name>' already exists in solution '<owner>'."`.
- **Behaviour change, intentional, also with no `solutionName`:** a name that clashes with an object in a module of the active solution is now reported as "already exists" instead of creating a duplicate that Servoy would mark as an error.
- **Order:** the server pre-check for relation/valuelist must resolve the target first, so that an invalid `solutionName` gives the target error before any name check or relation auto-detection.

**Results** for a creation in a target that is not the active solution: append `" in solution '<target>'"` to the success line (e.g. `"Form 'f' created successfully in solution 'demo_module' (css, 640x480)"`, `"ValueList 'v' created successfully in solution 'demo_module' (type: custom)"`), so the agent can see where the artifact landed. When the target is the active solution, keep the existing text unchanged, so existing assertions keep passing.

**Not in scope of resolution:** `extendsForm` stays resolved against the active flattened solution (unchanged). Whether a module form may extend a parent-solution form is Servoy's own validation concern.

### 3.4 Testability seams

- `ServoyDevServer.getServoyModel()` and `ServoyArtifactCreationService.getServoyModel()` already exist.
- `ServoyDevServer.artifactService` is a `private final` field that `ServoyDevServerArtifactBranchesTest` swaps by reflection. That violates the "never set final fields by reflection" rule and must not be copied.
  - New server-level tests that need a mocked artifact service: add a `protected ServoyArtifactCreationService getArtifactService()` seam and route the tool bodies through it (behaviour-preserving).
  - Migrating the existing reflective tests to that seam is welcome but optional.
- `copyNgPackages` becomes `protected` (section 3.2).

## 4. Implementation plan

1. **`ServoyDevServer`: helpers.** Add `isModuleLike(int)` and `shouldCopyNgPackages(int)` static helpers next to `shouldAddDefaultTheme`, with Javadoc referencing `NewSolutionWizard.shouldAddAsModule` and wizard line 390.
2. **`ServoyDevServer`: NG packages.** Change `createEclipseProjects(String)` to `createEclipseProjects(String, int)`. Skip `copyNgPackages` for `MODULE`/`NG_MODULE`. Make `copyNgPackages` `protected`.
3. **`ServoyDevServer.createSolution`: flow.** Rewrite the activation/result part as in section 3.1:
   - the existing-project branch (no activation for module-like types);
   - module-like types: add to the parent, never activate, the new result texts and the `activate` note;
   - non-module types unchanged.
   - Update the `@Tool` description and the `activate` / `addToSolution` `@ToolParam` descriptions.
4. **`ServoyArtifactCreationService`: target resolution.** Add `resolveTargetProject(String)`. Add a trailing `String solutionName` parameter to `createForm`, `createFormWithFields`, `createRelation`, `createValueList` and `applyEventsToForm`, keeping the old signatures as delegating overloads.
5. **`ServoyArtifactCreationService`: creation.** Create in and save via the target project. Switch the existence checks to the flattened solution (plus the target's own solution) with the owner-naming messages. Add `" in solution '<target>'"` to the success text when the target is not the active solution.
6. **`ServoyDevServer` tools.** Add the `solutionName` `@ToolParam` (last) to `createForm`, `createRelation` and `createValueList`, and pass it through:
   - `createForm` passes it to `createFormWithFields` / `createForm` / `applyEventsToForm`.
   - `createRelation` / `createValueList` resolve the target first (via `artifactService.resolveTargetProject`) and run the flattened duplicate pre-check.
   - Update the tool descriptions.
   - Add the `protected getArtifactService()` seam.
7. **Existing callers.** Update every Java caller of the changed tool signatures to the new arity: `ServoyDevServerArtifactBranchesTest` (`createForm` with 8 args, `verify(svc).createForm(...)` / `createRelation` / `createValueList` / `createFormWithFields` expectations), `CreateArtifactsIntegrationTest`, and any other test or production caller found with `findReferences`.
8. **Verification.** Run `getCompilationErrors` after each edit (Code Mode, same script) until clean. Check SpotBugs for new high-severity issues.
9. **Unit tests** (plain JUnit + Mockito, through the **public** tool/service methods, model mocked via the `getServoyModel()` seam, `mockStatic` for `ResourcesPlugin`, `ApplicationServerRegistry` and `com.servoy.eclipse.ui.Activator` where needed, no reflection on final fields):
   - In `tests/com.servoy.eclipse.developer.mcp.tests/.../plainjunit/servers/ServoyDevServerTest.java`, add a new `@Nested class ModuleActivation` reusing the `DefaultThemeGuard` mocking recipe. For the ng-packages cases, make the mocked `IWorkspace.run(...)` execute the runnable via `doAnswer`, stub `IProject.getFolder/getFile` with mocks, and observe `copyNgPackages` through a test subclass override.
     - `ng_module`/`module`/`pre_import_hook`/`post_import_hook` with an active parent and `activate` null/`"true"`/`"false"`: `model.setActiveProject(...)` is never called; the parent's `setModulesNames` is updated; the result starts with `"Created module '"`, contains `"active solution unchanged ("` and does not contain `"activated solution"`.
     - `activate="true"` for a module adds the "ignored" note.
     - `addToSolution` naming a non-active existing parent: the parent's modules are updated, `setActiveProject` is never called, and the result says the parent is not the active solution.
     - No active project and no `addToSolution`: with `activate` null/`"true"` the module is activated (`setActiveProject` called with the module, result "Created and activated module"); with `activate="false"` the result is "not added to any solution and not activated", and `setActiveProject` is never called.
     - Parent not found: the warning line is present and there is no activation.
     - Existing project + module-like type: no `setActiveProject`, and the result contains "Not activated".
     - Existing project + `ng_client` + `activate` default: `setActiveProject` is called (regression guard of the unchanged path).
     - `copyNgPackages` is not invoked for `module`/`ng_module`, and is invoked for `ng_client`, `service`, `pre_import_hook`, `post_import_hook`.
     - The `DefaultThemeGuard` tests stay green unchanged.
   - In `.../plainjunit/services/ServoyArtifactCreationServiceModelTest.java` (service via the `getServoyModel()` seam):
     - `resolveTargetProject`: null/blank gives the active project; a module name (in a mocked `getModulesOfActiveProject()`) gives that module project; an existing non-module workspace solution gives the "not the active solution or one of its modules" error; an unknown name gives "not found in the workspace"; no active project gives the existing error; a module with null editing solution gives an error.
     - `createForm` / `createFormWithFields` / `createRelation` / `createValueList` with `solutionName` = module:
       - `createNewX` is called on the **module's** editing solution and never on the active one;
       - `saveEditingSolutionNodes` is called on the module project;
       - `setActiveProject` is never called;
       - the success text contains `"in solution 'mod'"`.
     - Duplicate detection via the flattened solution: a name existing in a sibling module (mocked `fs.getForm(name)` returning a form whose solution is `other_mod`) gives `"Form 'n' already exists in solution 'other_mod'."`, and nothing is created. The same for an import-hook target's own solution.
     - `applyEventsToForm` for a module form saves via the module project.
   - In `.../plainjunit/servers/ServoyDevServerArtifactBranchesTest.java` (or a new same-package test class using the `getArtifactService()` seam):
     - the server passes `solutionName` through to the service for all three tools;
     - an invalid `solutionName` on `createRelation` / `createValueList` returns `"Error: ..."` before the duplicate check or auto-detect;
     - relation/valuelist duplicate pre-checks use the flattened solution and the owner name;
     - the `createForm` "already exists" prefix still suppresses event wiring.
10. **Integration canaries** (thin, in the existing classes, run with `eclipse-pde_runJUnitPluginTests`, launcher `PDEIntegrationTestsBaseCopy-<branch>`):
    - `tests/.../integrationpde/CreateSolutionIntegrationTest.java`: extend `testCreateSolution_module` (or add `testCreateSolution_module_doesNotChangeActiveSolution`). Activate the parent, create an `ng_module` with `activate` **null** (the default) and no `addToSolution`, then assert:
      - the active project is still the parent;
      - the parent's `modulesNames` contains the module;
      - the result does not contain "activated solution";
      - the module's `ng_web_packages` folder contains none of the `NG_PACKAGES` files.
      - Optionally add one non-active-parent case: create parent B (not activated) and a module with `addToSolution=B`; the active solution stays A.
    - `tests/.../integrationpde/CreateArtifactsIntegrationTest.java`: add one canary. With an active solution that has a freshly created module (via `createSolution`), call `createForm(name, ..., solutionName=<module>)` and `createValueList(..., solutionName=<module>)`, then assert:
      - the `.frm` / `.val` files exist under the **module** project;
      - the active project is unchanged;
      - `getEditingFlattenedSolution().getForm(name)` resolves the form.
      - This also proves that the flattened solution / `getModulesOfActiveProject()` picks up a module that was just added (see section 7).
11. **AGENTS.md / project-context.** No test-catalogue change is required. Only update if a new test class is created.

## 5. Acceptance criteria

- [ ] **No activation for module-like types.** `createSolution` with type `module`, `ng_module`, `pre_import_hook` or `post_import_hook` never calls `setActiveProject`, for any `activate` value, when there is an active solution (whether the parent is the active solution, another existing solution, or missing). Only when there is no active solution and no `addToSolution` is the new module activated (unless `activate=false`), as the wizard does.
- [ ] **Truthful result text.** For module-like types the result never says the module (or anything) was activated. It names the parent it was added to and the unchanged active solution, e.g. `Created module 'demo_module' (type: ng_module) and added it to solution 'btn_fixture'; active solution unchanged (btn_fixture).`
- [ ] **Non-active parent.** With `addToSolution` naming a non-active solution, the module is added to that parent's `modulesNames` and the active solution does not change. The result says the parent is not the active solution.
- [ ] **Existing module.** `createSolution` for an already existing project with a module-like requested type does not activate it.
- [ ] **Main solutions unchanged.** `ng_client`/`service` creation/activation behaviour and the `"Created solution '...'"` / `"Created and activated solution '...'"` texts are unchanged.
- [ ] **NG packages.** `copyNgPackages` is skipped for `module` and `ng_module`, and still runs for `ng_client`, `service`, `pre_import_hook` and `post_import_hook` (matches wizard line 390).
- [ ] **SVY-21898 not regressed.** Theme/manifest behaviour is unchanged (`DefaultThemeGuard` and the two theme integration tests stay green).
- [ ] **`solutionName` on the create tools.** `createForm`, `createValueList` and `createRelation` accept an optional `solutionName`:
  - absent: create in the active solution (unchanged);
  - the active solution or one of its modules/import hooks: create and save in that solution's editing solution without changing activation;
  - anything else: a clear `Error:` naming the problem and advising to add it as a module instead of activating it.
- [ ] **Uniqueness across the flattened solution.** Name uniqueness is checked against the active project's editing flattened solution (plus the target's own solution for import hooks). A clash anywhere in the active solution or its modules returns "already exists in solution '<owner>'" and creates nothing.
- [ ] **Module forms and events.** Events wired by `createForm` on a module form are saved via the module project.
- [ ] **Tool descriptions.** They state: to create in a module pass `solutionName`; never activate a module; modules are never activated by `createSolution`.
- [ ] **Unit tests.** New plain-JUnit tests (section 4 step 9) pass, there is no reflection on final fields in new tests, and existing plain-JUnit tests pass after the arity updates.
- [ ] **Integration canaries.** They pass in `CreateSolutionIntegrationTest` and `CreateArtifactsIntegrationTest`.
- [ ] **Build hygiene.** Zero compilation errors, and no new high-severity SpotBugs issues.

## 6. Out of scope

- **Skills zip / agent instructions** (servoy-developer instructions shipped in `SERVOY_SKILLS_ZIP`, not in this repo): "a module of the active solution needs no activation; never `setTarget`/activate a module; to create artifacts in a module pass `solutionName`". This is a follow-up in the skills repo.
- Other tools that implicitly target the active solution (e.g. `createMethod`, media, scopes/globals, menus, security). They can get the same `solutionName` treatment in a follow-up case if needed.
- Changing `setTarget` / `activateSolution` to refuse modules.
- Validating whether a module form may extend a form of its parent (`extendsForm`). That is Servoy's own validation.
- Migrating the existing reflective `artifactService` swap in `ServoyDevServerArtifactBranchesTest` to the new seam (optional, welcome).

## 7. Open questions

| Question | Owner | Status |
|----------|-------|--------|
| When there is no active solution and no `addToSolution`, the wizard would **activate** the new module (`shouldAddAsModule` false, so `setActiveProject`). Activate it as well, or never activate a module? | Reviewer / product | decided: match the wizard, activate it (unless activate=false) |
| Existing-project branch: decide on the *requested* `solutionType` (spec) or inspect the existing project's real solution type? The spec uses the requested type, which is simple and safe. Inspecting the real type would also stop an `ng_client` request from activating an existing module. | Reviewer | decided: requested type |
| After `addModuleToSolution` saves the parent's `modulesNames`, does `getModulesOfActiveProject()` / the editing flattened solution include the new module immediately (same tool session), or only after the model reloads the flattened solution? The `CreateArtifactsIntegrationTest` canary verifies this. If it lags, the implementer may call `model.refreshServoyProjects()` (or the model's flattened-solution refresh) before resolving the target. | Coding agent | open (verify in canary) |
| Should import-hook targets be allowed for `solutionName` (spec: yes, they are in `getModulesOfActiveProject()` and editable without activation), or limited to flattened-solution modules only? | Reviewer | decided: allowed |
