# Triage Report — SVY-21842

**Subject:** Servoy AI - Developer agent activated a module after creation

**Verdict:** PROCEED

## Reported problem

While adding module `demo_module` to the active solution `btn_fixture`, the Developer agent reported that the module was activated in two steps (attachment `build-demo-module-with-form-2026-11-23.md`):

1. "`createSolution` activated `demo_module` automatically."
2. The `createForm` and `createValueList` results landed in `btn_fixture`, not in `demo_module`. The agent then called `setTarget("demo_module")` itself, recreated the artifacts there, and switched back to `btn_fixture` when the user objected.

The user's expectation: a module of the active solution loads with it, so it never needs activating, and the active solution must not change.

The ticket proposes no solution. No comments, no links.

## Root-cause assessment

There are two separate causes, and neither one is "createSolution activates the module".

### 1. `createSolution` does not activate a module, but its result message says it did

`ServoyDevServer.createSolution` (`bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/servers/ServoyDevServer.java`, lines 827-850):

- For `module` / `ng_module` with no `addToSolution`, the parent becomes the active project (`btn_fixture`).
- `addModuleToSolution` adds the module to the parent's `modulesNames`. The transcript confirms this: `btn_fixture/solution_settings.obj` got `modulesNames: "demo_module"`.
- With `activate` defaulting to true it calls `doActivateSolution(parentSolution, true)`, so it activates the **parent**, not the module. When the parent is already active, `doActivateSolution` returns early ("already the active solution", line 266) and nothing changes.
- The result string is still hard-coded to `"Created and activated solution '" + solutionName + "'..."` (line 845), which names the **module**.

The agent believed that message ("createSolution activated demo_module automatically"). The very next step disproves it: `createForm`/`createValueList` operate on `getActiveProject()` (`ServoyArtifactCreationService` lines 82, 261) and their results landed in `btn_fixture`. So `btn_fixture` was still active, and the tool never switched to `demo_module`. The bug in the tool is the **misleading result text**, not an activation.

There is one real side effect. If `addToSolution` names a parent that is **not** the active solution, `doActivateSolution(parent)` **does** switch the active solution to that parent. The New Solution wizard never does this for a module. `NewSolutionWizard.performFinish` (servoy-eclipse `com.servoy.eclipse.ui/.../wizards/NewSolutionWizard.java`, lines 308-369) only adds the module to the active solution's `modulesNames` (`shouldAddAsModule`, lines 845-850). It calls `setActiveProject` only for a non-module solution. So for modules, the tool's `activate` default of true diverges from the wizard.

### 2. The artifact-creation tools can only target the active solution

`createForm`, `createValueList` and `createRelation` ("Creates a new Servoy form in the active solution", lines 1621, 1705, 1785) have no parameter for the target solution or module. They always write into `getActiveProject().getEditingSolution()`. To put a form in a module, the agent's only tool-level option is to make the module the active solution (`setTarget`). That is exactly the step 2 the user objected to. The agent did not misbehave arbitrarily: the tool surface forced the activation. The other way is to write the `.frm`/`.val` files directly, which the skills would have to teach.

### Related divergence from the wizard (same tool, same scenario)

The transcript also shows duplicate `ng_web_packages` (bootstrapcomponents, 12grid, servoyextra, fontawesome) that the agent had to uninstall from the module. `createEclipseProjects` always runs `copyNgPackages` (lines 198-202, `NG_PACKAGES` line 105) for every solution type. The wizard skips web-package import for `MODULE`/`NG_MODULE` (`NewSolutionWizard` line 390). SVY-21898 (commit `3cc2b70`) fixed only the theme/manifest media half of this. The package half is still open and produces the same kind of duplicate errors.

## Ticket premise check

The premise "createSolution activated the module" is **false** as stated. The code activates the parent, which here was already active, so it was a no-op. The agent was misled by the tool's own result text. The *symptom* is real, though: the agent ended up activating the module. That comes from (a) the misleading message and (b) create tools that cannot address a module without activating it. Agent/skill instructions play a part ("never `setTarget` a module; a module loads with its active parent"), but they cannot fully fix it while the tools offer no way to target a module. Also, the agent's "fix" put the artifacts in the module only by switching the active solution, which is the very thing the user forbade.

## Approaches considered

1. **Make `createSolution` behave like the wizard for modules, and report correctly.**
   - For `module`/`ng_module` (and import hooks, like `shouldAddAsModule`), add to the parent and never call `setActiveProject`.
   - The result says "Created module X and added it to Y; active solution unchanged (Y)".
   - Keep `activate` for non-module types only, and document it.
   - Also skip `copyNgPackages` for modules (wizard line 390).
   - Pros: small, local, matches the wizard, removes the false "activated" claim and the duplicate-package errors.
   - Cons: on its own it does not stop the agent from calling `setTarget` to create forms in the module.
2. **Approach 1 plus an optional target-solution parameter on `createForm`/`createValueList`/`createRelation`.**
   - Add something like `solutionName`, validated to be the active solution or one of its modules via the active project's flattened solution (AGENTS.md 1c).
   - The artifact is created in that module's editing solution, with no activation.
   - Pros: removes the root reason the agent activated the module, and the tool descriptions can say "to create in a module, pass solutionName; never activate a module".
   - Cons: larger change. It touches `ServoyArtifactCreationService` (name validation and existence checks per target solution) and needs more tests.
3. **Skill/agent-instruction change only (skills zip, not in this repo).** Tell the agent that modules must never be activated and how to place files in a module.
   - Pros: no code.
   - Cons: the tool still claims "activated", and there is still no tool path to create in a module. This only works around the real defects.
4. **No code change.**
   - Pros: none beyond zero effort.
   - Cons: the misleading message stays, so agents keep believing the module got activated. Modules keep getting duplicate packages. Agents keep having to `setTarget` a module to create forms in it, which violates user expectations. Not acceptable.

## Recommendation

**PROCEED with approach 2** (approach 1's `createSolution` fixes plus a target-solution parameter on the create tools). If scope must stay minimal, do approach 1 in this case and file the target-solution parameter as a follow-up. Without it the agent will keep activating modules to create forms in them, so the reported symptom does not go away.

Also follow up in the skills zip (servoy-developer agent instructions): a module of the active solution needs no activation, and `setTarget` must not be used on a module.

## Git history findings

- `createSolution` came in with SVY-21083 (`a78915a0`, `a01e5351`, 2026-05/06). The "activate parent, but report the module as activated" logic and the `activate=true` default have been there since then. This is not a regression.
- `b682004a` (2026-11-16) only routed model access through the `getServoyModel()` seam. No behaviour change.
- `3cc2b70a` (SVY-21898, 2026-12-10) limited the theme/manifest media to `ng_client` solutions. It did not touch activation, the result message, or the `copyNgPackages` call for modules.
- No target-platform or dependency changes are involved.
