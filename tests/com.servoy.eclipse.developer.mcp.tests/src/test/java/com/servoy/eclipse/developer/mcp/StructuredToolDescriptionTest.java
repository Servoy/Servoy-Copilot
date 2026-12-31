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
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.lang.reflect.Method;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.developer.mcp.annotations.Tool;
import com.servoy.eclipse.developer.mcp.servers.ServoyContextServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyDebugServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyDevServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyFormServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyI18nServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyGitServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyIdeServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyMediaServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyTestingServer;
import com.servoy.eclipse.developer.mcp.servers.ServoyWpmServer;

/**
 * Tools whose result is a JSON object are also returned as MCP structuredContent (see McpServerFactory); the
 * tool description must say so with a "Returns:" line, because the description is the only channel that
 * reaches the model in both direct calls and Code Mode.
 */
public class StructuredToolDescriptionTest {

	private static final List<Object[]> STRUCTURED_TOOLS = List.of(
		new Object[] { ServoyMediaServer.class, "media_rename" },
		new Object[] { ServoyMediaServer.class, "media_install_tokens" },
		new Object[] { ServoyFormServer.class, "getFormLayout" },
		new Object[] { ServoyDevServer.class, "syncDbiWithDatabase" },
		new Object[] { ServoyTestingServer.class, "getFormNavigationGraph" },
		new Object[] { ServoyTestingServer.class, "getNavigationPath" },
		new Object[] { ServoyTestingServer.class, "locateForm" },
		new Object[] { ServoyTestingServer.class, "getFormInteractiveElements" },
		new Object[] { ServoyWpmServer.class, "getComponentSpec" },
		new Object[] { ServoyWpmServer.class, "getComponentDocs" },
		new Object[] { ServoyGitServer.class, "gitStatus" },
		new Object[] { ServoyGitServer.class, "gitLog" },
		new Object[] { ServoyGitServer.class, "gitBranch" },
		new Object[] { ServoyGitServer.class, "gitTagList" },
		new Object[] { ServoyGitServer.class, "gitRemoteList" },
		new Object[] { ServoyGitServer.class, "gitStashList" },
		new Object[] { ServoyGitServer.class, "gitListRepositories" },
		new Object[] { ServoyIdeServer.class, "getFileInfo" },
		new Object[] { ServoyIdeServer.class, "readFileRanges" },
		new Object[] { ServoyIdeServer.class, "readFileContext" },
		new Object[] { ServoyIdeServer.class, "getFileOutline" },
		new Object[] { ServoyIdeServer.class, "findFiles" },
		new Object[] { ServoyIdeServer.class, "fileSearch" },
		new Object[] { ServoyIdeServer.class, "fileSearchRegExp" },
		new Object[] { ServoyIdeServer.class, "searchAndReplace" },
		new Object[] { ServoyDevServer.class, "getTarget" },
		new Object[] { ServoyDevServer.class, "listTables" },
		new Object[] { ServoyDevServer.class, "getTableInfo" },
		new Object[] { ServoyDevServer.class, "executeSQL" },
		new Object[] { ServoyDevServer.class, "listUsers" },
		new Object[] { ServoyDevServer.class, "getFormSecurity" },
		new Object[] { ServoyDevServer.class, "generateUUID" },
		new Object[] { ServoyDevServer.class, "listMenus" },
		new Object[] { ServoyDevServer.class, "getMenuStructure" },
		new Object[] { ServoyWpmServer.class, "searchPackages" },
		new Object[] { ServoyWpmServer.class, "getAvailableWebPackages" },
		new Object[] { ServoyWpmServer.class, "getInstalledPackages" },
		new Object[] { ServoyI18nServer.class, "i18n_listTables" },
		new Object[] { ServoyTestingServer.class, "listFormTests" },
		new Object[] { ServoyTestingServer.class, "listE2ETests" },
		new Object[] { ServoyContextServer.class, "listCachedResources" },
		new Object[] { ServoyDebugServer.class, "debugStatus" },
		new Object[] { ServoyIdeServer.class, "listProjects" },
		new Object[] { ServoyIdeServer.class, "getProjectLayout" },
		new Object[] { ServoyIdeServer.class, "getProjectProperties" },
		new Object[] { ServoyIdeServer.class, "getCompilationErrors" },
		new Object[] { ServoyIdeServer.class, "getClassOutline" },
		new Object[] { ServoyDebugServer.class, "debugGetVariables" },
		new Object[] { ServoyContextServer.class, "getFileHistory" },
		new Object[] { ServoyContextServer.class, "getCacheStats" },
		new Object[] { ServoyI18nServer.class, "i18n_searchMessages" },
		new Object[] { ServoyTestingServer.class, "findForm" },
		new Object[] { ServoyWpmServer.class, "getComponents" });

	@Test
	@DisplayName("every structured tool describes its return format with a Returns: line mentioning structuredContent")
	void structuredToolsDescribeTheirReturn() {
		for (Object[] entry : STRUCTURED_TOOLS) {
			Class< ? > server = (Class< ? >)entry[0];
			String name = (String)entry[1];
			String description = null;
			for (Method method : server.getMethods()) {
				Tool tool = method.getAnnotation(Tool.class);
				if (tool != null && tool.name().equals(name)) description = tool.description();
			}
			assertNotNull(description, "tool not found: " + name);
			assertTrue(description.contains("Returns:") && description.contains("structuredContent"),
				"description of " + name + " must have a 'Returns:' line that mentions structuredContent");
		}
	}
}
