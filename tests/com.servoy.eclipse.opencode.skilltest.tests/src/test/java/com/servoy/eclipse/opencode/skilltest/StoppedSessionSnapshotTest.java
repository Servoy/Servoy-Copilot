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
 Software Foundation,Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301
*/

package com.servoy.eclipse.opencode.skilltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class StoppedSessionSnapshotTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** The stop time used by every test: 1000s after epoch 0. */
	private static final long NOW = 1_000_000L;

	private static JsonNode json(String s) {
		try {
			return MAPPER.readTree(s.replace('\'', '"'));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	/** An assistant message (export shape { info, parts }) with the given parts. */
	private static String message(String agent, long created, String parts) {
		return "{'info':{'agent':'" + agent + "','time':{'created':" + created + "}},'parts':[" + parts + "]}"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
	}

	private static String tool(String tool, String status, String input, long ran, long completed) {
		return "{'type':'tool','tool':'" + tool + "','time':{'ran':" + ran + (completed > 0 ? ",'completed':" + completed : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
				+ "},'state':{'status':'" + status + "','input':" + input + "}}"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	@Test
	@DisplayName("a call still running at the stop is shown with its running time, the head line with counts and the last agent")
	void runningCall() {
		JsonNode export = json("{'messages':[" //$NON-NLS-1$
				+ message("Orchestrator", 100_000L, tool("read", "completed", "{'filePath':'forms/greeting.frm'}", 100_000L, 102_000L)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
				+ "," + message("E2E-Tester", 400_000L, tool("bash", "running", "{'command':'npx cypress run --spec greeting.cy.ts'}", 400_000L, 0L)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
				+ "]}"); //$NON-NLS-1$
		List<String> lines = StoppedSessionSnapshot.summarize(export, NOW, 8);
		assertEquals(List.of(
				"2 message(s), 2 tool call(s), last agent E2E-Tester, last activity 600s before the stop", //$NON-NLS-1$
				"  #1 [completed] read forms/greeting.frm (Orchestrator), took 2s", //$NON-NLS-1$
				"  #2 [running] bash npx cypress run --spec greeting.cy.ts (E2E-Tester), running for 600s"), lines); //$NON-NLS-1$
	}

	@Test
	@DisplayName("only the most recent calls are listed, numbered by their position in the session")
	void limitsToRecentCalls() {
		StringBuilder parts = new StringBuilder();
		for (int i = 1; i <= 5; i++) {
			if (i > 1) {
				parts.append(',');
			}
			parts.append(tool("grep", "completed", "{'pattern':'p" + i + "'}", i * 1000L, i * 1000L + 500L)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		}
		List<String> lines = StoppedSessionSnapshot.summarize(
				json("{'messages':[" + message("Developer", 1000L, parts.toString()) + "]}"), NOW, 2); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		assertEquals(3, lines.size());
		assertTrue(lines.get(0).startsWith("1 message(s), 5 tool call(s)"), lines.get(0)); //$NON-NLS-1$
		assertTrue(lines.get(1).startsWith("  #4 [completed] grep p4"), lines.get(1)); //$NON-NLS-1$
		assertTrue(lines.get(2).startsWith("  #5 [completed] grep p5"), lines.get(2)); //$NON-NLS-1$
	}

	@Test
	@DisplayName("a subagent call shows the agent and description; the last text is flattened and shortened")
	void subagentDetailAndLastText() {
		// "\\n" is a JSON-escaped newline inside the test JSON; the parsed text has a real one.
		String longText = "Running   the\\nCypress spec now " + "x".repeat(400); //$NON-NLS-1$ //$NON-NLS-2$
		JsonNode export = json("{'messages':[" + message("Orchestrator", 1000L, //$NON-NLS-1$ //$NON-NLS-2$
				tool("subagent", "running", "{'agent':'E2E-Tester','description':'Write the Cypress test'}", 1000L, 0L) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
						+ ",{'type':'text','text':'" + longText + "'}") //$NON-NLS-1$ //$NON-NLS-2$
				+ "]}"); //$NON-NLS-1$
		List<String> lines = StoppedSessionSnapshot.summarize(export, NOW, 8);
		assertEquals("  #1 [running] subagent E2E-Tester: Write the Cypress test (Orchestrator), running for 999s", //$NON-NLS-1$
				lines.get(1));
		String last = lines.get(2);
		assertTrue(last.startsWith("last text: Running the Cypress spec now x"), last); //$NON-NLS-1$
		assertTrue(last.endsWith("...") && last.length() == "last text: ".length() + 300, last); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	@DisplayName("no messages: one line saying so")
	void noMessages() {
		assertEquals(List.of("no messages in the session export"), //$NON-NLS-1$
				StoppedSessionSnapshot.summarize(json("{'info':{}}"), NOW, 8)); //$NON-NLS-1$
		assertEquals(List.of("no messages in the session export"), StoppedSessionSnapshot.summarize(null, NOW, 8)); //$NON-NLS-1$
	}

	@Test
	@DisplayName("recentSubagents: newest last, de-duplicated, limited, with the agent from the input")
	void recentSubagents() {
		String sub = "{'type':'tool','tool':'subagent','state':{'status':'running','input':{'agent':'%s'},'metadata':{'sessionID':'%s'}}}"; //$NON-NLS-1$
		JsonNode export = json("{'messages':[" + message("Orchestrator", 1L, String.join(",", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				String.format(sub, "Developer", "ses_a"), String.format(sub, "Reviewer", "ses_b"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
				String.format(sub, "Developer", "ses_a"), String.format(sub, "E2E-Tester", "ses_c"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
				tool("read", "completed", "{}", 1L, 2L))) + "]}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		assertEquals(List.of(new StoppedSessionSnapshot.SubagentRef("ses_b", "Reviewer"), //$NON-NLS-1$ //$NON-NLS-2$
				new StoppedSessionSnapshot.SubagentRef("ses_c", "E2E-Tester")), //$NON-NLS-1$ //$NON-NLS-2$
				StoppedSessionSnapshot.recentSubagents(export, 2));
	}

	@Test
	@DisplayName("recentSubagents finds a dispatch whose tool name is in 'name' (the opencode 2.x export, build 113)")
	void recentSubagentsFromNameField() {
		// Shape copied from the build 112 batching export: name=subagent, no 'tool' field.
		String sub = "{'type':'tool','name':'subagent','state':{'status':'completed','input':{'agent':'%s'},'metadata':{'sessionID':'%s','status':'running'}}}"; //$NON-NLS-1$
		JsonNode export = json("{'messages':[" + message("Orchestrator", 1L, String.join(",", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				String.format(sub, "Developer", "ses_dev"), String.format(sub, "Reviewer", "ses_rev"))) + "]}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
		assertEquals(List.of(new StoppedSessionSnapshot.SubagentRef("ses_dev", "Developer"), //$NON-NLS-1$ //$NON-NLS-2$
				new StoppedSessionSnapshot.SubagentRef("ses_rev", "Reviewer")), //$NON-NLS-1$ //$NON-NLS-2$
				StoppedSessionSnapshot.recentSubagents(export, 2));
	}
}
