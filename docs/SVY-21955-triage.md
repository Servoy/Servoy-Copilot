# Triage Report — SVY-21955

**Subject:** syncDbiWithDatabase without tableName drops DB columns and rewrites .dbi files of untouched tables [ai]

**Verdict:** PROCEED

## Reported problem

An agent asked to add two columns to one table edited that table's `.dbi` and then called
`syncDbiWithDatabase({serverName:"<server>"})` without `tableName`. The MCP call timed out on the
client, but the Java method kept running. Servoy Developer then showed the "DBI contents are about
to be written" dialog twice (the user clicked OK). Afterwards about 20 `.dbi` files had changed
and columns had been dropped from the database in tables nobody asked to touch, although the
`.dbi` files were in step with the database before the run.

The ticket proposes changes in three places: the tool (require `tableName`, no drops without
`allowDrop`, dry run, strict scope, finish or roll back), the servoy-eclipse dialog (show columns,
default "No"), and the skills (`dbi.spec.md`, orchestrator), plus a negative skill test.

## Root-cause assessment

The problem is real and it is in this repository's code:
`bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/servers/ServoyDevServer.java`.

1. **Server-wide by default.** `tableName` is optional (`:375`). When it is missing, `filterTableName`
   is `null` (`:379`), and all three phases walk every table of the server (`:439`, `:489`, `:510`).
   The tool description says "for existing tables syncs columns (add/remove/update)" and does not
   warn that this is destructive.

2. **Drops by default, no guard.** In `syncTableColumns`, every DB column that is not in the `.dbi`
   is removed (`:606-610`). Every column whose type is "incompatible" is removed and re-created
   (`:588-602`). `server.syncTableObjWithDB(table, false, true)` (`:614`) then runs a real
   `ALTER TABLE ... DROP COLUMN` for every queued delete (server repo,
   `j2db_server/.../Server.java:3197-3216`). A re-created column comes back empty, so its data is
   lost too. There is no dry run, no `allowDrop` and no confirmation.

3. **Its own "incompatible" test is stricter than Developer's, which explains why untouched,
   in-sync tables were changed.** This is a defect the ticket does not name. The tool uses
   `Column.isColumnInfoCompatible(dbType, dbiType, true)` (servoy-client
   `Column.java:1496-1532`). That check only accepts equal types, the same default type with the
   same TEXT length, or NUMBER vs INTEGER. It ignores the `compatibleColumnTypes` list that a `.dbi`
   stores (`DataModelManager.java:1283`, `:1349-1352`), and that list is exactly how Servoy records
   a database type that legitimately differs from the configured type. `Server.syncTableObjWithDB`
   adds the type the database really created to that list (`Server.java:3296-3303`). Developer's
   own conflict check does honour it (`ColumnInfo.isCompatibleColumnType`, used at
   `DataModelManager.java:2087-2088`), and no marker is shown for those columns. So a table that
   Developer considers clean can still be "incompatible" for the tool. The tool then drops and
   re-creates such a column. This is data loss, and the re-created column then gets its new DB
   type added as a compatible type, so the `.dbi` file of that untouched table changes. That fits
   "about 20 .dbi files changed in tables nobody asked to touch, which were in sync before".
   (Not reproduced against the customer's database. This is a code reading, but each step is
   backed by the cited code.)

4. **The write toggle is a plain flag, not a queue.** `DataModelManager.setWritesEnabled` only sets
   `writeDBIFiles` (`DataModelManager.java:1516-1519`), and `updateAllColumnInfoImpl` returns early
   while it is false (`:694`). So during the run, the `.dbi` writes that `syncTableObjWithDB`
   would normally trigger (`Server.java:3305-3308` → `:4356-4380`) are *skipped*, not queued.
   `dmm.loadAllColumnInfo(table)` (`:615`) then reloads the column info from the unchanged file.
   The rewrites, and the two dialogs, come from later calls to `updateAllColumnInfo` after writes
   are back on, for example the async `writeBackLater` job (`DataModelManager.java:1081-1105`).
   Those calls serialize the in-memory table (`serializeTable`, `:722`) over the file. The ticket's
   description ("pending writes ran") is not quite accurate, but the effect it describes is right:
   the state on disk is decided by whatever writes next, from memory, outside the tool's scope.
   Turning off a global flag for a long synchronous run also suppresses `.dbi` writes for *other*
   work in Developer for as long as the tool runs, and the run went on after the client timeout.

5. **The dialog** is `UnexpectedSituationHandler.allowUnexpectedDBIWrite`, called from
   `DataModelManager.updateAllColumnInfoImpl:743-751`. It only fires when a table has a
   `COLUMN_CONFLICT`, `COLUMN_MISSING_FROM_DB` or `DESERIALIZE_PROBLEM` difference. The ticket's
   analysis is correct: it fires after the DDL has already run, so it cannot protect the data.
   That code is in **servoy-eclipse**, not here.

6. **The skill** (`skill4servoy/.opencode-shippable/skills/servoy-platform/context/specs/dbi.spec.md:3`)
   says a `.dbi` change "is not finished until `servoy-model_syncDbiWithDatabase` has run" and never
   says to pass `tableName`. That steered the agent to the server-wide call. This text is in the
   **skill4servoy** repository, not here.

Not a regression. The behaviour has been there since the tool was introduced.

## Ticket premise check

- **The problem is real and mainly in this repo's code.** It is not user error. The agent did
  what the skill told it, and the tool's default is a destructive server-wide sync.
- **The proposed tool changes are sound.** Required `tableName` with an explicit opt-in for
  server-wide sync, no drops without `allowDrop`, and a dry run are all justified.
- **Missing from the ticket: the compatibility check itself is wrong.** Even with `tableName`
  required, a single-table sync would still drop and re-create columns whose DB type is a recorded
  compatible type. The fix must use the same notion of "conflict" as Developer
  (`ColumnInfo.isCompatibleColumnType` / `compatibleColumnTypes`, as in
  `DataModelManager.java:2087`), not `Column.isColumnInfoCompatible` alone. Without this,
  "never touch an in-sync table" cannot hold.
- **"Finish or roll back, also on client timeout":** a real rollback of DDL is not available
  (most databases commit DDL implicitly, and `syncTableObjWithDB` executes it directly). What is
  feasible: make the change small and scoped (one table, additive by default), write that table's
  `.dbi` explicitly before returning instead of leaving it to a later in-memory write, and keep
  the `setWritesEnabled(false)` window as short as possible (or stop using it). Cancel on client
  timeout is a separate, harder topic (MCP request cancellation reaching the tool thread), and it
  is not needed once the default operation is safe.
- **The dialog and skill parts belong to other repos** (servoy-eclipse, skill4servoy). They should
  be separate commits or cases with the same key, or follow-up cases. They are not part of the
  Copilot Java change.

## Approaches considered

1. **Make the tool safe by default (recommended).** In `ServoyDevServer.syncDbiWithDatabase`:
   - require `tableName`; server-wide only with an explicit flag (for example `allTables=true`),
     and then `dryRun` defaults to true;
   - add `dryRun` (report `columnsToAdd/Remove/Update` without any DDL);
   - add `allowDrop` (default false). Without it, DB-only columns and type mismatches are
     *reported* (for example `columnsNotInDbi`, `typeConflicts`) and never removed or re-created;
   - replace the bare `Column.isColumnInfoCompatible` with a check that also honours the `.dbi`'s
     `compatibleColumnTypes`, like Developer's marker logic, so that in-sync tables are never
     touched;
   - make sure only the target table is modified, and write its `.dbi` deterministically;
     update the tool description to say what is destructive.
   Pros: closes the data-loss path where it starts; unit-testable with the existing seams
   (`getServoyModel()`, `getServerManager()`; see `ServoyDevServerDatabaseBranchesTest`).
   Cons: an API change for callers that relied on server-wide sync without `tableName` (the
   skills must be updated together with it).

2. **Only require `tableName` (minimal).** Pros: smallest change. Cons: a single-table sync still
   drops DB-only columns and still drops and re-creates columns with a recorded compatible type.
   Data loss is still possible, so this is insufficient.

3. **Fix only the skill / dialog (other repos).** Pros: no API change. Cons: any other caller
   (another agent, a user prompt) can still trigger the destructive default. The dialog comes
   after the DDL and cannot protect data. Insufficient on its own, but still worth doing as
   follow-up work.

4. **No code change.** Pros: none beyond zero effort. Cons: a confirmed path to silent column and
   data loss in customer databases remains the default behaviour of a tool that agents are told
   to call after every `.dbi` edit. Not acceptable.

## Recommendation

**PROCEED with approach 1** in `com.servoy.eclipse.developer.mcp` (`ServoyDevServer`), including
the compatibility-check correction the ticket did not name. Add plain-JUnit tests with mocked
core (pattern: `ServoyDevServerDatabaseBranchesTest`): `tableName` is required unless there is an
opt-in; with `dryRun` nothing reaches `syncTableObjWithDB`; without `allowDrop` no `removeColumn`
happens; a column whose DB type is in `compatibleColumnTypes` is left alone; tables outside the
scope are not touched. `ValidationToolsIntegrationTest:225` (calls with `tableName=null`) must be
updated to the new contract.

Track separately, with the same Jira key or as linked cases:
- **servoy-eclipse:** `UnexpectedSituationHandler.allowUnexpectedDBIWrite`. List the affected
  columns, name the trigger, and make "No" the default.
- **skill4servoy:** `dbi.spec.md:3` (and the Developer/orchestrator text): always pass
  `tableName`; check `columnsRemoved`/`tablesModified`; treat a timeout as "may still be
  running"; plus the negative skill test described in the ticket.

## Git history findings

- `syncDbiWithDatabase` and its helpers were introduced in `efecb71f` (lvostinar, 2026-05-26,
  "SVY-21078 create an (mcp) tool that syncs up the database (from the dbi)"), +376 lines in
  `ServoyDevServer.java`. The server-wide default, the drop of DB-only columns and the
  drop-and-re-create on `isColumnInfoCompatible == false` have been there since that commit. So
  this is not a regression.
- Later commits only touched annotations or seams: `b3aa83d8` (SVY-21339 `@ToolParam` fixes),
  `4a5ee006` (SVY-21138), `b682004a` / `fb5e0f44` (model and registry seams for unit tests). None
  changed the sync semantics.
- No dependency or target-platform change is involved.
- `dbi.spec.md` (skill4servoy) was last edited in SVY-21885 / SVY-21884 (2026-11-26). The "not
  finished until sync has run" rule without `tableName` is in the current text.
