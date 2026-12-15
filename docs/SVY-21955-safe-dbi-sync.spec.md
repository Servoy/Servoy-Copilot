# Spec: SVY-21955 — syncDbiWithDatabase without tableName drops DB columns and rewrites .dbi files of untouched tables

## 1. Goal

Make the `syncDbiWithDatabase` MCP tool safe by default. An agent that changes one table must only be able
to change that one table. The tool must never drop or re-create a column unless the caller asks for it
explicitly, it must offer a dry run, and it must use the same notion of "type conflict" as Servoy Developer
(honouring the `.dbi`'s `compatibleColumnTypes`) so a table that Developer considers in sync is never
touched. The change is limited to the Servoy Copilot repository (master). No servoy-eclipse change is part
of this case (user decision): the global `.dbi` write switch is kept but shrunk to the single-table apply
window, and the "Unexpected database information file write" dialog is left for a follow-up case.

Core principle (from the user, binding): **if I modify one table, there is no reason to touch any other
at all.** An operation scoped to one table never changes the in-memory definition, the `.dbi` file or the
database of any other table, and no sync runs for the whole database when no table was specified.

## 2. Background

### 2.1 What happened

A customer asked an agent to add two columns to one table. The agent edited that table's `.dbi` and called
`syncDbiWithDatabase({serverName:"<server>"})` without `tableName`. The client timed out; the Java method kept
running. Developer showed the "DBI contents are about to be written" dialog twice (user clicked OK).
Afterwards ~20 `.dbi` files had changed and columns had been dropped from the database in tables nobody
asked to touch. Those `.dbi` files were in step with the database before the run.

### 2.2 Current tool behaviour (Copilot, `ServoyDevServer.java:372-629`)

- `tableName` is optional (`:375`). Without it `filterTableName == null` (`:379`) and all three phases walk
  every table of the server: `syncMissingTables` (`:419`, creates tables that only exist as `.dbi`),
  `findOrphanTables` (`:480`), `syncExistingTableColumns` (`:501`).
- `syncTableColumns` (`:549`):
  - adds DB columns for `.dbi` columns missing in the DB (`:574-587`) via `table.createNewColumn` — this
    mutates the in-memory table immediately;
  - when `Column.isColumnInfoCompatible(dbType, dbiType, true)` is false, it **removes and re-creates** the
    column (`:588-602`) — data loss;
  - **removes every DB column not in the `.dbi`** (`:606-611`) — data loss;
  - then `server.syncTableObjWithDB(table, false, true)` (`:614`) runs the real DDL
    (`ALTER TABLE ... ADD/DROP COLUMN`, server repo `Server.java:2898`), and `dmm.loadAllColumnInfo(table)`
    (`:615`) reloads the column info from the file.
- The whole run is wrapped in `dmm.setWritesEnabled(false)` / `true` (`:398`, `:407`). That flag is global
  (`DataModelManager.java:1109-1112`) and `updateAllColumnInfoImpl` returns early while it is false
  (`:436`), so during the run **every** `.dbi` write in Developer is silently skipped (not queued), also for
  unrelated work, for as long as the tool runs.
- No dry run, no `allowDrop`, no confirmation. The tool description does not say it is destructive.

### 2.3 The compatibility check is stricter than Developer's

`Column.isColumnInfoCompatible` (servoy-client `Column.java:1487`) only accepts equal types, the same default
type with the same length, or NUMBER vs INTEGER. It ignores the `compatibleColumnTypes` list a `.dbi`
stores (`ColumnInfoDef.compatibleColumnTypes`, `ColumnInfoDef.java:61`; `ColumnInfo.isCompatibleColumnType`,
`ColumnInfo.java:779-782`). That list is how Servoy records that the database legitimately created a type
different from the configured one (`Server.syncTableObjWithDB` adds the real type to it). Developer's own
conflict logic honours it (`DataModelManager.TableDifference.getSeverity`, `DataModelManager.java:1673-1711`:
no conflict when the DB type and the `.dbi` type are both compatible with the column info, and length
tolerance for TEXT/MEDIA and ARRAY). So a table without any Developer marker can be "incompatible" for the
tool, which then drops and re-creates the column and the re-created column's new DB type is written into
that table's `.dbi`. This explains "untouched, in-sync tables were changed".

### 2.4 The dialog (servoy-eclipse) - background only, not changed here

The "Unexpected database information file write" dialog is
`com.servoy.eclipse.core.repository.UnexpectedSituationHandler.allowUnexpectedDBIWrite(ITable)`
(`UnexpectedSituationHandler.java:45-68`). It is called from `DataModelManager.updateAllColumnInfoImpl`
(`DataModelManager.java:481-493`) only for a table whose difference type is `COLUMN_CONFLICT`,
`COLUMN_MISSING_FROM_DB` or `DESERIALIZE_PROBLEM`. It names table and server but not the columns, does not
say what will be lost or what triggered the write, and it comes after any DDL already ran, so it cannot
protect data. This case does **not** change it (user decision, section 6). With the tool scoped and
non-destructive, the tool itself should no longer cause the dialog.

### 2.5 Git history

- `syncDbiWithDatabase` and its helpers were introduced in Copilot `efecb71f` (lvostinar, 2026-05-26,
  "SVY-21078 create an (mcp) tool that syncs up the database (from the dbi)"). Server-wide default, dropping
  of DB-only columns and drop-and-re-create on `isColumnInfoCompatible == false` date from that commit. Not a
  regression.
- Later commits only touched annotations/seams: `4a5ee006` (SVY-21138, description), `b3aa83d8`
  (SVY-21339, `@ToolParam`), `b682004a` / `fb5e0f44` (model and registry seams `getServoyModel()` /
  `getServerManager()` for unit tests). Confirmed with `git blame -L 372,416`.
- No dependency or target-platform change is involved.

## 3. Design

### 3.1 New tool contract (Copilot)

```
syncDbiWithDatabase(
    serverName : string   (required)
    tableName  : string   (required unless allTables=true)
    allTables  : boolean  (optional, default false)  — report-only scan of the whole server
    dryRun     : boolean  (optional, default false)  — report what would change, change nothing
    allowDrop  : boolean  (optional, default false)  — allow DROP COLUMN and drop+re-create on a type conflict
)
```

Validation, in this order, each returning `{"errors":["..."]}` with no other side effect:

| Condition | Error |
|---|---|
| `serverName` blank | `serverName is required` (unchanged) |
| `tableName` blank and `allTables != true` | `tableName is required. Pass the one table whose .dbi changed. A server-wide scan needs allTables=true and is report-only.` |
| `tableName` set and `allTables == true` | `Pass either tableName or allTables=true, not both.` |
| `allTables == true` and `allowDrop == true` | `allowDrop is only allowed for a single table (tableName).` |
| `allTables == true` and `dryRun == false` (explicitly) | `allTables=true is report-only; dryRun=false is not allowed. Sync each table separately with tableName.` |
| server not found / DMM not available | unchanged messages |

`allTables=true` is **always** a dry run (`dryRun` defaults to and is forced to true). It never creates a
table, never changes a column, never writes a `.dbi`. This is stricter than the triage text ("dryRun defaults
to true") and follows the user's principle: applying changes always happens per table. (See open question 1.)

`tableName` is matched exactly (as today; `.dbi` table names are lowercase).

### 3.2 Plan first, then apply

The current code mutates the in-memory table while it decides (`createNewColumn`, `removeColumn`). Split
this into a pure planning step and an apply step:

1. **Plan** (no mutation of any `ITable`, no DDL, no file write). For the scoped table(s) build a
   `TableSyncPlan`:
   - `createTable` — the `.dbi` exists but the table is not in the DB (current phase 1 condition);
   - `orphan` — the table is in the DB but has no `.dbi` (phase 2, report only, unchanged);
   - `columnsToAdd` — `.dbi` columns missing in the DB;
   - `columnsNotInDbi` — DB columns missing in the `.dbi`, with the DB type;
   - `typeConflicts` — columns present in both whose types really conflict (§3.3), with DB type and
     `.dbi` type.
2. If `dryRun` (or `allTables`): return the plan as JSON (§3.5). Nothing else happens.
3. **Apply** (single table only):
   - `createTable`: `EclipseDatabaseUtils.createNewTableFromColumnInfo(...)` + `fireTablesAdded` for that
     one table (unchanged behaviour, now only reachable with `tableName`).
   - `columnsToAdd`: `createNewColumn` + flags / allowNull / sequence type exactly as today.
   - `columnsNotInDbi`: removed **only when `allowDrop`**; otherwise reported, untouched.
   - `typeConflicts`: dropped and re-created **only when `allowDrop`**; otherwise reported, untouched.
   - If anything was applied: `server.syncTableObjWithDB(table, false, true)` for **that table only**, then
     `dmm.loadAllColumnInfo(table)`.

Put the planning in a package-private static helper so it is unit-testable without a workbench, e.g.
`static TableSyncPlan planTableSync(ITable table /* may be null */, TableDef dbiDef)` in `ServoyDevServer`
(or a small new package-private class `DbiSyncPlanner` in the same package
`com.servoy.eclipse.developer.mcp.servers`). `TableSyncPlan` is a package-private record/class.

### 3.3 Type-conflict check aligned with Developer

New package-private static method, used by the planner instead of the bare `Column.isColumnInfoCompatible`:

```java
/** true only when Servoy Developer would also see a real type conflict for this column. */
static boolean isTypeConflict(Column dbColumn, ColumnInfoDef dbiDef)
```

Rules (mirroring `DataModelManager.TableDifference.getSeverity`, `DataModelManager.java:1676-1707`):

1. `dbType.equals(dbiType)` → no conflict.
2. `dbiDef.compatibleColumnTypes` contains `dbType` → no conflict (the `.dbi` records that this DB type is
   fine for the configured type).
3. The column's loaded `ColumnInfo` is non-null and `isCompatibleColumnType(dbType)` **and**
   `isCompatibleColumnType(dbiType)` → no conflict.
4. `Column.isColumnInfoCompatible(dbType, dbiType, true)` → no conflict.
5. Same default type (`Column.mapToDefaultType`) and TEXT/MEDIA with the "huge length" tolerance used by
   Developer (`:1693-1700`), or both ARRAY → no conflict.
6. Otherwise → conflict.

Only type is considered (not `allowNull` / PK flags): those differences are not resolved by the tool
today and stay out of scope. A column that is "no conflict" is left completely alone, so a table without a
Developer conflict marker produces an empty plan and is never written to the DB or `.dbi`.

### 3.4 Strict single-table scope and `.dbi` writes

Guarantees for a call with `tableName = T`:

- Only `server.getTable(T)` is fetched; the code never iterates over other tables' `ITable` objects
  (it may still read the name list to decide whether `T` exists).
- `syncTableObjWithDB`, `createNewColumn`, `removeColumn`, `loadAllColumnInfo`, `createNewTableFromColumnInfo`
  and `fireTablesAdded` are only ever called for `T`.
- Only `T`'s `.dbi` is read. The tool does not write any `.dbi` itself.
- `.dbi` writing is paused only for the apply step of a single table. The tool keeps the existing global
  `dmm.setWritesEnabled(false)` / `(true)`, but calls it only when a real change for `T` is applied
  (`createNewColumn` / `removeColumn` / `syncTableObjWithDB` / `loadAllColumnInfo`): `false` immediately
  before the first change, `true` in a `finally`, also when the DDL throws. It is never called for a
  validation error, a dry run, `allTables=true` or an empty plan, so an in-sync table does not even pause
  `.dbi` writing. The window is as short as the apply step of one table. A per-table switch in
  servoy-eclipse is a follow-up (section 6).
- After `loadAllColumnInfo(T)` the in-memory definition of `T` equals its `.dbi` file again, so a later
  write of `T` (e.g. by the async `writeBackLater` job) writes the same content. The `.dbi` file is the input
  of the operation and stays as the agent wrote it (see open question 2 about recording the DB's actual type
  as a compatible type).
- If no change was planned for `T` (empty plan), the tool makes no DDL call, no suppression and no reload:
  an in-sync table is not touched at all.

`allTables=true` (report-only) reads `.dbi` files and the DB metadata of every table but mutates nothing.

### 3.5 Result JSON

Keep the existing keys (callers and skills read them) and add the new ones. Always present:

```json
{
  "serverName": "<server>",
  "tableName": "orders",            // null for allTables
  "dryRun": false,
  "allowDrop": false,
  "tablesCreated": [],              // applied only
  "orphanTables": [],
  "tablesModified": [               // applied only; existing shape
    {"name":"orders","columnsAdded":["a","b"],"columnsRemoved":[],"columnsUpdated":[]}
  ],
  "plannedChanges": [               // dryRun/allTables: what WOULD happen; empty when applied
    {"name":"orders","createTable":false,"columnsToAdd":["a","b"]}
  ],
  "columnsNotInDbi": [              // reported, removed only when allowDrop (then also in columnsRemoved)
    {"table":"orders","column":"legacy","dbType":"VARCHAR(50)"}
  ],
  "typeConflicts": [                // reported, re-created only when allowDrop (then also in columnsUpdated)
    {"table":"orders","column":"amount","dbType":"NUMERIC(10,2)","dbiType":"INTEGER"}
  ],
  "errors": []
}
```

When `columnsNotInDbi` or `typeConflicts` is non-empty and `allowDrop` is false, add a `"notes"` array
entry: `"Columns were reported, not changed. Re-run with allowDrop=true for this table only if losing the
column data is intended."`. Type strings use `ColumnType.toString()` (or an equivalent stable rendering
already used in the bundle). Use the existing `escapeJson` / `toJsonArray` helpers; extend
`toJsonModifiedArray` or add small helpers for the new object arrays.

## 4. Implementation plan

One repository: Servoy-Copilot (`C:\Users\merae\git\Servoy-Copilot`, branch `master`, built against Servoy
`lts_2026`). No servoy-eclipse change in this case.

1. `bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/servers/ServoyDevServer.java`
   - new signature with `allTables`, `dryRun`, `allowDrop` (`Boolean`, `type = "boolean"`,
     `required = false`, like `ServoyWpmServer.java:124`);
   - validation table (3.1);
   - new tool description: says `tableName` is required, that the tool only touches that table, that it
     never drops data unless `allowDrop=true`, that `dryRun=true` previews, and that `allTables=true` is a
     report-only scan;
   - `tableName` param description updated ("Required unless allTables=true");
   - planner + `isTypeConflict` (3.2, 3.3) as package-private static helpers (or new package-private
     class `DbiSyncPlanner` in the same package);
   - apply step limited to one table; move `dmm.setWritesEnabled(false)` / `(true)` from the whole run to
     the apply step of that one table only, with the `true` call in a `finally` (3.4); not called for
     validation errors, dry runs, `allTables=true` or an empty plan;
   - extended result JSON (3.5).
2. `tests/com.servoy.eclipse.developer.mcp.tests/.../plainjunit/servers/ServoyDevServerDatabaseBranchesTest.java`
   - adapt the three existing `SyncDbiBranches` tests to the new signature; `emptySync` must verify that
     `setWritesEnabled` is never called (an empty plan changes nothing);
   - add plain-JUnit tests with mocked core (`IServerInternal`, `DataModelManager`, `ITable`, `Column`,
     `IFolder`/`IFile` returning `.dbi` content), see section 5 for the list;
   - new pure-logic tests for the planner / `isTypeConflict` may go in a new test class next to it.
     `developer.mcp.tests` is a plain bundle and cannot see package-private members (AGENTS.md "same
     package" rule applies to fragments), so either test the helpers through `syncDbiWithDatabase` with
     mocks, or expose them in a way the existing tests already reach.
3. `tests/.../plainjunit/servers/ServoyDevServerTest.java:750-757` - adapt the blank-serverName test to
   the new signature.
4. `tests/.../integrationpde/ValidationToolsIntegrationTest.java:194-231` - adapt the four calls:
   null/blank server and non-existent server keep their assertions;
   `testSyncDbiWithDatabase_validServer_runsSync` becomes (a) `tableName=null, allTables=null` ->
   `tableName is required`. (b) `allTables=true` is not tested here: the integration environment has no
   registered database server (the old test silently skipped for that reason), and the report-only
   behaviour is covered by the plain-JUnit test `ServoyDevServerSyncDbiTest` (`DryRun.allTablesReportsOnly`).
5. `getCompilationErrors` clean (and SpotBugs top-2 severities clean) for both Copilot bundles; run the
   plain tests of `com.servoy.eclipse.developer.mcp.tests` (package `...plainjunit`) and
   `ValidationToolsIntegrationTest` with the `PDEIntegrationTestsBaseCopy-<servoy-branch>` launcher of the
   connected workspace (the Copilot code is identical on master and lts).
6. Commit `SVY-21955 make syncDbiWithDatabase table-scoped and non-destructive by default [ai]` (user
   approves the commit first, per AGENTS.md; push straight to `master`).

## 5. Acceptance criteria

Tool contract
- [ ] `syncDbiWithDatabase("srv", null, null, null, null)` returns the `tableName is required` error and
      makes no call on the server manager's server beyond the lookup (no `getTable`, no
      `getTableAndViewNames`, no DMM write call).
- [ ] `tableName` + `allTables=true`, `allTables=true` + `allowDrop=true`, and `allTables=true` +
      `dryRun=false` each return their error and change nothing.
- [ ] `allTables=true` returns `"dryRun":true`, fills `plannedChanges` / `columnsNotInDbi` /
      `typeConflicts` / `orphanTables`, and never calls `createNewColumn`, `removeColumn`,
      `syncTableObjWithDB`, `createNewTableFromColumnInfo`, `loadAllColumnInfo` or any `setWritesEnabled`.
- [ ] `dryRun=true` with `tableName` reports the plan for that table and makes none of those calls either.

Non-destructive by default
- [ ] A DB column that is not in the `.dbi` is reported in `columnsNotInDbi` and `removeColumn` is never
      called without `allowDrop=true`.
- [ ] A real type conflict is reported in `typeConflicts`; the column is not dropped/re-created without
      `allowDrop=true`.
- [ ] With `allowDrop=true` and `tableName`, those columns are removed / re-created and listed in
      `columnsRemoved` / `columnsUpdated` (current behaviour, now opt-in).
- [ ] Missing `.dbi` columns are still added with `tableName` and no `allowDrop` (`columnsAdded`).

Compatibility check
- [ ] A column whose DB type is listed in the `.dbi`'s `compatibleColumnTypes` is not a conflict.
- [ ] A column whose loaded `ColumnInfo.isCompatibleColumnType` accepts both types is not a conflict.
- [ ] Equal types, NUMBER(scale 0) vs INTEGER, and TEXT with only a "huge length" difference are not
      conflicts; e.g. TEXT vs INTEGER is.
- [ ] A table without any real difference produces an empty plan, no DDL, no `loadAllColumnInfo`, no
      `setWritesEnabled` call, and no entry in `tablesModified`.

Scope
- [ ] With `tableName=T` and a server that has other tables (including one whose DB has a column its `.dbi`
      lacks, and one with a compatible-type difference), no method that reads or mutates those other tables'
      `ITable`/`.dbi` is called; only `T` reaches `syncTableObjWithDB` / `loadAllColumnInfo`.
- [ ] `dmm.setWritesEnabled(false)` is called only when a change for `T` is applied, before the first change,
      and `setWritesEnabled(true)` follows in a `finally`, also when the DDL throws. It is not called for a
      validation error, `dryRun=true`, `allTables=true` or an empty plan.

General
- [ ] Zero compile errors; no new SpotBugs findings of the two highest severities.
- [ ] `ValidationToolsIntegrationTest` passes against the new contract; all
      `com.servoy.eclipse.developer.mcp.tests` plain tests pass.

## 6. Out of scope

- **skill4servoy** (`.opencode-shippable/skills/servoy-platform/context/specs/dbi.spec.md:3` and the
  orchestrator text): always pass `tableName`, check `columnsNotInDbi` / `typeConflicts` / `tablesModified`,
  never use `allowDrop` without explicit user consent, treat a timeout as "may still be running". Follow-up
  case/commit in that repo under the same key.
- **Negative skill test** (fixture with several in-sync tables plus one with a DB-only column; task adds a
  column to another table; assert nothing else changes). Follow-up in the skill-test repo.
- Changing the dialog's default button to "No" (explicitly rejected by the user).
- Real rollback of DDL and cancelling the Java run when the MCP client times out (DDL auto-commits; the
  scoped, additive default makes this unnecessary).
- Resolving `allowNull` / PK flag differences, renames, index or sequence changes.
- Changing `Column.isColumnInfoCompatible` itself in servoy-client.
- Any change in servoy-eclipse (user decision): the clearer "Unexpected database information file write" dialog
  (list the affected columns, name the trigger; its default button is not changed) and a per-table `.dbi`
  write suppression in `DataModelManager`. Follow-up case in servoy-eclipse; it must reach `lts_2026`,
  `release` and master.

## 7. Open questions

| Question | Owner | Status |
|----------|-------|--------|
| 1. `allTables=true` is report-only in this spec (stricter than the triage's "dryRun defaults to true"). Is an applying server-wide mode ever needed (e.g. after a git pull with many new tables), or is a per-table loop by the agent fine? | Product / user | open (assumed: report-only) |
| 2. After adding a column, the DB may report a type that differs from the `.dbi` (e.g. a dialect type). Today that ended up as a new `compatibleColumnTypes` entry written from memory; with the apply window in section 3.4 the file is not written and `loadAllColumnInfo` reloads from it, so Developer may show a conflict marker on `T`. Should the tool then explicitly write `T`'s `.dbi` once after `loadAllColumnInfo` (only `T`), or report it in `typeConflicts`/`notes`? | Dev (implementer) | open (assumed: no write, report) |
| 3. Should a follow-up case be created in servoy-eclipse for the dialog content and a per-table `.dbi` write suppression in `DataModelManager`? | User | open |
