# Review summary - SVY-21564

MCP: createRelation / createValueList / createFormWithFields reject mem:-datasources

**Risk: LOW.** The worst surviving finding is that `mem:` / `view:` datasources are now accepted without checking that the table exists, so `createValueList` can save a dangling reference. This is the intended widening of the feature.

**Reviewed:** Servoy-Copilot, commit `4e4755a9` (on origin/master), 7 files, +832/-43.

**Release target:** Fix Version `2026.12` - INDETERMINATE. This repo has no version tied to a core Fix Version, and the commit is only on master. Confirm that master ships in 2026.12 and whether an `lts_2026` / `release` counterpart is needed.

## Manual test plan

**Verifying the fix**
1. With a solution that has an in-memory table `customers`, call `createRelation` with `mem:customers` as primary or foreign datasource. It should create the relation, with a column mapping when the columns resolve.
2. Call `createValueList` (database type) with `mem:customers`. It should succeed.
3. Call `createFormWithFields` with `mem:customers`. The form should be created with fields.
4. Repeat step 3 with a real `view:` datasource (not yet verified against a live DataSourceManager).

**Regression checks**
1. Repeat all three tools with `db:/server/table` and with bare `server/table`. The behaviour should match the old one (bare is prefixed with `db:/`).
2. Pass a string with no scheme and no `/`. It should still throw, and the message should list all supported schemes.
3. Call `createRelation` with a `mem:` table whose columns do not exist. The result should end with a `WARNING:` line and the relation should still be saved.
4. Call `createFormWithFields` with a nonexistent server and with a nonexistent table. Both should give a clear error, not a stack trace.

**Automated checks (run during review, all green):** `ServoyArtifactCreationServiceTest` 23/23 and `ServoyArtifactCreationServiceModelTest` 32/32, plain JUnit with Servoy core mocked. `CreateArtifactsIntegrationTest` (PDE, launcher `PDEIntegrationTestsBaseCopy-lts_2026`) was not run.

## Possible improvements / follow-ups
- Decide whether `createValueList` / `createRelation` should validate that a `mem:` / `view:` table exists, instead of accepting a typo silently.
- `createFormWithFields` error messages were merged into one "Table ... not found", and the old try/catch around the table load is gone. Check that the tool wrapper still turns a runtime exception from `getDataSource` into a clean error.
- The `@Nested` groups in `ServoyArtifactCreationServiceTest` rebuild the message text inside the test, so they would still pass if the production messages changed. `correctDataSource` is also tested by reflection, which goes against AGENTS.md.
- Not checked: null-safety of `DataSourceUtils.getDataSourceTableName` / `getDataSourceServerName` on malformed strings, and Spotbugs on the changed file.
