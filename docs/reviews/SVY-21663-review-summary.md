# SVY-21663 review summary

**Risk: MODERATE.** Nothing in the code is broken. Two points need a decision: the scope narrowing, and a build dependency on a servoy-eclipse method that is not confirmed merged.

**Scope:** Servoy-Copilot master, commits `54f166fc` (add `listFormTests` and `runAllFormTests`), `70f13cfb` (scope to the active solution and its modules), `7d6c826b` (tests for the scope). Production file: `bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/servers/ServoyTestingServer.java`. Companion change (not in scope): `CypressTestDiscoveryService.discoverFormTests` in servoy-eclipse.

**Release-target check: INDETERMINATE.** 2026.12: the commits are in tag `2026.12_RC1`, which is not a release, and no live release branch was confirmed to carry the fix. 2026.3.3 LTS: the commits are in tag `2026.3.3`, but whether that tag is a shipped release was not checked.

## Findings
1. **Medium: scope narrowing differs from the ticket.** The ticket asks for every form test and nothing else. The commits list and run only the active solution's specs and its modules'. Specs of other solutions in the shared `cy-form/` folder are no longer visible. The reporter's case works only when the solution is active or is a module of the active one. Needs the ticket owner's acceptance, or an updated ticket.
2. **Medium: build depends on an unconfirmed servoy-eclipse method.** Without `CypressTestDiscoveryService.discoverFormTests`, the bundle does not compile. Confirm which servoy-eclipse branch carries it before merging forward.
3. **Medium: `runAllFormTests` has no visible time or count bound.** The loop runs every in-scope spec in sequence. The triage notes the 5-minute MCP timeout is shorter than a 13-form run. The runner's own timeout (`FormSpecRunner.runFormCypressTests`) was not found in this pass.
4. **Low: specs without a solution prefix are always in scope.** Documented in the Javadoc and pinned by a test, so probably deliberate. Confirm whether `generateFormSpec` can produce such names.

## Manual test plan
1. With the solution that owns the `cy-form/` specs active and the NG client running, `listFormTests` should list its six specs with `specFile` values.
2. `runAllFormTests` should give one result per spec, with no "none found".
3. A module of the active solution: its `<module>.<form>` specs should be listed.
4. A second solution active, whose specs are not in the folder: the "specs exist but none for the active solution" message should name the count elsewhere.
5. No active solution: the "activate one" message.
6. `cypress/cy-form/` missing: the empty-folder message, unchanged.
7. NG client stopped: `runAllFormTests` returns "NG client not running" without running anything.
8. `testForm` and `showAndTest` on one form: unchanged.
9. `listE2ETests`: still only `cypress/e2e/`.
10. About 13 in-scope specs under `runAllFormTests`: record the wall-clock time against the MCP timeout.
11. `listFormTests` returns structured content (`directory`, `tests`) in a client that reads it.

## Open questions
1. Was the active-solution scope agreed with the ticket owner, and should the ticket text change?
2. Which servoy-eclipse branch carries `discoverFormTests`, and is it merged there?
3. Is the unprefixed-spec rule intended, and can `generateFormSpec` produce unprefixed names?
4. What bounds `runAllFormTests` in the runner, and how long does a 13-spec run take?
5. Do the manual results in `docs/SVY-21663-list-run-form-tests.spec.md` section 8 cover scenarios 1 to 4?

## Not verified in this review
- The servoy-eclipse branch and commit carrying `discoverFormTests`.
- The release state of tags `2026.12_RC1` and `2026.3.3`.
- The runner's timeout or count bound.
- No unit or integration tests were run; static analysis was not run.

## Reviewed commits
- Servoy-Copilot `54f166fc`, `70f13cfb`, `7d6c826b` (master)