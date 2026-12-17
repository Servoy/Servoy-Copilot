# SVY-21525 review summary

**Risk: LOW.** The commit changes only model-facing description strings in three MCP tools (`listE2ETests`, `testE2E`, `showAndTestE2E`). No runtime code changed. The claim that the runner resolves `.cy.ts` comes from the triage document and servoy-eclipse, not from code read in this review.

**Scope:** master, commit 15f61138 (SVY-21525, MCP E2E tool descriptions now mention both .cy.js and .cy.ts). The commit is an ancestor of origin/master (5d7022d5).

**Release-target check: INDETERMINATE** for 2026.12. The commit is in tags 2026.3.3 and 2026.12_RC1. The RC is not a release, and 2026.3.3 is not a fix version on this issue. The branch that ships 2026.12 was not determined.

## Manual test plan
1. Run listE2ETests with a .cy.ts spec under jenkins-custom/e2e-test-scripts/cypress/e2e/. The spec should be listed.
2. Run testE2E on a form that has only a .cy.ts spec. The spec should be found and run.
3. Run showAndTestE2E on the same form. The spec should be found and the browser should open.
4. Read the three descriptions in an MCP client, direct call and Code Mode. Both extensions should be named.
5. Regression: testE2E on a form with only a .cy.js spec still works.
6. Regression: generateCypressE2ETest, then testE2E on the generated .cy.ts, round trip works.

## Possible improvements / follow-ups
- Run ServoyTestingServerTest and StructuredToolDescriptionTest with the old wording restored, to confirm the five new assertions fail. Not done in this review.
- The triage document cites line numbers from before the change (303, 359, 363, 379, 383). Current lines are 589, 648, 652, 668, 672.
- The separator is "/" in listE2ETests and "or" in the other two tools. Cosmetic.
- The description says the spec is looked up in cypress/e2e/<solutionName>/. The runner also does a recursive walk, which the description does not mention.

## Open questions
1. Does the description's search path match what the runner does when the recursive walk finds a match elsewhere?
2. Is the separator difference intended?
3. Which release branch is intended for Fix Version 2026.12?

## Not verified in this review
- FormSpecRunner.runE2ECypressTests in servoy-eclipse: the resolution order and whether targetForm stays inside cypress/e2e/<solutionName>/. This is pre-existing and outside this commit.
- The five new test assertions, line by line.
- No build, test run or Spotbugs was done.

## Reviewed commits
- Servoy-Copilot 15f61138 (master)