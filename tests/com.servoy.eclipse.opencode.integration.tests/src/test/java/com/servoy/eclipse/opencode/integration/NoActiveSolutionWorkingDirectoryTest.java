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

package com.servoy.eclipse.opencode.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.apache.tomcat.starter.ServletInstance;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.swt.widgets.Display;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servoy.eclipse.core.IDeveloperServoyModel;
import com.servoy.eclipse.core.ServoyModelManager;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.opencode.OpenCodeUtil;
import com.servoy.eclipse.opencode.integration.ServletCall.Reply;
import com.servoy.eclipse.opencode.tomcat.OpencodeChatServlet;
import com.servoy.eclipse.opencode.tomcat.ServicesProvider;

/**
 * SVY-21874: with no active solution Servoy AI works in the Eclipse workspace
 * root. Covers the real no-arg {@link OpenCodeUtil#resolveWorkingDirectory()}
 * and the servlet exactly as {@link ServicesProvider} wires it, through the
 * {@code /file} route, which is not behind the opencode readiness gate and so
 * needs no running opencode.
 */
class NoActiveSolutionWorkingDirectoryTest {
	private static final long SETTLE_MS = 60_000L;
	private static final Map<String, String> SAME_ORIGIN = Map.of("Host", "127.0.0.1:8183", "Sec-Fetch-Site",
			"same-origin", "Origin", "http://127.0.0.1:8183");
	private static final ObjectMapper JSON = new ObjectMapper();

	private IDeveloperServoyModel model;
	private ServoyProject previous;
	private Path probe;

	@BeforeEach
	void deactivateSolution() {
		model = ServoyModelManager.getServoyModelManager().getServoyModel();
		assertNotNull(model, "no Servoy model");
		previous = model.getActiveProject();
		if (previous != null) {
			model.setActiveProject(null, false);
			waitUntil(() -> model.getActiveProject() == null, "the active solution could not be deactivated");
		}
		assertNull(model.getActiveProject(), "a solution is still active");
	}

	@AfterEach
	void restore() throws Exception {
		if (probe != null)
			Files.deleteIfExists(probe);
		if (previous != null) {
			model.setActiveProject(previous, false);
			waitUntil(() -> model.getActiveProject() != null
					&& previous.getProject().getName().equals(model.getActiveProject().getProject().getName()), "the previously active solution was not restored");
		}
	}

	@Test
	@DisplayName("without an active solution the working directory is the Eclipse workspace root")
	void workingDirectoryIsWorkspaceRoot() {
		String expected = ResourcesPlugin.getWorkspace().getRoot().getLocation().toOSString();
		String actual = OpenCodeUtil.resolveWorkingDirectory();
		assertNotNull(actual, "no working directory without an active solution");
		assertEquals(Path.of(expected).toAbsolutePath().normalize(), Path.of(actual).toAbsolutePath().normalize());
		assertNull(OpenCodeUtil.getActiveProjectPath());
	}

	@Test
	@DisplayName("/file of the ServicesProvider servlet serves a workspace-root file without an active solution")
	void fileServedFromWorkspaceRoot() throws Exception {
		String name = "svy21874-probe-" + UUID.randomUUID() + ".txt";
		String text = "probe " + name + "\n";
		probe = workspaceRoot().resolve(name);
		Files.writeString(probe, text, StandardCharsets.UTF_8);

		Reply reply = getFile(name);
		assertEquals(200, reply.status, "GET /file: " + reply.body());
		JsonNode body = JSON.readTree(reply.body());
		assertEquals(text, body.path("content").asText());
		assertEquals(name, body.path("path").asText());
	}

	@Test
	@DisplayName("/file refuses the Eclipse .metadata folder of the workspace root without an active solution")
	void metadataForbidden() throws Exception {
		Reply reply = getFile(".metadata/.log");
		assertEquals(403, reply.status, "GET /file .metadata/.log: " + reply.body());
	}

	private static Path workspaceRoot() {
		return Path.of(ResourcesPlugin.getWorkspace().getRoot().getLocation().toOSString());
	}

	private static Reply getFile(String path) throws Exception {
		return ServletCall.call(providedServlet(), "GET", "/file", null, SAME_ORIGIN, Map.of("path", path));
	}

	private static OpencodeChatServlet providedServlet() {
		Set<ServletInstance> instances = new ServicesProvider().getServletInstances("");
		assertNotNull(instances, "ServicesProvider registers no servlet for the root context");
		assertEquals(1, instances.size(), "ServicesProvider servlets: " + instances);
		Object servlet = instances.iterator().next().getServletInstance();
		assertInstanceOf(OpencodeChatServlet.class, servlet, "unexpected servlet " + servlet);
		return (OpencodeChatServlet) servlet;
	}

	private static void waitUntil(BooleanSupplier condition, String message) {
		long deadline = System.currentTimeMillis() + SETTLE_MS;
		while (!condition.getAsBoolean()) {
			if (System.currentTimeMillis() > deadline)
				fail(message);
			Display display = Display.getCurrent();
			if (display != null) {
				while (display.readAndDispatch()) {
					// pump the UI events the (de)activation posts
				}
			}
			try {
				Thread.sleep(50);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				fail(message + " (interrupted)");
			}
		}
	}
}
