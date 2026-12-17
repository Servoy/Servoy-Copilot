# SVY-21802 review summary

**Risk: ELEVATED.** The Copilot commit depends on a servoy-eclipse commit that is, in the local refs, only on `master`. It may not ship on the 2026.3.3 LTS line. Separately, the scaffold replaces a user's hand-written `tsconfig.json` when it does not mention `cypress`, although the class comment says it never clobbers user edits.

**Scope:** Servoy-Copilot master, commit `97c66d54` (1 file, `ServoyTestingServer.java`, +24/-6). It makes `generateCypressE2ETest` use `resolveE2EFileName`, call `CypressTypeScriptScaffold.ensureTypeScriptSupport`, and run `typeCheckE2E`. The scaffold class is in servoy-eclipse, commit `d27f42b3c7`, which the MCP bundle requires at build time (`[2026.3.3,2027.6.0)`).

**Release-target check: INDETERMINATE.** Copilot `97c66d54` is in tags `2026.12_RC1` and `2026.3.3`, but the 2027.3 line was not checked. In the local servoy-eclipse refs, `d27f42b3c7` is on `master` and `origin/master` only. No release branch was confirmed, and remote branches not fetched locally were not checked.

## Findings
1. **High: the scaffold replaces a user's `tsconfig.json`.** `isTsConfigStale` returns true for any file without the literal `"cypress"`, and `ensureTsConfig` rewrites it. The class Javadoc says it never clobbers user edits, which the code contradicts. A hand-written file with a different `lib`, `paths` or `types` is lost on the next generation.
2. **Medium: the Copilot commit depends on an unconfirmed servoy-eclipse release line.** Without `d27f42b3c7` (or a backport), the MCP bundle fails to compile.
3. **Medium: the `TypeScriptNotFoundError` path may not be closed.** The commit writes `package.json` but does not run `npm install`. Whether `testE2E` runs cleanly on a fresh generation is inferred from the code, not run.
4. **Medium, pre-existing: `outputFileName` has no traversal check.** `e2eDir.resolve(fileName)` accepts `..` and absolute paths, so a caller can write a `.ts` file outside the e2e folder. The new sibling `.cy.js` probe uses the same base. `solutionName` is also unvalidated. This predates the commit and should be a separate follow-up.
5. **Low: `tsc` runs on every generation.** It adds latency and is non-fatal.

## Manual test plan
1. Fresh solution with no `jenkins-custom/e2e-test-scripts`. Run `generateCypressE2ETest` with a target form and no `outputFileName`.
2. `tsconfig.json` exists, lists `cypress` in `types`, and its `include` covers `cypress/**/*.ts` and `cypress/support/**/*.d.ts`.
3. `package.json` is merged: `typescript` 5.9.3, `@types/node` 22.20.7, `cypress` at the `FormSpecRunner` default, and a `typecheck` script.
4. `.gitignore` contains `node_modules/`, and `cypress/support/index.d.ts` exists.
5. Without `npm install`, call `testE2E` or `showAndTestE2E`. Note whether it fails with `TypeScriptNotFoundError`. Then run `npm install` and repeat.
6. Run the spec in Cypress 15.21.2 and in 16.2.0.
7. Check the typecheck output in the tool result, with and without `npm install`.
8. Regression: a hand-written `tsconfig.json` without `cypress` is replaced (the data-loss risk). One that mentions `cypress` is left alone.
9. Regression: `outputFileName="x.cy.js"` output is unchanged apart from the scaffold files.
10. Regression: an existing `package.json` keeps its own `typescript` version.
11. Regression: `generateFormSpec`, `listFormTests` and `runAllFormTests` still use `cy-form/`.
12. Traversal check in a throwaway workspace: `outputFileName="../escape.cy.ts"`. Note where the file lands.

## Open questions
1. Which servoy-eclipse branch carries `d27f42b3c7`, and is it on the 2026.3.3 LTS release line?
2. Is `jenkins-custom/e2e-test-scripts` generated output? If so, the overwrite is intended and the Javadoc should say so. If not, a `tsconfig.json` without `cypress` should be left alone.
3. After a fresh generation, is `npm install` required before `testE2E`, or should the scaffold or the runner install it?
4. Is `.ts` a real requirement? If so, has 5.9.3 been checked against Cypress 15.21.2 as well as 16.2.0?
5. Is a clean-workspace generate-and-run test planned? The ticket asked for one; the commit adds none.

## Not verified in this review
- Release branches of servoy-eclipse beyond the locally fetched refs.
- Whether `CypressTypeScriptScaffold` is exported to the MCP bundle.
- The runner side in `FormSpecRunner`: whether it installs or finds `typescript`.
- TypeScript 5.9.3 against Cypress 15.21.2 or 16.2.0.
- Jenkins behaviour with a new `package.json` in the scripts root.
- No tests or builds were run; no static analysis.

## Reviewed commits
- Servoy-Copilot `97c66d54` (master); servoy-eclipse `d27f42b3c7` (referenced, not reviewed)