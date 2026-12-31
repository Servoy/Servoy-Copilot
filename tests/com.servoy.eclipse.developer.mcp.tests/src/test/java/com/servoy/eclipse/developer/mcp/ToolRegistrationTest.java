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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.servoy.eclipse.developer.mcp.annotations.Tool;
import com.servoy.eclipse.developer.mcp.servers.ServoyDebugServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyDevServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyTestingServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyWpmServer;

/**
 * Tools are found at runtime through the {@link Tool} annotation (see ToolExecutor). Removing the
 * annotation, or renaming the tool, still compiles but the MCP client loses the tool. This lists the
 * tools that no other test names, so none of them disappears silently.
 */
class ToolRegistrationTest {

	static Stream<Arguments> tools() {
		return Stream.of(
			Arguments.of(ServoyDebugServer.class, "executeInRunningClient"),
			Arguments.of(ServoyWpmServer.class, "installPackage"),
			Arguments.of(ServoyWpmServer.class, "uninstallPackage"),
			Arguments.of(ServoyTestingServer.class, "testForm"),
			Arguments.of(ServoyTestingServer.class, "showAndTest"),
			Arguments.of(ServoyTestingServer.class, "generateFormSpec"),
			Arguments.of(ServoyTestingServer.class, "runJsUnitTests"),
			Arguments.of(ServoyTestingServer.class, "showFormInBrowser"),
			Arguments.of(ServoyTestingServer.class, "screenshotForm"),
			Arguments.of(ServoyTestingServer.class, "checkNGClientStatus"),
			Arguments.of(ServoyTestingServer.class, "createTestFile"),
			Arguments.of(ServoyTestingServer.class, "addTestMethod"),
			Arguments.of(ServoyTestingServer.class, "generateTestCases"),
			Arguments.of(ServoyTestingServer.class, "analyzeCodeForTesting"),
			Arguments.of(ServoyTestingServer.class, "executeTestSetup"),
			Arguments.of(ServoyTestingServer.class, "executeTestTeardown"),
			Arguments.of(ServoyTestingServer.class, "generateCypressE2ETest"),
			Arguments.of(ServoyTestingServer.class, "testE2E"),
			Arguments.of(ServoyTestingServer.class, "showAndTestE2E"),
			Arguments.of(ServoyTestingServer.class, "runAllFormTests"),
			Arguments.of(ServoyDevServer.class, "createSolution"),
			Arguments.of(ServoyDevServer.class, "createServer"),
			Arguments.of(ServoyDevServer.class, "addColumn"),
			Arguments.of(ServoyDevServer.class, "createTable"),
			Arguments.of(ServoyDevServer.class, "createMenu"),
			Arguments.of(ServoyDevServer.class, "createMenuItem"),
			Arguments.of(ServoyDevServer.class, "updateMenu"),
			Arguments.of(ServoyDevServer.class, "updateMenuItem"),
			Arguments.of(ServoyDevServer.class, "deleteMenu"),
			Arguments.of(ServoyDevServer.class, "deleteMenuItem"));
	}

	@ParameterizedTest(name = "{0} {1}")
	@MethodSource("tools")
	void toolIsRegistered(Class< ? > server, String toolName) {
		boolean found = Arrays.stream(server.getMethods()).map(m -> m.getAnnotation(Tool.class))
			.anyMatch(tool -> tool != null && toolName.equals(tool.name()));
		assertTrue(found, server.getSimpleName() + " must have a '" + toolName + "' tool");
	}
}
