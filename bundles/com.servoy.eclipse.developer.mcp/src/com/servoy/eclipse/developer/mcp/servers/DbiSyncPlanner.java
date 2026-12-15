package com.servoy.eclipse.developer.mcp.servers;

import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.servoy.j2db.persistence.Column;
import com.servoy.j2db.persistence.ColumnInfo;
import com.servoy.j2db.persistence.IColumnTypes;
import com.servoy.j2db.persistence.ITable;
import com.servoy.j2db.query.ColumnType;
import com.servoy.j2db.util.xmlxport.ColumnInfoDef;
import com.servoy.j2db.util.xmlxport.TableDef;

/**
 * Pure planning logic for the syncDbiWithDatabase tool: decides what would have to change for a table without
 * mutating anything (no ITable change, no DDL, no file write).
 */
final class DbiSyncPlanner
{
	private DbiSyncPlanner()
	{
	}

	/** A column that exists in the DB and in the .dbi but with a really conflicting type. */
	record TypeConflict(Column dbColumn, ColumnInfoDef dbiDef)
	{
	}

	/** What a sync of one table would do. */
	static final class TableSyncPlan
	{
		boolean createTable;
		final List<ColumnInfoDef> columnsToAdd = new ArrayList<>();
		final List<Column> columnsNotInDbi = new ArrayList<>();
		final List<TypeConflict> typeConflicts = new ArrayList<>();

		/** true if applying this plan without allowDrop would change something */
		boolean hasAdditiveChanges()
		{
			return createTable || !columnsToAdd.isEmpty();
		}

		/** true if there is something that only changes with allowDrop */
		boolean hasDestructiveChanges()
		{
			return !columnsNotInDbi.isEmpty() || !typeConflicts.isEmpty();
		}
	}

	/**
	 * Builds the plan for a table.
	 *
	 * @param table the table as known in the DB, null if the table does not exist in the DB yet
	 * @param dbiDef the parsed .dbi definition
	 */
	static TableSyncPlan planTableSync(ITable table, TableDef dbiDef)
	{
		TableSyncPlan plan = new TableSyncPlan();
		if (table == null)
		{
			plan.createTable = true;
			return plan;
		}

		Map<String, Column> existingColumns = new HashMap<>();
		for (Column col : table.getColumns())
		{
			existingColumns.put(col.getName(), col);
		}

		Map<String, ColumnInfoDef> dbiColumns = new java.util.LinkedHashMap<>();
		if (dbiDef != null && dbiDef.columnInfoDefSet != null)
		{
			for (ColumnInfoDef cid : dbiDef.columnInfoDefSet)
			{
				dbiColumns.put(cid.name, cid);
			}
		}

		for (Map.Entry<String, ColumnInfoDef> entry : dbiColumns.entrySet())
		{
			Column existing = existingColumns.get(entry.getKey());
			if (existing == null)
			{
				plan.columnsToAdd.add(entry.getValue());
			}
			else if (isTypeConflict(existing, entry.getValue()))
			{
				plan.typeConflicts.add(new TypeConflict(existing, entry.getValue()));
			}
		}

		for (Map.Entry<String, Column> entry : existingColumns.entrySet())
		{
			if (!dbiColumns.containsKey(entry.getKey()))
			{
				plan.columnsNotInDbi.add(entry.getValue());
			}
		}
		return plan;
	}

	/**
	 * true only when Servoy Developer would also see a real type conflict for this column (mirrors
	 * DataModelManager.TableDifference.getSeverity).
	 */
	static boolean isTypeConflict(Column dbColumn, ColumnInfoDef dbiDef)
	{
		ColumnType dbType = dbColumn.getColumnType();
		ColumnType dbiType = dbiDef.columnType;
		if (dbType == null || dbiType == null) return false;

		// 1. equal
		if (dbType.equals(dbiType)) return false;

		// 2. the .dbi records the db type as compatible
		if (dbiDef.compatibleColumnTypes != null && dbiDef.compatibleColumnTypes.contains(dbType)) return false;

		// 3. loaded column info accepts both types
		ColumnInfo ci = dbColumn.getColumnInfo();
		if (ci != null && ci.isCompatibleColumnType(dbType) && ci.isCompatibleColumnType(dbiType)) return false;

		// 4. generic compatibility
		if (Column.isColumnInfoCompatible(dbType, dbiType, true)) return false;

		// 5. same default type tolerances as Developer
		int t1 = Column.mapToDefaultType(dbType.getSqlType());
		int t2 = Column.mapToDefaultType(dbiType.getSqlType());
		if (t1 == t2 && dbType.getLength() == dbiType.getLength()) return false;
		if (t1 == IColumnTypes.NUMBER && dbType.getScale() == 0 && t2 == IColumnTypes.INTEGER) return false;
		if (dbType.getSqlType() == Types.ARRAY && dbiType.getSqlType() == Types.ARRAY) return false;

		boolean compatibleLengths = (t1 == t2) && (t1 == IColumnTypes.MEDIA || t1 == IColumnTypes.TEXT) &&
			(Math.abs(dbType.getLength() - (float)dbiType.getLength()) > (Integer.MAX_VALUE / 2));
		if (compatibleLengths && (dbType.getLength() == Integer.MAX_VALUE || dbiType.getLength() == Integer.MAX_VALUE) &&
			dbType.getLength() > 0 && dbiType.getLength() > 0)
		{
			// one is max value, the other one way smaller; not compatible
			compatibleLengths = false;
		}
		return !compatibleLengths;
	}
}
