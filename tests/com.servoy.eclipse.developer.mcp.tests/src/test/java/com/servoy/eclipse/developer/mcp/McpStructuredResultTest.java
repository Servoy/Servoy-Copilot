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
package com.servoy.eclipse.developer.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.developer.mcp.McpServerFactory;
import com.servoy.eclipse.developer.mcp.McpToolResult;

import io.modelcontextprotocol.spec.McpSchema;

/**
 * Tests the structured part of a tool result and the central error envelope in {@link McpServerFactory}.
 */
public class McpStructuredResultTest {

	@SuppressWarnings("unchecked")
	private static Map<String, Object> diagnostic(Object structured) {
		Map<String, Object> envelope = (Map<String, Object>)structured;
		assertEquals("error", envelope.get("status"));
		return (Map<String, Object>)envelope.get("diagnostic");
	}

	@Test
	@DisplayName("a plain successful string has no structured part")
	void plainStringHasNoStructuredPart() {
		assertNull(McpServerFactory.structuredOf("# File Info\n- Lines: 3"));
		assertNull(McpServerFactory.structuredOf(null));
	}

	@Test
	@DisplayName("a JSON-object text is also returned as structured content; the text is unchanged")
	void jsonObjectTextIsStructured() {
		String json = "{ \"oldName\": \"a.png\", \"renamed\": true }";
		@SuppressWarnings("unchecked")
		Map<String, Object> structured = (Map<String, Object>)McpServerFactory.structuredOf(json);
		assertEquals("a.png", structured.get("oldName"));
		assertEquals(Boolean.TRUE, structured.get("renamed"));
		assertEquals(json, ((McpSchema.TextContent)McpServerFactory.toContents(json).get(0)).text());
		assertNull(McpServerFactory.structuredOf("{ not json"));
		assertNull(McpServerFactory.structuredOf("[1,2]"));
	}

	@Test
	@DisplayName("an Error: string yields an error envelope and the text part is unchanged")
	void errorStringYieldsEnvelope() {
		String text = "Error: Project not found: myproj";
		Map<String, Object> d = diagnostic(McpServerFactory.structuredOf(text));
		assertEquals("RESOURCE_NOT_FOUND", d.get("code"));
		assertEquals("Project not found: myproj", d.get("message"));
		assertEquals(Boolean.FALSE, d.get("retryable"));
		List<McpSchema.Content> contents = McpServerFactory.toContents(text);
		assertEquals(text, ((McpSchema.TextContent)contents.get(0)).text());
	}

	@Test
	@DisplayName("the older 'Error renaming ...' wording is also a returned failure; plain prose starting with Err is not")
	void olderErrorWordingYieldsEnvelope() {
		Map<String, Object> d = diagnostic(McpServerFactory.structuredOf("Error renaming media: boom"));
		assertEquals("INTERNAL_ERROR", d.get("code"));
		assertEquals("Error renaming media: boom", d.get("message"));
		assertNull(McpServerFactory.structuredOf("Errors found: 0"));
		assertNull(McpServerFactory.structuredOf("Errorless run"));
	}

	@Test
	@DisplayName("a structured McpToolResult passes its structured object through; text stays")
	void structuredResultPassesThrough() {
		Map<String, Object> data = Map.of("lineCount", 3);
		McpToolResult result = McpToolResult.withStructured("3 lines", data);
		assertSame(data, McpServerFactory.structuredOf(result));
		assertEquals("3 lines", ((McpSchema.TextContent)McpServerFactory.toContents(result).get(0)).text());
	}

	@Test
	@DisplayName("an McpToolResult whose text is an Error: gets the error envelope")
	void toolResultErrorGetsEnvelope() {
		Object structured = McpServerFactory.structuredOf(McpToolResult.text("Error: No active solution. Activate one."));
		assertEquals("NO_ACTIVE_SOLUTION", diagnostic(structured).get("code"));
	}

	@Test
	@DisplayName("error wording is classified into codes in one place")
	void classifiesWording() {
		assertEquals("INVALID_ARGUMENT", diagnostic(McpServerFactory.errorEnvelope("Error: searchValue parameter is required")).get("code"));
		assertEquals("RESOURCE_NOT_FOUND", diagnostic(McpServerFactory.errorEnvelope("Error: Form 'x' does not exist")).get("code"));
		assertEquals("RESOURCE_ALREADY_EXISTS", diagnostic(McpServerFactory.errorEnvelope("Error: Media 'a.css' already exists at the target name.")).get("code"));
		assertEquals("PRECONDITION_FAILED", diagnostic(McpServerFactory.errorEnvelope("Error: Cannot get editing solution")).get("code"));
		assertEquals("INTERNAL_ERROR", diagnostic(McpServerFactory.errorEnvelope("Error: boom")).get("code"));
	}

	@Test
	@DisplayName("full runtime wordings are classified, including the 'must ...' argument checks")
	void classifiesRuntimeWording() {
		assertEquals("RESOURCE_NOT_FOUND", code("Error: Form 'orders' not found in the active solution."));
		assertEquals("RESOURCE_NOT_FOUND", code("Error: No test named 'test_x' in the file."));
		assertEquals("INVALID_ARGUMENT", code("Error: mediaFileName must end in .css: a.txt"));
		assertEquals("INVALID_ARGUMENT", code("Error: testMethodName must not be empty."));
		assertEquals("INVALID_ARGUMENT", code("Error: oldName and newName are the same."));
		assertEquals("NO_ACTIVE_SOLUTION", code("Error: No active Servoy project found."));
		assertEquals("PRECONDITION_FAILED", code("Error: Tomcat web server is not running (port=-1)"));
		assertEquals("INTERNAL_ERROR", code("Error: Could not create database: boom"));
	}

	@Test
	@DisplayName("a timeout or an interrupted run is retryable; other errors are not")
	void retryable() {
		assertEquals(Boolean.TRUE, diagnostic(McpServerFactory.errorEnvelope("Error: Test run timed out after 60s")).get("retryable"));
		assertEquals(Boolean.TRUE, diagnostic(McpServerFactory.errorEnvelope("Error: activation interrupted.")).get("retryable"));
		assertEquals(Boolean.FALSE, diagnostic(McpServerFactory.errorEnvelope("Error: Form 'x' not found")).get("retryable"));
	}

	@Test
	@DisplayName("only an internal error or an invalid argument is a failed call (isError); expected answers are not")
	void onlyRealFailuresAreErrors() {
		assertTrue(McpServerFactory.isFailureEnvelope(McpServerFactory.errorEnvelope("Error: Could not create database: boom")));
		assertTrue(McpServerFactory.isFailureEnvelope(McpServerFactory.errorEnvelope("Error: searchValue parameter is required")));
		assertFalse(McpServerFactory.isFailureEnvelope(McpServerFactory.errorEnvelope("Error: Project not found: p")));
		assertFalse(McpServerFactory.isFailureEnvelope(McpServerFactory.errorEnvelope("Error: Media 'a' already exists at the target name.")));
		assertFalse(McpServerFactory.isFailureEnvelope(McpServerFactory.errorEnvelope("Error: Nothing to commit - no staged changes.")));
		assertFalse(McpServerFactory.isFailureEnvelope(McpServerFactory.errorEnvelope("Error: No active solution. Activate one.")));
		assertFalse(McpServerFactory.isFailureEnvelope(Map.of("lineCount", 3)));
		assertFalse(McpServerFactory.isFailureEnvelope(null));
	}

	private static Object code(String text) {
		return diagnostic(McpServerFactory.errorEnvelope(text)).get("code");
	}
}
