# SVY-21614 review summary

**Risk: MODERATE.** The code change is contained. The 7-argument contract is kept, output changes are additive, and the new unit tests run in the default build. The main risk is the new stylesheet readiness gate: a solution stylesheet that fails to load now turns a render into a timeout.

**Scope:** Servoy-Copilot master. `b8115f6f` adds the stylesheet readiness wait, `outline-*` longhands and per-element `disabled`/`readonly`. `b7c7d893` adds the optional `targetSelector` and `action` (`focus`/`hover`/`active`) parameters. `420dd26a` (SVY-21619) adds a 474-line integration test with no production change.

**Release-target check: INDETERMINATE** for 2026.12. The release branch that must carry the fix was not verified.

## Findings
1. **Medium: a failed or unloadable solution stylesheet turns a render into a timeout.** Readiness waits until every `link[svy-stylesheet]` has a parsed `.sheet`. A link that fails to load never gets one, so each call waits `timeoutSeconds` (default 15) and returns TIMEOUT. Before this change the same call returned a result with wrong colours. `FormTemplateHttpEndpoint` emits a plain `<link>` with no `onerror` or fallback. Whether Equo Chromium fires `onerror` was not verified. `parseTimeout` may not cap the timeout; not checked.
2. **Medium: approximate hover misses real `:hover` cases.** Hover and active copy matching rule declarations as inline `!important`. Descendant and combinator rules, transitions and JS tooltips are missed. The result is labelled `approximate:true` with a note.
3. **Medium: the scope was reversed.** The Jira scope note of 2026-11-05 moved hover and focus to SVY-21730. b7c7d893 brings them back. The triage doc cites maintainer feedback, which was not found in the Jira comments read.
4. **Low: integration tests use `Assumptions.abort`** for the render prerequisite (`FormLayoutStyledRenderIntegrationTest`, `FormLayoutResponsiveStackingIntegrationTest`, `FormLayoutToolIntegrationTest`). This conflicts with the no-silent-skip rule in AGENTS.md. The author chose it on purpose.
5. **Low: 420dd26a contradicts its own triage.** The SVY-21619 triage says NO_ACTION, but the commit adds a 474-line integration test in `integration.test.projects`, so it runs in the Jenkins Integration stage, not in `mvn clean verify`.

Security: low. Both new inputs go through JSON-encoded literals, `action` is whitelisted, and writes stay in the hidden render page. No injection path found.

## Manual test plan
1. Valid solution stylesheet: expect solution colours and `outline-*` in the appearance map, no timeout.
2. Broken stylesheet (link to a missing file): expect TIMEOUT today. Record elapsed time and error text, and whether `onerror` fires.
3. `targetSelector` on an input with `action: focus`: expect `approximate:false` and real focus.
4. Hover on a button with a direct `:hover` rule: expect `approximate:true`, the note, and the declarations in `appliedProps`.
5. Hover on a button styled by a descendant or combinator `:hover` rule: record what is missed.
6. `action: hover`, then a call with no action on the same form: expect no inherited inline `!important`.
7. Invalid `action` (for example `click`): expect a named error, not a render.
8. The 7-argument call shape used by skilltest `VerificationPlanAgent` (`screenshot=true`): same envelope, additive keys only.
9. `StructuredToolDescriptionTest`: expect pass, with `getFormLayout` listed.

## Open questions
1. Was the reversal of the SVY-21730 scope decided in a Jira comment or a meeting? Who decided?
2. Should a stylesheet that fails to load stop the readiness wait, or time out with the failed href in the error?
3. Is `Assumptions.abort` on the render prerequisite intended, given the no-silent-skip rule?
4. Is the 474-line `FormLayoutResponsiveStackingIntegrationTest` wanted, given the NO_ACTION triage?

## Not verified in this review
- Whether Equo Chromium fires `onerror`, or whether a failed link ever gets `.sheet`.
- Whether `parseTimeout` caps the timeout.
- Whether the CDP `forcePseudoState` is unreachable through `IBrowser` (per the triage spike; Equo API not checked).
- The Jira history for the maintainer-feedback claim, the SVY-21609 attachments, and the assignee field.
- Whether any integration test passes; none were run. Static analysis not run. No build run.

## Reviewed commits
- Servoy-Copilot `b8115f6f`, `b7c7d893`, `420dd26a` (master)