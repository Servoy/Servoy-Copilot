# SVY-21521 review summary

**Risk: MODERATE.** The harness is test-only code and handles secrets and processes carefully. The concern is where it runs. The two tests need npm, network access and the external `opencode/big-pickle` model. If the default build runs them, an agent without npm or network turns that stage red for reasons unrelated to any code change.

**Scope:** Servoy-Copilot master. `80dbcd2e` adds the integration harness: `RealOpencodeServer` (installs the pinned `@opencode/cli` into a cache, starts `opencode serve` on loopback), `ServletCall` (drives `OpencodeChatServlet` through fake request and response objects), and two tests, one with no model and one with a prompt. `5e133711` changes the AGENTS.md Jira section to point at the `servoy-jira` skill and deletes `JIRA.md` (208 lines). The second commit is unrelated to the harness and is bundled under this key.

**Release-target check: INDETERMINATE** for 2026.12. The commits are on `master` and in tags `2026.3.3` and `2026.12_RC1`; the RC is not a release. The change is test-only and has no production effect.

## Findings
1. **Medium: the tests need npm, network and an external model.** At HEAD they sit in `tests/com.servoy.eclipse.opencode.integration.tests/.../integration/`. Which Jenkins stage runs them was not verified; the root pom and the integration pom were not read. If the default build runs them, an offline agent or one without npm fails. The failure message names the missing prerequisite, so it fails loudly.
2. **Medium: the prompt test depends on a free external model and its wording.** It asserts the reply contains "paris". An outage or a wording change fails it without any servlet bug.
3. **Low: a cached opencode binary is accepted after a version-string check only.** Any same-user process that plants a stub printing the version gets it executed. Local only.
4. **Low: `reportsVersion` can hang past its 60 s timeout.** `readAllBytes()` runs before `waitFor`, so a binary that never closes stdout blocks the test.
5. **Low, unverified: a possible registry token in the copied `.npmrc`.** The file was copied into the persistent cache under `%TEMP%`. It was not read.

Security: low. The harness starts opencode on loopback with a random per-run password, a cleared environment (so `GENAI_API_KEY` cannot reach the child), no shell, and a close in `AfterAll`.

## Manual test plan
1. On a machine with Java, npm and network, run `mvn clean verify -Dtycho.localArtifacts=ignore -pl tests/com.servoy.eclipse.opencode.integration.tests -am` after the host bundle is built. The create and list tests should pass.
2. The prompt test should pass, or fail with a message about the model call, not an internal error.
3. The cache under `%TEMP%\servoy-opencode-tests\2.5.1` should hold the pinned version.
4. Confirm `serve.log` contains no key value.
5. On a clean agent with no npm and no `target/node`: expect a loud failure naming npm, not a hang or a skip.
6. Offline with an empty cache: expect a failure naming the missing prerequisite.
7. With npm and network but the model service blocked: create and list pass; the prompt test fails on the model call.
8. Read AGENTS.md after `5e133711`: the Jira section should name the skill and `ATLASSIAN_AUTH_BASIC` without a value.
9. Confirm the case-review pipeline still loads the `servoy-jira` skill for Jira reads.
10. Grep `.opencode/sdd/project-context.md` for `JIRA.md`, and the old `JIRA.md` in history for a literal credential pattern.

## Open questions
1. Should the two tests run in the default Jenkins build, or only in an opt-in job? The existing `integration.test.projects.own.job` mechanism is one option.
2. The issue asked for `@Tag` categorization and Assumptions-based skips. The commit fails loudly instead. Is the no-silent-skip rule meant to supersede that requirement?
3. The commit was verified on opencode 2.2.0, and the pin is now 2.5.1. Has the harness been re-run on 2.5.1?
4. The tests now sit under `com/servoy/eclipse/opencode/integration/` in the integration project, not the `plainjunit` path the commit names. Was that move intended?
5. Should `5e133711` be under its own case key rather than SVY-21521?

## Not verified in this review
- Which Jenkins stage runs the tests at HEAD.
- Whether the tests pass on opencode 2.5.1 or 2.2.0; no tests were run.
- The contents of `opencode/.npmrc`, and the deleted `JIRA.md` history for a literal credential.
- The `servoy-jira` skill content (ADF rules, the In Review gate).
- The live Jira comments on this case.

## Documentation drift
- `.opencode/sdd/project-context.md` lines 271 and 273 still say Jira instructions live in `JIRA.md`, which `5e133711` deleted.
- AGENTS.md lists the tests in the integration project, while the commit names the `plainjunit` path, which no longer exists at HEAD.

## Reviewed commits
- Servoy-Copilot `80dbcd2e`, `5e133711` (master)