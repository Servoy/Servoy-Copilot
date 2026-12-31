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

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.junit.jupiter.api.Test;

/**
 * McpServerBuiltins creates the servers through E4 dependency injection. The injected classes
 * (ServoyScriptResolver, CodeAnalysisService, ...) must be creatable by the injector; without
 * their @Creatable annotation the server cannot be built and the MCP server list is empty.
 */
class ServoyIdeServerInjectionTest {

	@Test
	void theInjectorBuildsTheServerWithItsServices() {
		ServoyIdeServer server = ContextInjectionFactory.make(ServoyIdeServer.class, EclipseContextFactory.create());

		assertNotNull(server.servoyScriptResolver);
		assertNotNull(server.codeAnalysisService);
	}
}
