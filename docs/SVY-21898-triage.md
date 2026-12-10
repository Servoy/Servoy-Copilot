# Triage Report — SVY-21898

**Subject:** createSolution MCP tool adds the default theme, variants and web-app manifest to modules, causing "Duplicate media found" errors

**Verdict:** PROCEED

Note: I did not fetch the Jira issue over the API. This report relies on the summary and user context supplied with the task. The code evidence below is enough to support the verdict.

## Reported problem
When `createSolution` creates a module (`solutionType` `module` or `ng_module`), it adds the default theme to that module. That means `<module>.less`, `solution_properties.less`, `variants.json`, `manifest.json` and the icon. A module is normally attached to a main solution that already has these files. The flattened solution then contains the same media name more than once, which gives "Duplicate media found" errors. The ticket proposes no solution. The user context says to make the tool do what the New Solution wizard does.

## Root-cause assessment
**MCP tool (`ServoyDevServer`, `bundles/com.servoy.eclipse.developer.mcp`).** `createSolution(...)` calls `createSolutionArtifacts(solutionName, type, doAddTheme)`. `doAddTheme` defaults to `true` for every solution type. When it is true, `createSolutionArtifacts` unconditionally adds these media files:
- `<name>.less`
- `solution_properties.less`
- `variants.json`
- `manifest.json`
- the icon

It also sets the style sheet ID. The only thing it checks is `addDefaultTheme`. It never looks at `solutionType`. So the following get theme and manifest media too:
- modules (`module`, `ng_module`)
- `service`
- `pre_import_hook` and `post_import_hook`

Besides the style sheet ID, the tool also uses the one `addDefaultTheme` flag for the web-app manifest and icon. The wizard has two separate options for theme and manifest.

**Wizard (servoy-eclipse, `NewSolutionWizard` and `GenerateSolutionWizardPage`).** `addDefaultThemeIfNeeded` and `addDefaultWAMIfNeeded` are guarded by `configPage.shouldAddDefaultTheme()` and `shouldAddDefaultWAM()`. In `GenerateSolutionWizardPage`:
```java
public boolean shouldAddDefaultTheme() {
    return addDefaultTheme != null ? (addDefaultTheme.booleanValue() && solutionType == SolutionMetaData.NG_CLIENT_ONLY)
        : solutionType == SolutionMetaData.NG_CLIENT_ONLY; }
// shouldAddDefaultWAM() is identical
```
So the wizard adds the theme, variants, `solution_properties.less` and the manifest only when the solution type is `NG_CLIENT_ONLY`, the main NG solution. For every other type, including `NG_MODULE`, `MODULE`, `SERVICE` and the hooks, nothing is added, whatever the checkbox says. The UI mirrors this. The checkboxes are hidden for the module wizard (`isModuleWizard`). In `handleSolutionTypeComboSelected` they are enabled only for `isNGOnlySolution(type)`, and `shouldAdd*` still requires `NG_CLIENT_ONLY`. The checkboxes are enabled for `NG_MODULE` in the UI, but the `shouldAdd*` methods ignore them there.

**Conclusion.** The bug is in this repo. The tool's own code is missing the solution-type guard that the wizard has. It is not a core or wizard issue.

## Ticket premise check
There is no proposed solution in the ticket. The user context ("do what the wizard does") holds up: the wizard guard is the correct, authoritative behaviour. Gating on `NG_CLIENT_ONLY` rather than only on modules also fixes the same duplicate-media risk for `service` and the hook solutions, which are also meant to be attached to a main solution. The tool's own description says "similar to the New Solution wizard", so matching the wizard is consistent with it.

## Approaches considered
1. **Mirror the wizard: add theme, variants and manifest only when `type == NG_CLIENT_ONLY`.**
   - Pros: exactly the wizard behaviour. Small and low risk (one condition in `createSolutionArtifacts`). It also fixes service and hook solutions.
   - Cons: the `addDefaultTheme` parameter is silently ignored for non-main types. The tool description needs updating so agents are not misled.
2. **Only skip the theme for `MODULE` and `NG_MODULE`.**
   - Pros: narrowest change.
   - Cons: diverges from the wizard. Services and hooks still get the duplicate media.
3. **Mirror the wizard and also split the manifest from the theme flag.**
   - Pros: matches the wizard UI, where theme and WAM are separate options.
   - Cons: adds an extra tool parameter that the ticket does not need. Not recommended unless asked.
4. **No code change.**
   - Pros: none for the user. An agent could pass `addDefaultTheme=false` for modules.
   - Cons: the default is wrong and breaks the common module case. This is not acceptable.

## Recommendation
Approach 1. In `ServoyDevServer.createSolutionArtifacts`, apply the theme and manifest block only if `addDefaultTheme && solutionType == SolutionMetaData.NG_CLIENT_ONLY`. A small helper such as `shouldAddDefaultTheme(int type, boolean requested)` would make this unit-testable. Also update the `@Tool` description and the `addDefaultTheme` `@ToolParam` text to say it applies only to the main `ng_client` solution and is ignored for modules, services and hooks.

Tests:
- Prefer a plain-JUnit test of the new guard, either the helper or through the existing `getServoyModel()` seam. Check that an ng_client solution still gets the media and that module, ng_module, service and hook solutions get none.
- Keep the existing happy-path integration test for `createSolution` if there is one. I did not check which `createSolution` tests exist.
- Scope check: `addModuleToSolution`, activation and git init are unaffected.

## Git history findings
- `ServoyDevServer.createSolution` and `createSolutionArtifacts` were added in `a78915a0` (2026-05-28, "SVY-21083 add a mcp tool which creates a new solution"). The theme block was written without the type guard from the start, so this is not a regression.
- The wizard's `addDefaultThemeIfNeeded` dates from `b81b9c8234` (2018-10-10, SVY-12836). The `NG_CLIENT_ONLY` guard lives in `GenerateSolutionWizardPage.shouldAddDefaultTheme()` and `shouldAddDefaultWAM()`, in servoy-eclipse `master`.
- No dependency or target-platform change is involved.
