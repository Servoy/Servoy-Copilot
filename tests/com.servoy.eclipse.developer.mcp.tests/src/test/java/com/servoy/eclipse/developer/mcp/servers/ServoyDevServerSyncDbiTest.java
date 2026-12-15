/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 2026 Servoy BV

 This program is free software; you can redistribute it and/or modify it under
 the terms of the GNU Affero General Public License as published by the Free
 Software Foundation; either version 3 of the License, or (at your option) any
 later version.

 This program is distributed in the hope that it will be useful, but WITHOUT
 ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License along
 with this program; if not, see http://www.gnu.org/licenses or write to the Free
 Software Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
*/
package com.servoy.eclipse.developer.mcp.servers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.servoy.eclipse.core.IDeveloperServoyModel;
import com.servoy.eclipse.model.repository.DataModelManager;
import com.servoy.j2db.persistence.Column;
import com.servoy.j2db.persistence.ColumnInfo;
import com.servoy.j2db.persistence.IServer;
import com.servoy.j2db.persistence.IServerInternal;
import com.servoy.j2db.persistence.IServerManagerInternal;
import com.servoy.j2db.persistence.ITable;
import com.servoy.j2db.persistence.IValidateName;
import com.servoy.j2db.query.ColumnType;

/**
 * Plain-JUnit tests for the table-scoped, non-destructive {@code syncDbiWithDatabase} tool (SVY-21955). Servoy core
 * (server registry, DataModelManager, tables, columns, .dbi files) is mocked at the {@code getServerManager()} /
 * {@code getServoyModel()} seams. The planner and the type-conflict check are package-private, so they are
 * exercised through the tool: what they decide shows in the result JSON and in the calls made on the mocks.
 */
class ServoyDevServerSyncDbiTest
{
	private static final ColumnType VARCHAR_50 = ColumnType.getInstance(Types.VARCHAR, 50, 0);
	private static final ColumnType INTEGER = ColumnType.getInstance(Types.INTEGER, 0, 0);

	private IServerInternal server;
	private DataModelManager dmm;
	private IFolder folder;
	private IServerManagerInternal serverManager;
	private ServoyDevServer devServer;

	@BeforeEach
	void setUp() throws Exception
	{
		server = mock(IServerInternal.class, org.mockito.Mockito.withSettings().extraInterfaces(IServer.class));
		lenient().when(server.getName()).thenReturn("srv");
		dmm = mock(DataModelManager.class);
		folder = mock(IFolder.class);
		lenient().when(folder.exists()).thenReturn(true);
		lenient().when(dmm.getServerInformationFolder("srv")).thenReturn(folder);

		serverManager = mock(IServerManagerInternal.class);
		lenient().when(serverManager.getServer(eq("srv"), eq(false), eq(false))).thenReturn((IServer)server);

		IDeveloperServoyModel model = mock(IDeveloperServoyModel.class);
		lenient().when(model.getDataModelManager()).thenReturn(dmm);
		lenient().when(model.getNameValidator()).thenReturn(mock(IValidateName.class));

		devServer = new ServoyDevServer()
		{
			@Override
			protected IServerManagerInternal getServerManager()
			{
				return serverManager;
			}

			@Override
			protected IDeveloperServoyModel getServoyModel()
			{
				return model;
			}
		};
	}

	// ----- helpers -------------------------------------------------------------------------------------------

	private static String column(int index, String name, int sqlType, int length, int scale, String extra)
	{
		return "{\"creationOrderIndex\":" + index + ",\"name\":\"" + name + "\",\"dataType\":" + sqlType + ",\"length\":" + length +
			",\"scale\":" + scale + ",\"allowNull\":true" + (extra == null ? "" : "," + extra) + "}";
	}

	private static String dbi(String tableName, String... columns)
	{
		return "{\"name\":\"" + tableName + "\",\"tableType\":0,\"columns\":[" + String.join(",", columns) + "]}";
	}

	private static Column dbColumn(String name, ColumnType type)
	{
		Column c = mock(Column.class);
		lenient().when(c.getName()).thenReturn(name);
		lenient().when(c.getColumnType()).thenReturn(type);
		return c;
	}

	private ITable tableWith(String name, Column... columns) throws Exception
	{
		ITable table = mock(ITable.class);
		lenient().when(table.getName()).thenReturn(name);
		lenient().when(table.getColumns()).thenReturn(List.of(columns));
		lenient().when(server.getTable(name)).thenReturn(table);
		return table;
	}

	/** Registers the .dbi file of a table that exists in the DB. */
	private void dbiFor(String tableName, String content) throws Exception
	{
		IFile file = mock(IFile.class);
		lenient().when(file.exists()).thenReturn(true);
		lenient().when(file.getContents()).thenAnswer(i -> new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
		lenient().when(folder.getFile(tableName + ".dbi")).thenReturn(file);
	}

	private void dbTables(String... names) throws Exception
	{
		when(server.getTableAndViewNames(true)).thenReturn(List.of(names));
	}

	private void assertNoMutation(ITable table) throws Exception
	{
		verify(table, never()).createNewColumn(any(), any(String.class), any(ColumnType.class));
		verify(table, never()).removeColumn(any(Column.class));
		verify(server, never()).syncTableObjWithDB(any(ITable.class), anyBoolean(), anyBoolean());
		verify(dmm, never()).loadAllColumnInfo(any(ITable.class));
		verify(dmm, never()).setWritesEnabled(anyBoolean());
	}

	// ----- tool contract / validation --------------------------------------------------------------------------

	@Nested
	class Validation
	{
		@Test
		@DisplayName("without tableName and allTables the tool returns the tableName-required error and does not touch the server manager")
		void tableNameRequired()
		{
			assertEquals(
				"{\"errors\":[\"tableName is required. Pass the one table whose .dbi changed. A server-wide scan needs allTables=true and is report-only.\"]}",
				devServer.syncDbiWithDatabase("srv", null, null, null, null));
			assertEquals(
				"{\"errors\":[\"tableName is required. Pass the one table whose .dbi changed. A server-wide scan needs allTables=true and is report-only.\"]}",
				devServer.syncDbiWithDatabase("srv", "  ", false, null, null));
			verifyNoInteractions(serverManager, server, dmm);
		}

		@Test
		@DisplayName("tableName together with allTables=true is rejected")
		void tableNameAndAllTables()
		{
			assertEquals("{\"errors\":[\"Pass either tableName or allTables=true, not both.\"]}",
				devServer.syncDbiWithDatabase("srv", "orders", true, null, null));
			verifyNoInteractions(serverManager, server, dmm);
		}

		@Test
		@DisplayName("allTables=true together with allowDrop=true is rejected")
		void allTablesAndAllowDrop()
		{
			assertEquals("{\"errors\":[\"allowDrop is only allowed for a single table (tableName).\"]}",
				devServer.syncDbiWithDatabase("srv", null, true, null, true));
			verifyNoInteractions(serverManager, server, dmm);
		}

		@Test
		@DisplayName("allTables=true together with an explicit dryRun=false is rejected")
		void allTablesAndDryRunFalse()
		{
			assertEquals(
				"{\"errors\":[\"allTables=true is report-only; dryRun=false is not allowed. Sync each table separately with tableName.\"]}",
				devServer.syncDbiWithDatabase("srv", null, true, false, null));
			verifyNoInteractions(serverManager, server, dmm);
		}
	}

	// ----- dry run / allTables -----------------------------------------------------------------------------------

	@Nested
	class DryRun
	{
		@Test
		@DisplayName("allTables=true is always a dry run: reports plan, notInDbi, type conflicts and orphans and mutates nothing")
		void allTablesReportsOnly() throws Exception
		{
			dbTables("orders", "legacy_orphan");
			Column id = dbColumn("id", INTEGER);
			Column old = dbColumn("legacy", VARCHAR_50);
			Column amount = dbColumn("amount", VARCHAR_50);
			ITable orders = tableWith("orders", id, old, amount);
			tableWith("legacy_orphan");
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "amount", Types.INTEGER, 0, 0, null),
				column(2, "extra", Types.VARCHAR, 20, 0, null)));
			// legacy_orphan has no .dbi file
			IFile missing = mock(IFile.class);
			when(missing.exists()).thenReturn(false);
			when(folder.getFile("legacy_orphan.dbi")).thenReturn(missing);
			IResource ordersMember = mock(IResource.class);
			when(ordersMember.getName()).thenReturn("orders.dbi");
			when(ordersMember.getType()).thenReturn(IResource.FILE);
			when(folder.members()).thenReturn(new IResource[] { ordersMember });

			String result = devServer.syncDbiWithDatabase("srv", null, true, null, null);

			assertTrue(result.contains("\"dryRun\":true"), result);
			assertTrue(result.contains("\"tableName\":null"), result);
			assertTrue(result.contains("\"plannedChanges\":[{\"name\":\"orders\",\"createTable\":false,\"columnsToAdd\":[\"extra\"]}]"), result);
			assertTrue(result.contains("\"columnsNotInDbi\":[{\"table\":\"orders\",\"column\":\"legacy\",\"dbType\":"), result);
			assertTrue(result.contains("\"typeConflicts\":[{\"table\":\"orders\",\"column\":\"amount\""), result);
			assertTrue(result.contains("\"orphanTables\":[\"legacy_orphan\"]"), result);
			assertTrue(result.contains("\"tablesCreated\":[],"), result);
			assertTrue(result.contains("\"tablesModified\":[],"), result);
			assertNoMutation(orders);
		}

		@Test
		@DisplayName("dryRun=true with tableName reports the plan for that table and makes no change calls")
		void dryRunSingleTable() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("id", INTEGER), dbColumn("legacy", VARCHAR_50));
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "extra", Types.VARCHAR, 20, 0, null)));

			String result = devServer.syncDbiWithDatabase("srv", "orders", null, true, null);

			assertTrue(result.contains("\"dryRun\":true"), result);
			assertTrue(result.contains("\"tableName\":\"orders\""), result);
			assertTrue(result.contains("\"columnsToAdd\":[\"extra\"]"), result);
			assertTrue(result.contains("\"column\":\"legacy\""), result);
			assertTrue(result.contains("\"tablesModified\":[],"), result);
			assertNoMutation(orders);
		}

		@Test
		@DisplayName("dryRun=true for a table that only exists as .dbi reports createTable and creates nothing")
		void dryRunDbiOnlyTable() throws Exception
		{
			dbTables("orders");
			IFile file = mock(IFile.class);
			when(file.exists()).thenReturn(true);
			when(file.getContents()).thenAnswer(i -> new ByteArrayInputStream(
				dbi("newtable", column(0, "id", Types.INTEGER, 0, 0, null)).getBytes(StandardCharsets.UTF_8)));
			when(dmm.getDBIFile("srv", "newtable")).thenReturn(file);

			String result = devServer.syncDbiWithDatabase("srv", "newtable", null, true, null);

			assertTrue(result.contains("\"plannedChanges\":[{\"name\":\"newtable\",\"createTable\":true,\"columnsToAdd\":[]}]"), result);
			assertTrue(result.contains("\"tablesCreated\":[],"), result);
			verify(server, never()).getTable(any(String.class));
			verify(server, never()).syncTableObjWithDB(any(ITable.class), anyBoolean(), anyBoolean());
			verify(dmm, never()).setWritesEnabled(anyBoolean());
		}
	}

	// ----- result JSON ---------------------------------------------------------------------------------------------

	@Nested
	class ResultJson
	{
		private static final String[] ALL_KEYS = { "serverName", "tableName", "dryRun", "allowDrop", "tablesCreated", "orphanTables",
			"tablesModified", "plannedChanges", "columnsNotInDbi", "typeConflicts", "errors" };

		@Test
		@DisplayName("an applied sync returns valid JSON with the old and the new keys")
		void appliedResultIsValidJson() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("id", INTEGER), dbColumn("legacy", VARCHAR_50));
			Column extra = dbColumn("extra", VARCHAR_50);
			when(orders.createNewColumn(any(), eq("extra"), any(ColumnType.class))).thenReturn(extra);
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "extra", Types.VARCHAR, 20, 0, null)));

			JsonNode json = new ObjectMapper().readTree(devServer.syncDbiWithDatabase("srv", "orders", null, null, null));

			for (String key : ALL_KEYS)
			{
				assertTrue(json.has(key), "missing key " + key + " in " + json);
			}
			assertEquals("orders", json.get("tableName").asText());
			assertFalse(json.get("dryRun").asBoolean());
			assertFalse(json.get("allowDrop").asBoolean());
			assertEquals("extra", json.get("tablesModified").get(0).get("columnsAdded").get(0).asText());
			assertEquals(0, json.get("plannedChanges").size(), "plannedChanges is empty when the change was applied");
			JsonNode notInDbi = json.get("columnsNotInDbi").get(0);
			assertEquals("orders", notInDbi.get("table").asText());
			assertEquals("legacy", notInDbi.get("column").asText());
			assertEquals(String.valueOf(VARCHAR_50), notInDbi.get("dbType").asText());
			assertEquals(1, json.get("notes").size());
		}

		@Test
		@DisplayName("an allTables report returns valid JSON with tableName null and dryRun true")
		void allTablesResultIsValidJson() throws Exception
		{
			dbTables();
			when(folder.members()).thenReturn(new IResource[0]);

			JsonNode json = new ObjectMapper().readTree(devServer.syncDbiWithDatabase("srv", null, true, null, null));

			for (String key : ALL_KEYS)
			{
				assertTrue(json.has(key), "missing key " + key + " in " + json);
			}
			assertTrue(json.get("tableName").isNull(), json.toString());
			assertTrue(json.get("dryRun").asBoolean());
			assertEquals(0, json.get("errors").size(), json.toString());
		}
	}

	// ----- non-destructive by default / allowDrop ----------------------------------------------------------------

	@Nested
	class Apply
	{
		@Test
		@DisplayName("missing .dbi columns are added without allowDrop; DB-only columns are reported, never removed; writes are paused around the change only")
		void additiveOnlyByDefault() throws Exception
		{
			dbTables("orders");
			Column legacy = dbColumn("legacy", VARCHAR_50);
			ITable orders = tableWith("orders", dbColumn("id", INTEGER), legacy);
			Column created = dbColumn("extra", VARCHAR_50);
			when(orders.createNewColumn(any(), eq("extra"), any(ColumnType.class))).thenReturn(created);
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "extra", Types.VARCHAR, 20, 0, null)));

			String result = devServer.syncDbiWithDatabase("srv", "orders", null, null, null);

			assertTrue(result.contains("\"tablesModified\":[{\"name\":\"orders\",\"columnsAdded\":[\"extra\"],\"columnsRemoved\":[],\"columnsUpdated\":[]}]"), result);
			assertTrue(result.contains("\"columnsNotInDbi\":[{\"table\":\"orders\",\"column\":\"legacy\""), result);
			assertTrue(result.contains("Re-run with allowDrop=true"), result);
			verify(orders, never()).removeColumn(any(Column.class));
			verify(orders, never()).removeColumn(any(String.class));
			InOrder order = inOrder(dmm, server, orders);
			order.verify(dmm).setWritesEnabled(false);
			order.verify(orders).createNewColumn(any(), eq("extra"), any(ColumnType.class));
			order.verify(server).syncTableObjWithDB(orders, false, true);
			order.verify(dmm).loadAllColumnInfo(orders);
			order.verify(dmm).setWritesEnabled(true);
			verify(dmm, times(1)).setWritesEnabled(false);
			verify(dmm, times(1)).setWritesEnabled(true);
		}

		@Test
		@DisplayName("a DB-only column and a real type conflict alone change nothing without allowDrop")
		void reportOnlyWithoutAllowDrop() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("id", INTEGER), dbColumn("legacy", VARCHAR_50), dbColumn("amount", VARCHAR_50));
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "amount", Types.INTEGER, 0, 0, null)));

			String result = devServer.syncDbiWithDatabase("srv", "orders", null, null, null);

			assertTrue(result.contains("\"columnsNotInDbi\":[{\"table\":\"orders\",\"column\":\"legacy\""), result);
			assertTrue(result.contains("\"typeConflicts\":[{\"table\":\"orders\",\"column\":\"amount\""), result);
			assertTrue(result.contains("\"tablesModified\":[],"), result);
			assertTrue(result.contains("\"notes\":[\"Columns were reported, not changed."), result);
			assertNoMutation(orders);
		}

		@Test
		@DisplayName("with allowDrop=true DB-only columns are removed and conflicting columns are dropped and re-created")
		void allowDropRemovesAndRecreates() throws Exception
		{
			dbTables("orders");
			Column legacy = dbColumn("legacy", VARCHAR_50);
			Column amount = dbColumn("amount", VARCHAR_50);
			ITable orders = tableWith("orders", dbColumn("id", INTEGER), legacy, amount);
			Column recreated = dbColumn("amount", INTEGER);
			when(orders.createNewColumn(any(), eq("amount"), any(ColumnType.class))).thenReturn(recreated);
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "amount", Types.INTEGER, 0, 0, null)));

			String result = devServer.syncDbiWithDatabase("srv", "orders", null, null, true);

			assertTrue(result.contains("\"allowDrop\":true"), result);
			assertTrue(result.contains("\"columnsRemoved\":[\"legacy\"]"), result);
			assertTrue(result.contains("\"columnsUpdated\":[\"amount\"]"), result);
			verify(orders).removeColumn(legacy);
			verify(orders).removeColumn(amount);
			verify(orders).createNewColumn(any(), eq("amount"), eq(INTEGER));
			verify(server, times(1)).syncTableObjWithDB(orders, false, true);
			verify(dmm, times(1)).loadAllColumnInfo(orders);
			assertTrue(!result.contains("Re-run with allowDrop=true"), result);
		}

		@Test
		@DisplayName("when the DDL throws, .dbi writes are still re-enabled and the error is reported")
		void writesReenabledWhenDdlThrows() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("id", INTEGER));
			Column extra = dbColumn("extra", VARCHAR_50);
			when(orders.createNewColumn(any(), eq("extra"), any(ColumnType.class))).thenReturn(extra);
			when(server.syncTableObjWithDB(any(ITable.class), anyBoolean(), anyBoolean())).thenThrow(new SQLException("ddl boom"));
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "extra", Types.VARCHAR, 20, 0, null)));

			String result = devServer.syncDbiWithDatabase("srv", "orders", null, null, null);

			assertTrue(result.contains("Error syncing columns for 'orders': ddl boom"), result);
			assertTrue(result.contains("\"tablesModified\":[],"), result);
			InOrder order = inOrder(dmm);
			order.verify(dmm).setWritesEnabled(false);
			order.verify(dmm).setWritesEnabled(true);
			verify(dmm, never()).loadAllColumnInfo(any(ITable.class));
		}
	}

	// ----- compatibility check (isTypeConflict through the tool) -------------------------------------------------

	@Nested
	class Compatibility
	{
		private void assertInSync(ITable table, String result) throws Exception
		{
			assertTrue(result.contains("\"typeConflicts\":[],"), result);
			assertTrue(result.contains("\"columnsNotInDbi\":[],"), result);
			assertTrue(result.contains("\"tablesModified\":[],"), result);
			assertNoMutation(table);
		}

		@Test
		@DisplayName("equal types are in sync: empty plan, no DDL, no reload, no writes toggle")
		void equalTypes() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("id", INTEGER), dbColumn("name", VARCHAR_50));
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "name", Types.VARCHAR, 50, 0, null)));

			assertInSync(orders, devServer.syncDbiWithDatabase("srv", "orders", null, null, true));
		}

		@Test
		@DisplayName("a DB type listed in the .dbi compatibleColumnTypes is not a conflict (even with allowDrop)")
		void compatibleColumnTypesListed() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("code", VARCHAR_50));
			// configured INTEGER, DB created VARCHAR(50): recorded as compatible
			dbiFor("orders", dbi("orders",
				column(0, "code", Types.INTEGER, 0, 0, "\"compatibleColumnTypes\":\"[[" + Types.VARCHAR + ",50,0]]\"")));

			assertInSync(orders, devServer.syncDbiWithDatabase("srv", "orders", null, null, true));
		}

		@Test
		@DisplayName("a column whose loaded ColumnInfo accepts both types is not a conflict")
		void columnInfoAcceptsBoth() throws Exception
		{
			dbTables("orders");
			Column code = dbColumn("code", VARCHAR_50);
			ColumnInfo info = mock(ColumnInfo.class);
			when(info.isCompatibleColumnType(any(ColumnType.class))).thenReturn(true);
			when(code.getColumnInfo()).thenReturn(info);
			ITable orders = tableWith("orders", code);
			dbiFor("orders", dbi("orders", column(0, "code", Types.INTEGER, 0, 0, null)));

			assertInSync(orders, devServer.syncDbiWithDatabase("srv", "orders", null, null, true));
		}

		@Test
		@DisplayName("NUMBER with scale 0 versus INTEGER is not a conflict")
		void numberVersusInteger() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("qty", ColumnType.getInstance(Types.NUMERIC, 10, 0)));
			dbiFor("orders", dbi("orders", column(0, "qty", Types.INTEGER, 0, 0, null)));

			assertInSync(orders, devServer.syncDbiWithDatabase("srv", "orders", null, null, true));
		}

		@Test
		@DisplayName("TEXT columns that only differ by a huge length are not a conflict")
		void textHugeLengthDifference() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("note", ColumnType.getInstance(Types.CLOB, 2_000_000_000, 0)));
			dbiFor("orders", dbi("orders", column(0, "note", Types.VARCHAR, 100, 0, null)));

			assertInSync(orders, devServer.syncDbiWithDatabase("srv", "orders", null, null, true));
		}

		@Test
		@DisplayName("two ARRAY columns with a different length are not a conflict")
		void arrayVersusArray() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("tags", ColumnType.getInstance(Types.ARRAY, 0, 0)));
			dbiFor("orders", dbi("orders", column(0, "tags", Types.ARRAY, 5, 0, null)));

			assertInSync(orders, devServer.syncDbiWithDatabase("srv", "orders", null, null, true));
		}

		@Test
		@DisplayName("TEXT versus INTEGER is a real conflict and is reported with both types")
		void textVersusIntegerConflicts() throws Exception
		{
			dbTables("orders");
			ITable orders = tableWith("orders", dbColumn("code", VARCHAR_50));
			dbiFor("orders", dbi("orders", column(0, "code", Types.INTEGER, 0, 0, null)));

			String result = devServer.syncDbiWithDatabase("srv", "orders", null, true, null);

			assertTrue(result.contains("\"typeConflicts\":[{\"table\":\"orders\",\"column\":\"code\",\"dbType\":\"" + VARCHAR_50 +
				"\",\"dbiType\":\"" + INTEGER + "\"}]"), result);
			assertNoMutation(orders);
		}
	}

	// ----- scope ---------------------------------------------------------------------------------------------------

	@Nested
	class Scope
	{
		@Test
		@DisplayName("syncing one table never reads or mutates other tables or their .dbi files")
		void onlyTheRequestedTableIsTouched() throws Exception
		{
			dbTables("orders", "other_dbonly", "other_compat");
			ITable orders = tableWith("orders", dbColumn("id", INTEGER));
			Column extra = dbColumn("extra", VARCHAR_50);
			when(orders.createNewColumn(any(), eq("extra"), any(ColumnType.class))).thenReturn(extra);
			dbiFor("orders", dbi("orders", column(0, "id", Types.INTEGER, 0, 0, null), column(1, "extra", Types.VARCHAR, 20, 0, null)));
			// other tables: one with a DB column its .dbi lacks, one with a compatible type difference
			ITable dbOnly = tableWith("other_dbonly", dbColumn("id", INTEGER), dbColumn("stray", VARCHAR_50));
			dbiFor("other_dbonly", dbi("other_dbonly", column(0, "id", Types.INTEGER, 0, 0, null)));
			ITable compat = tableWith("other_compat", dbColumn("code", VARCHAR_50));
			dbiFor("other_compat", dbi("other_compat",
				column(0, "code", Types.INTEGER, 0, 0, "\"compatibleColumnTypes\":\"[[" + Types.VARCHAR + ",50,0]]\"")));

			devServer.syncDbiWithDatabase("srv", "orders", null, null, true);

			verify(server, never()).getTable("other_dbonly");
			verify(server, never()).getTable("other_compat");
			verify(folder, never()).getFile("other_dbonly.dbi");
			verify(folder, never()).getFile("other_compat.dbi");
			verify(folder, never()).members();
			verify(server, times(1)).syncTableObjWithDB(any(ITable.class), anyBoolean(), anyBoolean());
			verify(server).syncTableObjWithDB(orders, false, true);
			verify(dmm, times(1)).loadAllColumnInfo(any(ITable.class));
			verify(dmm).loadAllColumnInfo(orders);
			verify(dbOnly, never()).removeColumn(any(Column.class));
			verify(compat, never()).removeColumn(any(Column.class));
		}
	}
}
