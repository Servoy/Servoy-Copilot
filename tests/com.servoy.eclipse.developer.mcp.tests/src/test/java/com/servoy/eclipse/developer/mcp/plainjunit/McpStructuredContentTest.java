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
package com.servoy.eclipse.developer.mcp.plainjunit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.developer.mcp.McpServerFactory;
import com.servoy.eclipse.developer.mcp.McpToolResult;
import com.servoy.eclipse.developer.mcp.annotations.Tool;
import com.servoy.eclipse.developer.mcp.servers.ServoyFormServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyI18nServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyMediaServer;

import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * SVY-21784: a tool that opts in with {@code @Tool(structuredJson = true)} returns its JSON text ALSO as MCP
 * {@code structuredContent}, with the text part unchanged. Anything that is not exactly one JSON object stays
 * text-only, and {@code isError} is never set on this path.
 */
class McpStructuredContentTest
{
	private static final String JSON = "{ \"oldName\": \"a.css\", \"newName\": \"b.css\", \"renamed\": true }";

	private static String textOf(CallToolResult result)
	{
		assertEquals(1, result.content().size(), "the text part is always present, once");
		return assertInstanceOf(McpSchema.TextContent.class, result.content().get(0)).text();
	}

	@Test
	@DisplayName("opt-in tool with a JSON object -> structuredContent set, text part byte-identical")
	void optedIn_jsonObject_structuredAndTextUnchanged()
	{
		CallToolResult result = McpServerFactory.buildSuccessResult(JSON, true);

		assertEquals(JSON, textOf(result), "the prose/JSON text is unchanged, so text-only clients see no difference");
		Map< ? , ? > structured = assertInstanceOf(Map.class, result.structuredContent());
		assertEquals("a.css", structured.get("oldName"));
		assertEquals("b.css", structured.get("newName"));
		assertEquals(Boolean.TRUE, structured.get("renamed"), "JSON types survive: a boolean stays a boolean");
		assertFalse(Boolean.TRUE.equals(result.isError()), "a successful call is never flagged as an error");
	}

	@Test
	@DisplayName("tool that did not opt in -> no structuredContent even for a JSON object")
	void notOptedIn_noStructuredContent()
	{
		CallToolResult result = McpServerFactory.buildSuccessResult(JSON, false);

		assertEquals(JSON, textOf(result));
		assertNull(result.structuredContent(), "default is off: existing tools return exactly what they did before");
	}

	private static Map< ? , ? > diagnosticOf(CallToolResult result)
	{
		Map< ? , ? > structured = assertInstanceOf(Map.class, result.structuredContent(), "an error carries structuredContent");
		assertEquals("error", structured.get("status"));
		return assertInstanceOf(Map.class, structured.get("diagnostic"));
	}

	@Test
	@DisplayName("an 'Error: ...' result -> status error + diagnostic, text unchanged, isError still false")
	void errorText_structuredDiagnostic_isErrorStaysFalse()
	{
		String text = "Error: Solution 'x' not found. Available solutions: [a, b]";
		CallToolResult result = McpServerFactory.buildSuccessResult(text, true);

		assertEquals(text, textOf(result), "the prose is byte-identical, so every existing consumer is unaffected");
		Map< ? , ? > diagnostic = diagnosticOf(result);
		assertEquals("RESOURCE_NOT_FOUND", diagnostic.get("code"));
		assertEquals("Solution 'x' not found. Available solutions: [a, b]", diagnostic.get("message"),
			"the message is the prose without the 'Error: ' prefix");
		assertEquals(Boolean.FALSE, diagnostic.get("retryable"));
		assertFalse(Boolean.TRUE.equals(result.isError()),
			"isError is deliberately NOT set: that is a separate step with its own consumer impact");
	}

	@Test
	@DisplayName("diagnostic code: already exists, not found, and the INTERNAL_ERROR fallback")
	void errorText_codeClassification()
	{
		assertEquals("RESOURCE_ALREADY_EXISTS", diagnosticOf(
			McpServerFactory.buildSuccessResult("Error: Media 'b.css' already exists at the target name.", true)).get("code"));
		assertEquals("RESOURCE_NOT_FOUND", diagnosticOf(
			McpServerFactory.buildSuccessResult("Error: No media found with folder prefix 'x/' in solution 's'.", true)).get("code"));
		assertEquals("INTERNAL_ERROR", diagnosticOf(
			McpServerFactory.buildSuccessResult("Error: boom", true)).get("code"), "unclassified wording never invents a specific code");
		Map< ? , ? > noPrefix = diagnosticOf(McpServerFactory.buildSuccessResult("Error renaming media: disk full", true));
		assertEquals("Error renaming media: disk full", noPrefix.get("message"), "a text with a different 'Error...' prefix is kept whole");
	}

	@Test
	@DisplayName("a tool that did not opt in gets no diagnostic for an 'Error: ...' result")
	void errorText_notOptedIn_noDiagnostic()
	{
		CallToolResult result = McpServerFactory.buildSuccessResult("Error: Solution 'x' not found.", false);

		assertEquals("Error: Solution 'x' not found.", textOf(result));
		assertNull(result.structuredContent());
	}

	@Test
	@DisplayName("a JSON array, malformed JSON, and an object followed by text are all text-only")
	void notExactlyOneObject_staysTextOnly()
	{
		for (String text : List.of("[1,2,3]", "{ \"a\": ", "{ \"a\": 1 } trailing words", "plain prose", "Nothing to commit.", ""))
		{
			CallToolResult result = McpServerFactory.buildSuccessResult(text, true);
			assertEquals(text, textOf(result), "text unchanged for: " + text);
			assertNull(result.structuredContent(), "no structuredContent for: " + text);
		}
	}

	@Test
	@DisplayName("null result -> empty text, no structuredContent, no exception")
	void nullResult_emptyText()
	{
		CallToolResult result = McpServerFactory.buildSuccessResult(null, true);

		assertEquals("", textOf(result));
		assertNull(result.structuredContent());
	}

	@Test
	@DisplayName("McpToolResult with JSON text and an image -> structuredContent plus the text and image parts")
	void toolResultWithImage_structuredAndImageKept()
	{
		CallToolResult result = McpServerFactory.buildSuccessResult(McpToolResult.withImage(JSON, "Zm9v", "image/png"), true);

		assertEquals(2, result.content().size(), "text part then image part, as before");
		assertInstanceOf(McpSchema.TextContent.class, result.content().get(0));
		assertInstanceOf(McpSchema.ImageContent.class, result.content().get(1));
		assertNotNull(result.structuredContent(), "the text of an McpToolResult is structured too");
	}

	@Test
	@DisplayName("parameter and no-active-solution failures get their own codes")
	void errorText_parameterAndActiveSolutionCodes()
	{
		assertEquals("INVALID_PARAMETER", diagnosticOf(
			McpServerFactory.buildSuccessResult("Error: searchValue parameter is required", true)).get("code"));
		assertEquals("INVALID_PARAMETER", diagnosticOf(
			McpServerFactory.buildSuccessResult("Error: viewportWidth must be an integer number of pixels, got 'x'.", true)).get("code"));
		assertEquals("INVALID_PARAMETER", diagnosticOf(
			McpServerFactory.buildSuccessResult("Error: action 'hover' requires a targetSelector.", true)).get("code"));
		assertEquals("NO_ACTIVE_SOLUTION", diagnosticOf(
			McpServerFactory.buildSuccessResult("Error: No active solution. Activate a solution first.", true)).get("code"));
		assertEquals("RESOURCE_NOT_FOUND", diagnosticOf(
			McpServerFactory.buildSuccessResult("Error: Table 't' not found in server 's'", true)).get("code"),
			"'not found' still wins over the parameter wording");
		assertEquals("RESOURCE_NOT_FOUND", diagnosticOf(McpServerFactory.buildSuccessResult(
			"Error: Form 'orders' was not found in the active solution 'crm' or its modules.", true)).get("code"),
			"getFormLayout's missing-form message");
	}

	@Test
	@DisplayName("a getFormLayout-style JSON envelope is structured; a prose result is text only")
	void jsonEnvelopeStructured_proseTextOnly()
	{
		CallToolResult envelope = McpServerFactory.buildSuccessResult(
			"{ \"form\": \"orders\", \"elementCount\": 12, \"htmlFile\": \"/tmp/x.html\" }", true);
		assertEquals("orders", assertInstanceOf(Map.class, envelope.structuredContent()).get("form"));

		CallToolResult prose = McpServerFactory.buildSuccessResult("I18N-compatible tables (1):\n\n  - server: a, table: b\n", true);
		assertNull(prose.structuredContent(), "a prose listing is not JSON, so it stays text only");
		CallToolResult success = McpServerFactory.buildSuccessResult("Success: i18n table set to 'db:/a/b' on solution 's'", true);
		assertNull(success.structuredContent(), "'Success: ...' is not an error and not JSON");
	}

	@Test
	@DisplayName("the pilot servers (media, form, i18n) have opted in; the annotation default is off")
	void pilotServersHaveOptedIn() throws Exception
	{
		for (Class< ? > server : List.of(ServoyMediaServer.class, ServoyFormServer.class, ServoyI18nServer.class))
		{
			int tools = 0;
			for (Method method : server.getDeclaredMethods())
			{
				Tool tool = method.getAnnotation(Tool.class);
				if (tool != null)
				{
					assertTrue(tool.structuredJson(), tool.name() + " in " + server.getSimpleName() + " is part of the pilot");
					tools++;
				}
			}
			assertTrue(tools > 0, server.getSimpleName() + " has tools");
		}
		assertTrue(Tool.class.getMethod("structuredJson").getDefaultValue() instanceof Boolean b && !b,
			"the annotation default is off, so every other server is unchanged");
		for (Method method : com.servoy.eclipse.developer.mcp.servers.ServoyGitServer.class.getDeclaredMethods())
		{
			Tool tool = method.getAnnotation(Tool.class);
			if (tool != null) assertFalse(tool.structuredJson(), tool.name() + " is not converted yet");
		}
	}
}
