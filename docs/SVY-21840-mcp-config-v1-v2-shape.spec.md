# Spec: SVY-21840 — McpConfigWriter writes the MCP servers in the shape the mcp block already uses (V1 or V2)

## 1. Goal
`McpConfigWriter.mergeConfig` must add the IDE's MCP servers to `opencode.json` in the shape the
file's `mcp` block already uses: under `mcp.servers.<name>` (opencode V2) when the block is V2 or
absent/empty, and directly under `mcp.<name>` (opencode V1) only when the block already holds V1
servers. Existing servers (by `url`) must be recognised in both positions so nothing is duplicated.
This lets the agent pack (`opencode_servoy.json`) ship a V2 `mcp` block without Servoy Developer
turning it into a mixed V1/V2 block, and keeps the IDE servers loading if opencode ever drops its V1
conversion.

## 2. Background

### 2.1 Current behaviour (from the triage report, confirmed by reading the code)
`bundles/com.servoy.eclipse.opencode/src/com/servoy/eclipse/opencode/McpConfigWriter.java`,
`mergeConfig` (lines 270-297):
- `if (!root.has("mcp")) root.putObject("mcp")`, then `mcp.set(serverName, server)`: always the V1
  position, also for a new file or an empty/absent block.
- `existingUrls` is collected only from the direct children of `mcp`. In a V2 block the only direct
  child is `servers` (no `url`), so servers shipped under `mcp.servers` are never recognised and each
  Servoy server is added again as a flat V1 entry.
- A contributed server whose name already exists with a different url (e.g. the old hard-coded port
  `http://localhost:8085/...`) is replaced by name through `mcp.set(...)`; that is the "hardcoded-port
  url update" covered by `mergeConfig_existingFileWithHardcodedPortUrl_urlUpdatedToTemplate`.

Single caller: `OpencodeFolderCreatorJob` (line 257), merging into `~/.servoy/opencode/opencode.json`
after `SkillsZipExtractor` extracted the zip's config. `ProviderConfigWriter` leaves `mcp` alone.

### 2.2 How opencode V2 reads the `mcp` block
Upstream `anomalyco/opencode`, branch `dev`, `packages/core/src/config/normalize.ts`, `normalizeMcp`
(fetched for this spec; the pinned `@opencode/cli` is `2.5.1`, its installed source was not available
on disk, so `dev` is the reference):
- each key of `mcp`: an "enabled-only" entry (no `type`, boolean `enabled`) is dropped with an
  `unsupported` diagnostic;
- key `servers` that is not `isDirectLegacyMcp` is decoded as the native map (`ConfigMCP.Server`);
- key `timeout` that is not a legacy server is the V2 default-timeouts object;
- every other key is decoded as a V1 server (`ConfigMCPV1.Info`) and migrated with
  `ConfigMigrateV1.migrateMcp`;
- legacy and native maps are merged by `mergeMaps(legacyServers, nativeServers, ["mcp","servers"], ...)`:
  the same name with a value that is not deep-equal gives a `conflict` diagnostic ("retained native
  value over legacy value").
- `isDirectLegacyMcp(value) = isRecord(value) && (value.type === "local" || value.type === "remote")`.

### 2.3 Shape of one server entry in V1 vs V2 (settled with evidence)
**V2 entry** — `packages/schema/src/mcp.ts` (`dev`), `Mcp.RemoteConfig`, used as
`mcp.servers.<name>` via `ConfigMCP.Info { timeout?, servers?: Record<string, Mcp.ServerConfig> }`
(`packages/schema/src/config/mcp.ts`); `ServerConfig` is a union tagged on `type`:

| field | V2 `RemoteConfig` |
|---|---|
| `type` | literal `"remote"` (local servers: `"local"`) |
| `url` | string, required |
| `headers` | `Record<string,string>`, optional |
| `oauth` | `OAuthConfig` (snake_case keys) or `false`, optional |
| `identity`, `disabled`, `codemode`, `protocol`, `pool` | optional |
| `timeout` | optional **object** `{ startup?, catalog?, execution? }` (ms), not a number |

**V1 → V2 migration** — `packages/core/src/v1/config/migrate.ts`, `migrateMcp`: for a remote server
it copies `type`, `url`, `headers` unchanged, maps `enabled` → `disabled = !enabled`, camelCase
`oauth` keys → snake_case, and a number `timeout` → `{ startup: t, catalog: t, execution: t }`.

**User's repo-root `opencode.json`** (read for structure only, values hidden): `mcp` has the single
key `servers`; remote entries there are `{ "type": "remote", "url": "<hidden>" }` (one also has
`"codemode": false`), and a local entry is `{ "type": "local", "command": [...], "cwd": "<hidden>" }`.

**Conclusion:** the entry `McpConfigWriter` writes today —
`{ "type": "remote", "url": "<template url>", "headers": { "Authorization": "Bearer {env:MCP_AUTH_TOKEN}" } }`
(headers only when a token is contributed) — is **valid unchanged in both positions**: same field
names, same `type` value `"remote"`, `headers` is the V2 name too (no `transport`/`requestInit`).
The only fields that differ between V1 and V2 (`timeout` number vs object, `enabled` vs `disabled`,
oauth key case) are fields the writer does not emit. So the code builds one entry the same way and
only the **parent node** differs. It must not add `timeout`, `enabled` or `oauth`.

### 2.4 Git history (from the triage report)
- `mergeConfig` lines 270-297: `4a7258ba` (Johan Compagner, 2026-06-02, "refactor McpConfigWriter to
  use Jackson ObjectNode instead of string parsing [ai]") and `d15f9555` (2026-05-29, "moved opencode
  to copilot repo"). The V1-only shape dates from opencode V1; nothing records a deliberate decision to
  stay V1, so the change reverts nothing intentional.
- `636c52db` (SVY-21284) only moved tests. No earlier `docs/SVY-21840*` spec.

## 3. Design

### 3.1 Shape detection (mirrors `normalizeMcp` / `isDirectLegacyMcp`)
Add package-private static helpers in `McpConfigWriter` (names are suggestions):

- `static boolean isDirectLegacyServer(JsonNode value)`: `value` is an object and its `type` text is
  `"local"` or `"remote"`.
- `static ObjectNode resolveTargetNode(ObjectNode mcp)` — returns the node new servers are written
  into, creating `mcp.servers` when needed:
  1. `mcp.servers` exists, is an object and is **not** `isDirectLegacyServer` → V2: return it. This
     also covers the **mixed** block (both `servers` and flat V1 servers), as decided by the user: new
     servers go under `mcp.servers`, flat entries are left as they are (see 3.3 for the same-name case).
  2. else, if any direct child of `mcp` is `isDirectLegacyServer` (including a V1 server literally
     named `servers`) → V1: return `mcp`.
  3. else (no `mcp`, empty `mcp`, or only non-server keys such as `timeout`, enabled-only entries or
     unknown keys) → V2: create `mcp.servers` as an empty object (`mcp.putObject("servers")`) and
     return it.
  4. Defensive: if `mcp.servers` exists but is neither an object nor a legacy server (e.g. a string or
     array), do not overwrite user data: log with `ServoyLog.logError` and fall back to rule 2/V1
     position `mcp`.

The `mcp` block itself is still created when absent (`root.putObject("mcp")`). A non-object `mcp`
value is out of scope (today's cast behaviour stays).

### 3.2 Url duplicate check in both positions
`existingUrls` collects `url` from:
- every direct child of `mcp` that is `isDirectLegacyServer` (V1 position), and
- every child of `mcp.servers` when `mcp.servers` is an object and not itself a legacy server
  (V2 position).

A contributed server whose template url is in that set is skipped, whichever position it is in and
whatever its name (same rule as today's `existingEntryWithRandomNameButSameUrl` test).

### 3.3 Same name, different url (the hardcoded-port update) in both positions
Today a stale same-name entry is replaced by `mcp.set(name, ...)`. Keep that, in both positions, so a
mixed block never ends up with the same name in both places (which would give opencode's `conflict`
diagnostic):
- if the target node already has `name` → replace it there (as today);
- else if the *other* position has a legacy/native server with that `name` (e.g. a flat stale
  `mcp.eclipse-ide` in a mixed block whose target is `mcp.servers`) → replace it **where it is**, do
  not add a second one in the target node;
- else add it to the target node;
- if the name is in **both** positions already (a mixed block written by an older version), both
  copies get the same new entry, so opencode's `mergeMaps` sees deep-equal values and reports no
  `conflict` (added at code review).
"Existing flat entries are left untouched" therefore means: entries the IDE does not contribute by
name are never moved, rewritten or deleted.

### 3.4 Entry shape
Unchanged (see 2.3): `type: "remote"`, `url` (template url), `headers.Authorization` only with a token.
Same `ObjectNode` building code for both positions.

### 3.5 Tests (unit, `tests/com.servoy.eclipse.opencode.tests`, `McpConfigWriterTest`)
Same package `com.servoy.eclipse.opencode`, JUnit Jupiter, `@TempDir`, files parsed with Jackson and
asserted on the node position (not on `content.contains`). No reflection; the helpers are
package-private. No structural or count-of-tools assertions; assert on the entries the feature adds.
- V2 block (`mcp.servers` with a user server) → contributed servers under `mcp.servers.<name>` with
  `type`/`url`/`headers`; `mcp` has no direct contributed key; user server preserved.
- V1 block (direct `atlassian` remote) → contributed servers directly under `mcp`; no `mcp.servers`
  created (tighten `existingFileWithUserEntry_userEntryPreserved` or add a test).
- Absent `mcp` / empty `mcp` / fresh file → `mcp.servers.<name>`; tighten
  `mergeConfig_existingFileWithEmptyMcpBlock_entryAdded` and
  `mergeConfig_existingFileWithNoMcpBlock_mcpBlockAddedWithEntry` to assert that position.
- `mcp` with only `timeout` (object) → `mcp.servers` created, `mcp.timeout` preserved unchanged.
- V1 server literally named `servers` (`{"type":"remote","url":...}`) → treated as V1: contributed
  servers go directly under `mcp`, the `servers` entry untouched.
- Same template url already present under `mcp.servers` with another name → not added again (V2
  variant of the random-name test); same for V1 (existing test stays).
- Mixed block (`servers` + a flat V1 server with a different url) → new servers under `mcp.servers`,
  flat entry untouched; a flat entry with the same url as a contributed one → not duplicated in
  `servers`.
- Mixed block with a stale same-name flat entry (hard-coded port) → replaced in place, no
  `mcp.servers.<name>` added.
- Hardcoded-port update in a V2 block → `mcp.servers.<name>` url becomes the template.
- Existing `mergeConfig_existingFileWithHardcodedPortUrl_urlUpdatedToTemplate` (V1) keeps passing.
- Idempotence: two runs on a V2 file give the same content.
- `fresh file` tests that only check strings may stay; the serverName/multiple-URL ones should assert
  `mcp.servers` presence.
No integration test: the behaviour is pure file/JSON logic.

## 4. Implementation plan
1. `McpConfigWriter.java`: add `isDirectLegacyServer(JsonNode)` and `resolveTargetNode(ObjectNode)`
   (package-private static) per 3.1; Javadoc citing `normalizeMcp` / `isDirectLegacyMcp`.
2. In `mergeConfig`: replace the `existingUrls` loop by collection from both positions (3.2); write
   each new entry per 3.3 into the resolved node; keep the entry-building code (3.4). Update the
   method and class Javadoc (V1/V2 rule, mixed block, url check in both places). Keep `$NON-NLS`
   markers.
3. `McpConfigWriterTest.java`: add the cases of 3.5, tighten the two tests named there; add a small
   helper that parses the written file to `ObjectNode`.
4. Run `getCompilationErrors` on both projects and `runJUnitTests` for project
   `com.servoy.eclipse.opencode.tests`, class `com.servoy.eclipse.opencode.McpConfigWriterTest`.
5. Update `AGENTS.md` (the `McpConfigWriter` row: "merges into `mcp.servers` (V2) or directly under
   `mcp` (V1) depending on the block's shape; url match in both positions").
6. Manual check: run Servoy Developer with a skills zip whose `opencode.json` has a V2 `mcp.servers`
   block, then `opencode debug config` in `~/.servoy/opencode/`: every Servoy server listed, no
   diagnostics. Repeat with a V1 block and with no `mcp` block.

## 5. Acceptance criteria
- [ ] When `mcp.servers` exists (and is not a legacy server), the IDE adds its servers under
      `mcp.servers` and writes nothing new directly under `mcp`.
- [ ] When `mcp` holds servers directly and has no V2 `servers` map, the servers are added directly
      under `mcp`, as today.
- [ ] When `opencode.json` has no `mcp` block, an empty one, or one with only non-server keys
      (e.g. `timeout`), the servers are written under `mcp.servers`; `mcp.timeout` is preserved.
- [ ] A server with the same url already present in either position is not added again.
- [ ] A mixed block gets new servers under `mcp.servers`; flat entries are not moved or removed; a
      same-name stale entry is replaced where it is, so no name appears in both positions.
- [ ] Each written entry is `{type:"remote", url, headers?}` in both positions (no `timeout`,
      `enabled`, `oauth`).
- [ ] Unit tests in `McpConfigWriterTest` cover the cases of 3.5 and pass; the two weak tests assert
      the position.
- [ ] Manual: `opencode debug config` shows every Servoy MCP server with no diagnostics, for a V2,
      a V1 and an absent `mcp` block.

## 6. Out of scope
- Migrating existing V1 entries to V2 (triage approach 2).
- Changes to `OpencodeFolderCreatorJob`, `ProviderConfigWriter`, `SkillsZipExtractor` or the
  `@opencode/cli` version pin.
- Handling a non-object `mcp` value; removing enabled-only entries; writing `timeout`/`codemode`.
- Changing the shipped `opencode_servoy.json` in the skills zip (agent pack side).
- The user's repo-root `opencode.json`.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| V2 entry shape was verified against opencode `dev` source, not the pinned `2.5.1` package (not on disk). The manual `opencode debug config` check confirms it for the pin. | dev | open |
| Same-name stale flat entry in a mixed block is replaced in place (3.3) rather than added under `servers`; chosen to avoid opencode's `conflict` diagnostic, consistent with "flat entries left untouched" for non-contributed names. | user | assumed |
| `mcp.servers` present but not an object: fall back to V1 position with a logged error (3.1 rule 4). | dev | assumed |
