# Spec: SVY-21898 — createSolution adds default theme, variants and manifest to modules ("Duplicate media found")

## 1. Goal
Make the `createSolution` MCP tool follow the New Solution wizard: the default theme (`<name>.less`, `solution_properties.less`, `variants.json`, style sheet ID) and the web-app manifest (`manifest.json`, `webapp144.png`) are added only to the main NG solution (`ng_client`, `SolutionMetaData.NG_CLIENT_ONLY`). Modules, `ng_module`, `service` and the import hooks get none of them, so attaching them to a main solution no longer produces `Duplicate media found "manifest.json" | "solution_properties.less" | "variants.json" | "webapp144.png" in <module>` errors.

## 2. Background

### 2.1 Jira issue (read from Jira, in addition to the triage)
- Seen in: an Orchestrator run created module `aiAuthLogin_auth` (solutionType 32) for `aiAuthLogin`. The Problems view showed 4 errors. Three of the files are byte-identical to the parent's. `manifest.json` differs only in the solution name.
- The ticket's expected behaviour matches the wizard: `GenerateSolutionWizardPage.shouldAddDefaultTheme()` / `shouldAddDefaultWAM()` (servoy-eclipse, `com.servoy.eclipse.ui`) require `solutionType == NG_CLIENT_ONLY`. For other types both are skipped and the checkboxes are hidden for modules. `addDefaultTheme=true` must not override this for other types.
- The ticket's proposed fix: add both media sets only for `NG_CLIENT_ONLY`, update the `addDefaultTheme` parameter description, and add a plain-JUnit test (module gets no theme/manifest media and no styleSheetID; ng_client still gets all five).
- Follow-up named in the ticket and outside this case: skill4servoy `greenfield.md` / `styling.spec.md` should describe the module case and call the message an error, not a warning.

### 2.2 Current code
`bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/servers/ServoyDevServer.java`:
- `createSolution(...)` (about line 785) parses `addDefaultTheme` (default `true`) into `doAddTheme`, then calls `createSolutionArtifacts(solutionName, type, doAddTheme)`.
- `createSolutionArtifacts` (about line 899) creates the root object, sets the type and version, and then `if (addDefaultTheme) { ... }` adds the five media files and `setStyleSheetID`. It never looks at `solutionType`. This is the bug.
- The single `addDefaultTheme` flag covers both the theme and the manifest/icon. The wizard has two options, but the approved approach keeps one flag (see section 6).

### 2.3 Git history (from the triage report)
`createSolution`/`createSolutionArtifacts` were added in `a78915a0` (2026-05-28, SVY-21083). The theme block never had a type guard, so this is not a regression. The wizard guard dates from `b81b9c8234` (SVY-12836). No dependency or target-platform change.

## 3. Design

### 3.1 Guard helper
Add to `ServoyDevServer` a small pure static helper:

```java
/** Mirrors GenerateSolutionWizardPage.shouldAddDefaultTheme()/shouldAddDefaultWAM() (SVY-21898). */
static boolean shouldAddDefaultTheme(int solutionType, boolean requested) {
    return requested && solutionType == SolutionMetaData.NG_CLIENT_ONLY;
}
```

- It is package-private and static, with no collaborators, so it needs no seam or mock.
- `createSolutionArtifacts` uses `if (shouldAddDefaultTheme(solutionType, addDefaultTheme))` in place of `if (addDefaultTheme)`. The whole block stays together under this one guard: all three theme files, `manifest.json`, the icon, and `setStyleSheetID`. Do not split the manifest from the theme flag.
- For non-`NG_CLIENT_ONLY` types the method creates the root object, sets type and version, calls `updateRootObject`, and returns. It must not call `refreshServoyProjects()` or touch the editing solution.

### 3.2 Tool text
- `@Tool` description of `createSolution`: change "default theme (.less), web app manifest, and optionally activates the solution" to say the default theme (.less, variants) and web app manifest are added only to a main `ng_client` solution, and that modules, services and hooks get none of them (so attaching a module to a parent does not duplicate media).
- `@ToolParam addDefaultTheme`: "Whether to add the default theme (.less, solution_properties.less, variants.json) and the web app manifest/icon. Only applies when solutionType is 'ng_client'; ignored (nothing added) for 'ng_module', 'module', 'service' and the import hooks, as in the New Solution wizard. Default: true."
- Keep the wording plain. Do not change the parameter name or the type (`String`).

### 3.3 Out of scope behaviour that must stay unchanged
`addModuleToSolution`, the auto-detection of the parent solution, activation, git init, `parseSolutionType` and `getSolutionTypeName` are untouched. An `ng_client` solution with the default `addDefaultTheme` still gets all five media and the style sheet ID.

## 4. Implementation plan
1. In `ServoyDevServer.java` add the package-private static `shouldAddDefaultTheme(int, boolean)` helper (3.1) near `createSolutionArtifacts`.
2. Replace `if (addDefaultTheme)` in `createSolutionArtifacts` with the helper call. Keep a short comment pointing to the wizard methods and SVY-21898.
3. Update the `@Tool` description and the `addDefaultTheme` `@ToolParam` description (3.2).
4. Tests (section 5).
5. Run `eclipse-ide_getCompilationErrors` for the bundle and the test bundle. Fix errors and apply safe quick fixes.
6. AGENTS.md needs no change, because no new test infrastructure is introduced.

## 5. Tests

### 5.1 Plain JUnit (new, headless)
Add a nested group to the existing `tests/com.servoy.eclipse.developer.mcp.tests/src/test/java/com/servoy/eclipse/developer/mcp/plainjunit/servers/ServoyDevServerTest.java` (Jupiter, `@DisplayName` on methods only):
- `shouldAddDefaultTheme_ngClient_requestedTrue_returnsTrue`
- `shouldAddDefaultTheme_ngClient_requestedFalse_returnsFalse`
- A `@ParameterizedTest` (or one test per type) over `MODULE`, `NG_MODULE`, `SERVICE`, `PRE_IMPORT_HOOK`, `POST_IMPORT_HOOK` with `requested=true`, asserting `false`. This is the SVY-21898 regression test.
- One test that composes `parseSolutionType(...)` (already reflected on in this file) with the helper for the strings `"ng_client"`, `null`/blank (default), `"ng_module"`, `"module"`, `"service"`, `"pre_import_hook"`, `"post_import_hook"`, `"unknown"`. This pins the end-to-end mapping: the default and unknown strings fall back to `ng_client`, so they get the theme.

Placement note: `developer.mcp.tests` is a plain bundle (not a fragment). It cannot see package-private members of `com.servoy.eclipse.developer.mcp.servers`, and `ServoyDevServerTest` lives in `...plainjunit.servers`, not the production package. The existing file already reaches the private `parseSolutionType` and `getSolutionTypeName` through a reflective helper. Reuse that helper for the new static method and carry its justification comment (no package access from the plain test bundle, and a public widening just for a test is not allowed). Do not widen the helper to `public`. Do not use reflection to set any `final` field.

Not unit-tested here: `createSolutionArtifacts` creates the repository root through the `ApplicationServerRegistry` static, which has no seam. Do not add a new seam for this case. The guard is covered by the helper tests, and the end-to-end effect by the integration canary below.

### 5.2 Integration test (`integrationpde`)
Existing `CreateSolutionIntegrationTest` (`tests/com.servoy.eclipse.developer.mcp.tests/src/test/java/com/servoy/eclipse/developer/mcp/integrationpde/`):
- `testCreateSolution_module` uses `addDefaultTheme="false"` for the module, so it does not exercise the bug. It, `testCreateSolution_success`, `_andActivate`, `_alreadyExists` and `_serviceType` remain valid and need no change (none of them asserts on media).
- Add one thin canary, `testCreateSolution_moduleWithDefaultTheme_hasNoThemeMedia`: create a parent `ng_client` (theme on), create an `ng_module` with `addDefaultTheme="true"` and `addToSolution=parent`, then assert the module's editing solution has none of `<module>.less`, `solution_properties.less`, `variants.json`, `manifest.json`, `webapp144.png` and no style sheet ID. Check the module's `media/` folder in the workspace (`IProject.getFolder("media")`), or use the module's `ServoyProject.getEditingSolution().getMedia(...)`, whichever the existing helpers in this class make simplest. Clean up both projects in `finally` via `cleanupProject`.
- Add the mirror canary `testCreateSolution_ngClientWithDefaultTheme_hasThemeMedia`: an `ng_client` with `addDefaultTheme="true"` has the five media and a non-empty style sheet ID.
- Run with `eclipse-pde_runJUnitPluginTests`, launcher `PDEIntegrationTestsBaseCopy-lts_2026` (or `-release`, matching the checked-out Servoy branch), `className=CreateSolutionIntegrationTest`.

Do not modify `ServoyDevServerTest` in `integrationpde` (`createSolution` there is only used for the null/blank guard and a module with theme off and a missing parent).

## 6. Acceptance criteria
- [ ] `createSolution` with `solutionType` `module`, `ng_module`, `service`, `pre_import_hook` or `post_import_hook` adds no `<name>.less`, `solution_properties.less`, `variants.json`, `manifest.json`, `webapp144.png` and sets no style sheet ID, whatever `addDefaultTheme` is.
- [ ] `createSolution` with `ng_client` (or the default / unknown type string) and `addDefaultTheme` default or `true` still adds all five media and the style sheet ID. With `addDefaultTheme=false` it adds none.
- [ ] A module created with `addToSolution=<main>` no longer gives "Duplicate media found" problems.
- [ ] The `@Tool` description and the `addDefaultTheme` param text state that the theme and manifest apply only to the main `ng_client` solution and are ignored otherwise.
- [ ] No new tool parameter. The manifest is not split from the theme flag.
- [ ] New plain-JUnit tests for the helper pass. The new integration canaries pass. The existing `CreateSolutionIntegrationTest` tests still pass.
- [ ] Zero compilation errors. No new Spotbugs high-severity issues in the changed code.

## 7. Out of scope
- Splitting the manifest/icon from the theme flag (triage approach 3). Not requested.
- Changing module attach logic, activation, git init or `parseSolutionType`.
- The skill4servoy documentation follow-up (`greenfield.md` / `styling.spec.md`), which the ticket lists as outside this case.
- Any change to the New Solution wizard in servoy-eclipse, or any core or mocking changes.
- Cleaning up existing modules that already contain duplicate media.

## 8. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| The helper is package-private, but the test bundle is a plain bundle, so the test reaches it through the existing reflective helper. Is that acceptable, or should the helper be made visible another way? | Developer / reviewer | open (assumed acceptable, same as the existing `parseSolutionType` tests) |
| Should a request with `addDefaultTheme=true` on a non-ng_client type return a short note in the tool result that it was ignored? | Developer | open (assumed no, the tool description covers it) |
