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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.servoy.eclipse.developer.mcp.annotations.Tool;
import com.servoy.eclipse.developer.mcp.annotations.ToolParam;

/**
 * The MCP client builds the tool list from these annotations (see ToolExecutor), so a tool without a
 * description, or a parameter without a described {@link ToolParam}, reaches the model without the
 * text it needs. One check over every built-in server instead of one copy per server.
 */
class ToolDescriptionContractTest {

	static Stream<Class< ? >> servers() {
		return Arrays.stream(McpServerBuiltins.BUILT_IN_SERVER_CLASSES);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("servers")
	void everyToolAndParameterIsDescribed(Class< ? > server) {
		for (Method method : server.getDeclaredMethods()) {
			Tool tool = method.getAnnotation(Tool.class);
			if (tool == null) continue;
			assertFalse(tool.description().isBlank(), server.getSimpleName() + "." + method.getName() + ": the tool needs a description");
			for (Parameter parameter : method.getParameters()) {
				ToolParam param = parameter.getAnnotation(ToolParam.class);
				String where = server.getSimpleName() + "." + method.getName() + "(" + parameter.getName() + ")";
				assertNotNull(param, where + ": the parameter needs @ToolParam");
				assertFalse(param.description().isBlank(), where + ": @ToolParam needs a description");
			}
		}
	}
}
