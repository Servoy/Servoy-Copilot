# SVY-21784 review summary

**Risk: HIGH.** The `isError` change in `executeCallTool` turns many returned `Error:` texts into failed calls. Some of them are expected answers that the classifier cannot match, so they fall through to INTERNAL_ERROR. At least one existing consumer, the skilltest `McpToolClient`, throws on `isError`. This needs the author's response before approval.

**Scope:** Servoy-Copilot master: `a83dd055` (pilot, opt-in `structuredJson` on media, form and i18n, reverted on master), `2b7d4452` (the revert on master; the pilot kept on the local branch `SVY-21784-structured-results`, not verified on origin), and `a82a285a` (the full change, 57 files, +1927/-582): `McpServerFactory`, `McpToolResult`, `DiagnosticCode`, 53 structured tools across 10 servers, and `StructuredToolDescriptionTest`. Tags `2026.3.3` and `2026.12_RC1` contain `a82a285a`; the RC is not a release.

**Release-target check: INDETERMINATE** for 2026.12. The commit is in the RC tag, but the release branch that must carry the fix was not determined.

## Findings
1. **High: `isError` changes every returned `Error:` text that classifies as a failure.** `executeCallTool` sets `isError` from the failure set (INTERNAL_ERROR or INVALID_ARGUMENT). `classify` falls through to INTERNAL_ERROR by default. Examples found by hand: `Could not determine the main form...` and `No navigation path found...` become failed calls, and `columnValues JSON is required.` is INVALID_ARGUMENT. Breaks: skilltest setup, Code Mode scripts, and external MCP clients. The full list of affected tools was not enumerated; `ServoyTestingServer` alone has about 40 `Error:` returns.
2. **High: classification reads echoed caller input.** A tool that quotes a caller's pattern in an `Error:` text lets that input steer the code. A pattern containing "already exists" turns an internal error into RESOURCE_ALREADY_EXISTS, which is not a failure, so `isError` stays false. A pattern containing "timed out" sets `retryable`. No privilege impact: the caller controls the input.
3. **Medium: `Error ` without a colon is accepted.** A successful data text starting with "Error handling" gets a `status:"error"` envelope, and `isError` can follow. AGENTS.md documents only `Error:`, so either the branch is dropped or the rule is documented.
4. **Medium: JSON-object text is duplicated as `structuredContent` for any tool.** That is a second, undocumented contract covering tools outside the 53 listed. The amplification is about 2x, with no crash path.
5. **Low: `StructuredToolDescriptionTest` checks one direction only.** A structured tool missing from the list passes the test. The count of 53 was not verified against the code.

Security: low. The diagnostic message is the same redacted text the tool already returns. Redaction of structured git data was confirmed for remote lists only; `gitStatus`, `gitLog` and `gitBranch` were not checked.

## Manual test plan
1. A tool returns `Error: ...` with no known wording: expect `isError=true` and `diagnostic.code=INTERNAL_ERROR`.
2. `servoy-form` or `servoy-media` with a not-found name: expect `isError=false`, `RESOURCE_NOT_FOUND` in `structuredContent`, and unchanged text.
3. `getFileInfo` on a valid file: `structuredContent` holds the record, text byte-identical to the previous build.
4. `searchAndReplace` or `fileSearch` with a pattern containing "already exists", on a search that fails: expect the code not to be RESOURCE_ALREADY_EXISTS (finding 2).
5. A tool whose successful text starts with "Error handling": expect no error envelope (finding 3).
6. Headless skilltest setup against a workspace where a setup tool returns an internal error: check what `McpToolClient` reports, and compare with the build before `a82a285a`.
7. A Code Mode script that calls a tool returning `Error: ...` inside try/catch: record whether the script now gets an exception.
8. opencode chat turn where a tool fails (for example a missing form name): the turn continues, and the chat UI renders the part without crashing.
9. `gitStatus` with changes: `structuredContent` carries the object once; response size about 2x the text.
10. An external `/dev_mcp/**` client: check how it renders `isError=true` on a text that used to succeed.

## Open questions
1. Is it intended that an `Error:` text with no known keyword (for example "Could not determine ...") sets `isError=true`?
2. Should skilltest's `McpToolClient` keep throwing on `isError`, or should setup read the text and continue?
3. Is the `Error ` prefix (no colon) meant as a failure marker? AGENTS.md documents only `Error:`.
4. Should JSON-object text become `structuredContent` only for the listed tools?
5. The issue asks for one server at a time, but this commit covers all of them. Should the issue be updated?

## Not verified in this review
- The full list of tools that now return `isError=true`.
- Whether `SolutionSetup` can hit an internal `Error:` text.
- The opencode consumer's handling of `isError`, and the chat UI's `part-utils.ts`.
- `GitServiceToolsTest` and `WorkspaceServiceLineOffsetTest` assertions.
- Whether the tests pass; no tests or builds were run.
- The remote state of `SVY-21784-structured-results` and whether `a82a285a` is on origin.
- The release branch that must carry the fix.

## Reviewed commits
- Servoy-Copilot `a83dd055`, `2b7d4452`, `a82a285a` (master)