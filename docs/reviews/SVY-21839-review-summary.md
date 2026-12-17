# SVY-21839 review summary

**Risk: ELEVATED.** The check itself is sound. The risk is that callers outside this repo, mainly model-written calls from skills, prompts and Code Mode, send argument names a tool does not declare. Those calls now fail where they used to run with the argument ignored. This is unverified until the skill texts are checked.

**Scope:** Servoy-Copilot master, commit `58ec50cc` ("reject unknown arguments in MCP tool calls"), reached through merge `689f1ed5`. Production: `McpServerFactory.java` (`validateCall`, `validateUnknownParams`, the call handler). Tests: `McpServerFactoryTest.java` (same-package path on master). Docs: triage and spec.

**Release-target check: INDETERMINATE** for 2026.12. The commit is in tags `2026.12_RC1` and `2026.3.3`. An RC is not a release, and the release the fix is meant for is not confirmed.

## Findings
1. **Medium: model-generated calls with undeclared arguments now fail.** Calls from skill examples, prompts or Code Mode that name an argument the tool does not declare get `Error: Unknown parameter(s)...`. The repo's own callers are clean: the skilltest `SolutionSetup` sends only declared arguments. `discoverDbRelations` appears only in the knowledgebase bundle, which AGENTS.md marks as not used. The skill4servoy texts are outside this repo and were not checked.
2. **Medium: Part 2 of the ticket is not in this change.** The ticket asks for `pattern` everywhere, with the old names kept as aliases. The spec defers that to a follow-up. `findFiles({pattern})` now returns an error, not the filtered result. No Jira comment records the owner accepting the deferral.
3. **Low: caller-supplied argument names are echoed into the error text** with no length cap. Same pattern as the existing required-parameter message. Not a bypass: matching is exact.

## Manual test plan
1. `findFiles` with a declared argument only: filtered result, as before.
2. `findFiles` with `pattern`: `isError` true, error names `pattern` and lists the accepted parameters, and the tool does not run.
3. A parameterless tool with `{}`: normal result.
4. A parameterless tool with `{foo: 1}`: error with "(this tool takes no parameters)".
5. A missing required argument plus an extra one: both messages joined with a space.
6. A 10,000-character unknown key: note the echoed text.
7. The skilltest path through `SolutionSetup` (`executeSQL`, `createSolution`, `activateSolution`) still passes.
8. For each skill example, check each argument name against the tool's `@ToolParam` list, including `discoverDbRelations`.
9. From opencode, a prompt that makes the model guess a parameter (for example `pattern` on `findFiles`): expect the error, and a re-call with the right name.
10. Whether opencode, Code Mode or the chat UI add their own keys to `arguments`.

## Open questions
1. Do opencode, its skills or the Angular chat UI send any undeclared key, such as `_meta`? If so, what should happen to those calls?
2. Is Part 2 (renaming and aliasing `pattern`, `fileNamePatterns`, `containingText`) tracked in a follow-up case, and did the ticket owner accept the deferral?
3. Which release is fix version 2026.12 meant for, given the commit is already in `2026.12_RC1` and `2026.3.3`?
4. Should the echoed names be capped and escaped in the error text?

## Not verified in this review
- The skill4servoy texts and opencode's argument construction, both outside this repo.
- Whether `classify` maps the new message to `INVALID_ARGUMENT`, so that `isError` is set.
- Whether the new plainjunit tests pass. No tests or builds were run.
- Whether the optional-parameter scan is clean: parameters with no `@ToolParam`.

## Reviewed commits
- Servoy-Copilot `58ec50cc`, merged as `689f1ed5` (master)