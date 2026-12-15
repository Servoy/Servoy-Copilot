/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 1997-2026 Servoy BV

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

package com.servoy.eclipse.opencode.skilltest.headless;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.opencode.skilltest.Baseline;

/**
 * {@link SolutionSetup#runSetupSql}: the {@code precondition.setupSql} statements
 * run in order, and a failure (reported as text by {@code executeSQL}, or thrown)
 * fails the setup unless the statement is optional (SVY-21955).
 */
class SolutionSetupSqlTest {

	private static final String OK = "SQL executed successfully. Rows affected: 0. Tables reloaded.";

	private final List<String> log = new ArrayList<>();
	private final List<String> executed = new ArrayList<>();

	private static Baseline.SetupSql stmt(String sql, boolean optional) {
		return new Baseline.SetupSql("udm", sql, optional);
	}

	@Test
	@DisplayName("runs every statement in order on its server")
	void runsInOrder() {
		SolutionSetup.runSetupSql(List.of(stmt("DROP X", true), stmt("ADD X", false)), (server, sql) -> {
			executed.add(server + "|" + sql);
			return OK;
		}, log::add);

		assertEquals(List.of("udm|DROP X", "udm|ADD X"), executed);
	}

	@Test
	@DisplayName("a failing optional statement is logged and the next one still runs")
	void optionalFailureSkipped() {
		SolutionSetup.runSetupSql(List.of(stmt("DROP X", true), stmt("ADD X", false)), (server, sql) -> {
			executed.add(sql);
			return sql.startsWith("DROP") ? "Error: column \"x\" does not exist" : OK;
		}, log::add);

		assertEquals(List.of("DROP X", "ADD X"), executed);
		assertTrue(log.stream().anyMatch(l -> l.contains("(optional) failed") && l.contains("does not exist")),
				"optional failure must be logged: " + log);
	}

	@Test
	@DisplayName("an error text from executeSQL fails a required statement and stops the run")
	void requiredErrorTextThrows() {
		IllegalStateException e = assertThrows(IllegalStateException.class,
				() -> SolutionSetup.runSetupSql(List.of(stmt("ADD X", false), stmt("NEVER", false)), (server, sql) -> {
					executed.add(sql);
					return "Error: relation \"companies\" does not exist";
				}, log::add));

		assertTrue(e.getMessage().contains("ADD X") && e.getMessage().contains("does not exist"), e.getMessage());
		assertEquals(List.of("ADD X"), executed, "statements after a failure must not run");
	}

	@Test
	@DisplayName("an exception from the runner fails a required statement")
	void requiredExceptionThrows() {
		IllegalStateException e = assertThrows(IllegalStateException.class,
				() -> SolutionSetup.runSetupSql(List.of(stmt("ADD X", false)), (server, sql) -> {
					throw new IllegalStateException("MCP tool 'executeSQL' error: boom");
				}, log::add));

		assertTrue(e.getMessage().contains("boom"), e.getMessage());
	}

	@Test
	@DisplayName("an exception from an optional statement is logged, not thrown")
	void optionalExceptionSkipped() {
		SolutionSetup.runSetupSql(List.of(stmt("DROP X", true)), (server, sql) -> {
			throw new IllegalStateException("boom");
		}, log::add);

		assertTrue(log.stream().anyMatch(l -> l.contains("(optional) failed") && l.contains("boom")), "log: " + log);
	}
}
