# Triage Report — SVY-21840

**Subject:** McpConfigWriter writes the MCP servers in the shape the mcp block already uses (V1 or V2)

**Verdict:** PROCEED

## Reported problem

`McpConfigWriter.mergeConfig` always writes the IDE's MCP servers in the opencode V1 shape
(`mcp.<name> = { type, url, headers }`) and only looks for existing servers (by `url`) at that
level. When the `opencode.json` it merges into (in practice the one extracted from the skills zip,
`opencode_servoy.json`) has a V2 `mcp` block (`mcp.servers.<name>`), the writer adds flat V1 entries
next to `mcp.servers`, so the result is a mixed V1/V2 block. The agent pack therefore cannot ship
its `mcp` block in V2 form. It works only because opencode V2 still converts V1 entries.

Ticket type: Task (improvement), no comments, no links, no attachments.

## Root-cause assessment

The behaviour is in this project's code and is exactly as the ticket describes.

- `bundles/com.servoy.eclipse.opencode/src/com/servoy/eclipse/opencode/McpConfigWriter.java`,
  `mergeConfig` (lines 270-297):
  - `if (!root.has("mcp")) root.putObject("mcp")`, then `mcp.set(serverName, server)`: always the
    V1 position, also for a new file or a missing/empty `mcp` block.
  - The duplicate check collects `url` only from the direct children of `mcp`. For a V2 block the only
    direct child is `servers` (no `url`), so servers already shipped under `mcp.servers` are **never
    recognised**, and every Servoy server is added again as a flat V1 entry.
- Single caller: `OpencodeFolderCreatorJob` line 257, merging into `~/.servoy/opencode/opencode.json`
  after `SkillsZipExtractor.extractToConfigDir` has written the zip's `opencode.json` there.
  `ProviderConfigWriter` explicitly leaves the `mcp` block to `McpConfigWriter` (its Javadoc, line 46),
  so no other writer is involved.

How opencode V2 reads the block (upstream `packages/core/src/config/normalize.ts`, `normalizeMcp`,
fetched from the `dev` branch; the pinned `@opencode/cli` is `2.5.1` per
`bundles/com.servoy.eclipse.opencode/opencode/package.json`, the installed package was not found on
disk, so the pinned source itself was not inspected):
- for each key of `mcp`: an "enabled-only" entry is dropped; key `servers` that is **not**
  `isDirectLegacyMcp` (no `type: "local"|"remote"`) is decoded as the native map; key `timeout` that is
  not a legacy server is the V2 default timeouts; **every other key is decoded as a V1 server** and
  migrated (`ConfigMigrateV1.migrateMcp`).
- legacy and native maps are merged with `mergeMaps`: same name and not deep-equal gives a
  `conflict` diagnostic ("retained native value over legacy value").

Consequences of today's code with a V2-shaped shipped block:
1. A mixed block is produced; it loads only thanks to the V1 conversion (the ticket's risk).
2. Because the V2 servers are not seen by the url check, any server that the pack ships under
   `mcp.servers` with the same name is written again as a V1 entry. Unless the two are deep-equal after
   migration (e.g. the shipped one has `timeout`, `oauth: false`, `codemode`, which the IDE entry lacks),
   opencode reports a `conflict` diagnostic, violating the "no diagnostics" acceptance criterion.

Current real configs (structure only):
- `~/.servoy/opencode/opencode.json`: top-level keys already V2-native (`plugins`, `permissions`,
  `agents`, `update`, `snapshots`, ...), but `mcp` is **V1**: 13 direct remote servers
  (`time`, `scratchpad`, `servoy-*`), each `{type, url, headers, timeout}`. This confirms the ticket's
  point that the other top-level keys say nothing about the `mcp` shape.
- repo-root `opencode.json` (user's, uncommitted): `mcp` has only `servers` (V2). It is not touched by
  `McpConfigWriter` but shows V2 shape is in use.

Edge cases the fix must handle (from `normalizeMcp`):
- `mcp` with only `timeout` (V2 defaults object) and no servers: has no V1 server, so treat as V2.
- `mcp` with a V1 server literally named `servers` (has `type`): it is V1, per `isDirectLegacyMcp`.
- A block that already has both `servers` and direct V1 entries (mixed, e.g. produced by today's code):
  needs a defined rule; the ticket's rule makes it V2 (since `mcp.servers` exists). The url check should
  then look in both places so nothing is duplicated.

## Ticket premise check

The premise holds. The proposed rule (decide by the `mcp` block itself, mirroring `normalizeMcp` /
`isDirectLegacyMcp`; default to V2 when there is no or an empty block) matches how opencode V2 parses
the block and is the simplest correct fix. Using other top-level keys to guess the version would be
wrong, as the user's real config proves (V2 top level, V1 `mcp`).

One point the ticket leaves implicit: the url de-duplication should consider servers in **both**
positions (direct and `servers`) whichever shape is chosen for writing, so a mixed file already on disk
does not get a duplicate. "Not added again when the same url already exists in that place" is the
minimum; checking both places is safer and costs nothing.

Note on the existing test `mergeConfig_existingFileWithEmptyMcpBlock_entryAdded` and
`mergeConfig_existingFileWithNoMcpBlock_mcpBlockAddedWithEntry`: they only assert the name occurs in
the text, so they stay green with the new V2 default, but they should be tightened to assert the
position. `mergeConfig_existingFileWithHardcodedPortUrl_urlUpdatedToTemplate` (V1 block) keeps
asserting V1 behaviour.

## Approaches considered

1. **Shape detection in `McpConfigWriter.mergeConfig`, as the ticket proposes** (recommended).
   Small package-private helper (e.g. `isV2McpBlock(ObjectNode mcp)` / a target-node resolver): V2 when
   `mcp.servers` exists and is not a direct legacy server, or when `mcp` has no direct V1 server
   (absent, empty, or only `timeout`); V1 when some direct entry has `type` `local`/`remote`. Write into
   the resolved node; collect existing urls from both positions.
   Pros: local change in one class, plain unit-testable with temp files (existing
   `McpConfigWriterTest` pattern), meets every acceptance criterion, future-proof against V1 conversion
   removal. Cons: needs a defined rule for mixed blocks; the final criterion ("`opencode debug config`
   shows every server, no diagnostics") can only be verified manually / against a real opencode.
2. **Always write V2 and migrate any existing V1 entries into `mcp.servers`.**
   Pros: one canonical output. Cons: rewrites user/pack-owned entries (V1 `timeout` number, `enabled`,
   camelCase `oauth` would have to be migrated by us, duplicating `ConfigMigrateV1`); out of scope and
   riskier; ticket explicitly wants V1 blocks kept V1.
3. **No code change.** Pros: works today because opencode V2 converts V1. Cons: the pack cannot ship a
   V2 `mcp` block without getting duplicated servers and probable `conflict` diagnostics; breaks if
   opencode drops V1 conversion. Not acceptable given the ticket's goal.

## Recommendation

PROCEED with approach 1. Keep it inside `McpConfigWriter` (no change to `OpencodeFolderCreatorJob`,
`ProviderConfigWriter` or the version pin). Unit tests in `tests/com.servoy.eclipse.opencode.tests`
(`McpConfigWriterTest`): V2 block gets servers under `mcp.servers` and nothing direct; V1 block stays V1;
absent / empty / `timeout`-only block gets `mcp.servers`; same url already present (in either position)
is not added again; user entries and `mcp.timeout` preserved. Manual check with `opencode debug config`
for the "no diagnostics" criterion. Alternatives: approach 2 (broader migration), approach 3 (no change).

## Git history findings

- `mergeConfig` lines 270-297: `4a7258ba` (Johan Compagner, 2026-06-02, "refactor McpConfigWriter to use
  Jackson ObjectNode instead of string parsing [ai]") and `d15f9555` (2026-05-29, "moved opencode to
  copilot repo"). The V1-only shape dates from when opencode was V1; no commit records a deliberate
  decision to stay V1 for V2, so the change reverts nothing intentional.
- Later touch `636c52db` (SVY-21284) is test-layout only.
- No prior `docs/SVY-21840*` spec. The opencode pin is `2.5.1` (V2); nothing in the pin history is a
  regression source here, this is a forward-compatibility gap.
