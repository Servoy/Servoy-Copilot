# SVY-21517 review summary

**Risk: MODERATE.** No high findings. The main item is a cross-repository dependency: the new FormSpecModel type and the "Form not found" message come from servoy-eclipse (com.servoy.eclipse.cypress), and this repo's integration test expects that message. Do not ship this change without the matching servoy-eclipse change on the same branch.

**Scope:** master, commits 50750928 and 3012b45c (SVY-21517, MCP generateFormSpec behaviour tests).

**Release-target check: INDETERMINATE** for 2026.12 and 2026.3.3 LTS. Tag 2026.3.3 and 2026.12_RC1 contain both commits, but Jira says both versions are unreleased, and no release branch for either is visible on origin. Confirm the intended release line.

## Manual test plan
1. Solution form with a button whose onAction sets elements.lbl.visible = false: generateFormSpec should give a click and an assertion that the label is hidden.
2. Branching handler: the output should carry a BRANCHING comment, not assert only one branch.
3. Handler calling a scope function (globals.doWork()): an OFF-FORM comment, no assertion.
4. addStyleClass("hot") with a legacy bgcolor: assert the class, do not scaffold bgcolor.
5. generateFormSpec with an unknown form: "Error: Form not found: <name>" (needs the matching servoy-eclipse build).
6. showFormInBrowser / testForm on a form with a handler: the spec written should match generateFormSpec.
7. Regression: getFormInteractiveElements on a form with many handlers, before and after (time and JSON).
8. Regression: generateFormSpec on a form with an unresolved handler: legacy fallback, no stack trace in the tool result.

## Possible improvements / follow-ups
- Measure the cost of getDeclaration() on the element-listing path (FormInteractiveElementsService.resolveHandler). Consider loading it only when a model is built.
- Second opinion: HandlerEffectRecognizer.collapse does not replace U+2028 and U+2029. If the generator writes off-form text into // comments, these could end the comment early. A cheap guard is to replace them.
- Confirm in servoy-eclipse that names and off-form text are escaped before they are written into .spec.cy.js.
- The commits use the old plainjunit/integrationpde test packages. Since SVY-21819 the integration test lives in tests/com.servoy.eclipse.developer.mcp.integration.tests; the 3012b45c one-line change may need to be re-applied there (it already reads "Error: Form not found: " at that location).

## Open questions for the author
1. Is the narrower scope intended? The issue asks for off-form effects to be stubbed and asserted, one case per branch, and component events (onColumnDataChange, onCellClick). The commits comment off-form calls and flag branches only.
2. Which servoy-eclipse commit provides FormSpecModel and the Form not found message, and on which branches?
3. Was the 3012b45c change carried into the new integration test location?
4. Is tag 2026.3.3 a release, and which release is this meant for?

## Reviewed commits
- Servoy-Copilot 50750928, 3012b45c (master)

Not verified in this review: the cost of getDeclaration() in servoy-eclipse, the servoy-eclipse message text, and McpServerFactory.classify for the new not-found text. No build or test run was done.
