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

package com.servoy.eclipse.opencode;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.IConfigurationElement;
import org.eclipse.core.runtime.IExtensionRegistry;
import org.eclipse.core.runtime.Platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servoy.eclipse.model.util.ServoyLog;

/**
 * Builds, merges, and writes {@code opencode.json} from MCP endpoint
 * contributions.
 * <p>
 * The servers go under {@code mcp.servers} (opencode V2) or directly under
 * {@code mcp} (V1), depending on the shape of the existing {@code mcp} block;
 * existing urls are matched in both positions.
 * </p>
 * <p>
 * All methods are package-private static so they can be exercised from
 * {@code com.servoy.eclipse.opencode.tests} without an OSGi runtime.
 * </p>
 *
 * @author jcompagner
 * @since 2026.06
 */
public class McpConfigWriter {

	public static final String ENV_PORT = "MCP_PORT"; //$NON-NLS-1$
	public static final String ENV_TOKEN = "MCP_AUTH_TOKEN"; //$NON-NLS-1$
	public static final String SCHEMA_URL = "https://opencode.ai/config.json"; //$NON-NLS-1$

	private static final String EXTENSION_POINT_ID = "com.servoy.eclipse.opencode.mcpEndpoint"; //$NON-NLS-1$
	private static final String ELEMENT_ENDPOINT = "endpoint"; //$NON-NLS-1$
	private static final String ATTR_CLASS = "class"; //$NON-NLS-1$

	/**
	 * Test-only injection point. When non-{@code null}, {@link #collectProviders()}
	 * returns a copy of this list instead of querying the OSGi extension registry.
	 * Must be reset to {@code null} after each test to restore normal behaviour.
	 */
	// package-private for testing
	public static volatile List<IMcpEndpointProvider> testProvidersOverride = null;

	/** Collects all registered providers via the extension point registry. */
	public static List<IMcpEndpointProvider> collectProviders() {
		List<IMcpEndpointProvider> override = testProvidersOverride;
		if (override != null) {
			return new ArrayList<>(override);
		}
		List<IMcpEndpointProvider> providers = new ArrayList<>();
		IExtensionRegistry registry = Platform.getExtensionRegistry();
		if (registry == null) {
			return providers;
		}
		IConfigurationElement[] elements = registry.getConfigurationElementsFor(EXTENSION_POINT_ID);
		for (IConfigurationElement element : elements) {
			if (ELEMENT_ENDPOINT.equals(element.getName())) {
				try {
					Object obj = element.createExecutableExtension(ATTR_CLASS);
					if (obj instanceof IMcpEndpointProvider provider) {
						providers.add(provider);
					} else {
						ServoyLog.logError(
								"McpConfigWriter: contributed class does not implement IMcpEndpointProvider: " + //$NON-NLS-1$
										element.getAttribute(ATTR_CLASS),
								null);
					}
				} catch (Exception e) {
					ServoyLog.logError("McpConfigWriter: failed to instantiate endpoint provider: " + //$NON-NLS-1$
							element.getAttribute(ATTR_CLASS), e);
				}
			}
		}
		return providers;
	}

	/**
	 * Extracts the port number from a URL such as
	 * {@code http://localhost:8085/mcp/eclipse-ide}.
	 *
	 * @throws IllegalArgumentException if the URL has no explicit port
	 */
	public static int extractPort(String url) {
		try {
			URI uri = new URI(url);
			int port = uri.getPort();
			if (port < 0) {
				throw new IllegalArgumentException("URL has no explicit port: " + url); //$NON-NLS-1$
			}
			return port;
		} catch (URISyntaxException e) {
			throw new IllegalArgumentException("Invalid URL: " + url, e); //$NON-NLS-1$
		}
	}

	/**
	 * Derives the MCP server name from a URL by taking the last non-empty
	 * path segment. {@code ".../mcp/eclipse-ide"} → {@code "eclipse-ide"}.
	 */
	public static String serverNameFromUrl(String url) {
		try {
			URI uri = new URI(url);
			String path = uri.getPath();
			if (path == null || path.isEmpty()) {
				throw new IllegalArgumentException("URL has no path: " + url); //$NON-NLS-1$
			}
			// Remove trailing slash if present
			if (path.endsWith("/")) //$NON-NLS-1$
			{
				path = path.substring(0, path.length() - 1);
			}
			int lastSlash = path.lastIndexOf('/');
			if (lastSlash < 0 || lastSlash == path.length() - 1) {
				throw new IllegalArgumentException("Cannot derive server name from URL path: " + url); //$NON-NLS-1$
			}
			return path.substring(lastSlash + 1);
		} catch (URISyntaxException e) {
			throw new IllegalArgumentException("Invalid URL: " + url, e); //$NON-NLS-1$
		}
	}

	/**
	 * Builds the template URL by replacing the port with {@code {env:MCP_PORT}}.
	 * {@code "http://localhost:8085/mcp/eclipse-ide"}
	 * → {@code "http://localhost:{env:MCP_PORT}/mcp/eclipse-ide"}
	 */
	public static String templateUrl(String url) {
		int port = extractPort(url);
		return url.replace(":" + port + "/", ":{env:" + ENV_PORT + "}/"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	/**
	 * Builds the environment variable map for the given providers.
	 * Returns a map containing {@code MCP_PORT} and, if any provider returns
	 * a non-null auth token, {@code MCP_AUTH_TOKEN}.
	 *
	 * @return unmodifiable map; empty if {@code providers} is empty or all
	 *         return empty URL lists
	 */
	public static Map<String, String> buildEnvVars(List<IMcpEndpointProvider> providers) {
		if (providers.isEmpty()) {
			return Collections.emptyMap();
		}

		String port = null;
		String token = null;

		for (IMcpEndpointProvider provider : providers) {
			List<String> urls = provider.getUrls();
			if (urls != null) {
				for (String url : urls) {
					if (url != null && !url.isEmpty() && port == null) {
						try {
							port = String.valueOf(extractPort(url));
						} catch (IllegalArgumentException e) {
							ServoyLog.logError("McpConfigWriter: cannot extract port from URL: " + url, e); //$NON-NLS-1$
						}
					}
				}
			}
			if (token == null && provider.getAuthToken() != null) {
				token = provider.getAuthToken();
			}
		}

		if (port == null) {
			return Collections.emptyMap();
		}

		Map<String, String> envVars = new HashMap<>();
		envVars.put(ENV_PORT, port);
		if (token != null) {
			envVars.put(ENV_TOKEN, token);
		}
		return Collections.unmodifiableMap(envVars);
	}

	/**
	 * Whether {@code value} is a server entry written directly under {@code mcp}
	 * (the opencode V1 position): an object whose {@code type} is
	 * {@code "local"} or {@code "remote"}. Mirrors {@code isDirectLegacyMcp} in
	 * opencode's {@code normalizeMcp} ({@code packages/core/src/config/normalize.ts}).
	 *
	 * @param value a child of the {@code mcp} block, may be {@code null}
	 */
	static boolean isDirectLegacyServer(JsonNode value) {
		if (value == null || !value.isObject()) {
			return false;
		}
		String type = value.path("type").asText(); //$NON-NLS-1$
		return "local".equals(type) || "remote".equals(type); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * Returns the node new MCP servers are written into, following how
	 * opencode's {@code normalizeMcp} reads the {@code mcp} block:
	 * <ul>
	 * <li>{@code mcp.servers} is an object and not a V1 server: the V2 map
	 * {@code mcp.servers} (also for a mixed block that has flat V1 servers too);</li>
	 * <li>{@code mcp.servers} exists but is not an object: logged, and
	 * {@code mcp} itself so the user's value is not overwritten;</li>
	 * <li>a direct child of {@code mcp} is a V1 server (see
	 * {@link #isDirectLegacyServer(JsonNode)}, also one named {@code servers}):
	 * {@code mcp} itself (V1);</li>
	 * <li>otherwise (empty block, only {@code timeout} or other non-server keys):
	 * a new empty {@code mcp.servers} (V2).</li>
	 * </ul>
	 * The rules are checked in this order, so a non-object {@code mcp.servers} is
	 * reported before the block is scanned for V1 servers.
	 *
	 * @param mcp the {@code mcp} block of opencode.json
	 */
	static ObjectNode resolveTargetNode(ObjectNode mcp) {
		JsonNode servers = mcp.get("servers"); //$NON-NLS-1$
		if (servers != null && servers.isObject() && !isDirectLegacyServer(servers)) {
			return (ObjectNode)servers;
		}
		if (servers != null && !servers.isObject()) {
			ServoyLog.logError("McpConfigWriter: mcp.servers in opencode.json is not an object, writing the MCP servers directly under mcp"); //$NON-NLS-1$
			return mcp;
		}
		for (JsonNode child : mcp) {
			if (isDirectLegacyServer(child)) {
				return mcp;
			}
		}
		return mcp.putObject("servers"); //$NON-NLS-1$
	}

	/**
	 * Merges contributed endpoints into the opencode.json at {@code configFile}.
	 * Creates the file (and parent directories) if absent; merges into the
	 * existing content if present.
	 * <p>
	 * The servers are written in the shape the {@code mcp} block already uses
	 * (see {@link #resolveTargetNode(ObjectNode)}): under {@code mcp.servers}
	 * (opencode V2) when that map exists or the block is absent, empty or holds no
	 * servers, directly under {@code mcp} (V1) only when the block already holds V1
	 * servers. A mixed block gets new servers under {@code mcp.servers}; its flat
	 * entries are not moved. A contributed url already present in either position,
	 * under any name, is not added again. A contributed name already present with
	 * another url (e.g. an old hard-coded port) is replaced where it is.
	 * </p>
	 *
	 * @param providers  collected extension point contributions
	 * @param configFile target path, e.g.
	 *                   {@code ~/.servoy/opencode/opencode.json}
	 */
	public static void mergeConfig(List<IMcpEndpointProvider> providers, Path configFile) throws IOException {
		if (providers.isEmpty()) {
			return;
		}

		// Collect all contributed entries: serverName -> {templateUrl, authToken}
		Map<String, String[]> contributed = new LinkedHashMap<>();
		for (IMcpEndpointProvider provider : providers) {
			List<String> urls = provider.getUrls();
			if (urls == null)
				continue;
			String authToken = provider.getAuthToken();
			for (String url : urls) {
				if (url == null || url.isEmpty())
					continue;
				try {
					String serverName = serverNameFromUrl(url);
					String tmplUrl = templateUrl(url);
					contributed.put(serverName, new String[] { tmplUrl, authToken });
				} catch (IllegalArgumentException e) {
					ServoyLog.logError("McpConfigWriter: skipping invalid URL: " + url, e); //$NON-NLS-1$
				}
			}
		}

		if (contributed.isEmpty()) {
			return;
		}

		// Determine desired auth header value (same for all providers per spec)
		String desiredAuthHeader = null;
		for (String[] entry : contributed.values()) {
			if (entry[1] != null) {
				desiredAuthHeader = "Bearer {env:" + ENV_TOKEN + "}"; //$NON-NLS-1$ //$NON-NLS-2$
				break;
			}
		}

		ObjectMapper mapper = new ObjectMapper();
		mapper.enable(SerializationFeature.INDENT_OUTPUT);

		ObjectNode root;
		if (Files.exists(configFile)) {
			try {
				root = (ObjectNode)mapper.readTree(configFile.toFile());
			} catch (IOException e) {
				ServoyLog.logError("McpConfigWriter: cannot read existing opencode.json, will regenerate", e); //$NON-NLS-1$
				root = mapper.createObjectNode();
			}
		} else {
			root = mapper.createObjectNode();
		}

		if (!root.has("$schema")) root.put("$schema", SCHEMA_URL); //$NON-NLS-1$
		if (!root.has("mcp")) root.putObject("mcp"); //$NON-NLS-1$
		ObjectNode mcp = (ObjectNode)root.get("mcp"); //$NON-NLS-1$

		// V2 (mcp.servers) or V1 (directly under mcp), as the block already is
		ObjectNode target = resolveTargetNode(mcp);
		ObjectNode v2Servers = target != mcp ? target : null; // the V2 map mcp.servers, if the block has one

		// Collect all URL values already present, in the V1 and in the V2 position
		Set<String> existingUrls = new HashSet<>();
		for (JsonNode child : mcp) {
			if (isDirectLegacyServer(child)) existingUrls.add(child.path("url").asText()); //$NON-NLS-1$
		}
		if (v2Servers != null) {
			for (JsonNode child : v2Servers) {
				JsonNode urlNode = child.get("url"); //$NON-NLS-1$
				if (urlNode != null) existingUrls.add(urlNode.asText());
			}
		}

		for (Map.Entry<String, String[]> entry : contributed.entrySet()) {
			String serverName = entry.getKey();
			String tmplUrl = entry.getValue()[0];
			String authToken = entry.getValue()[1];

			if (existingUrls.contains(tmplUrl)) {
				continue; // URL already present under some name, nothing to do
			}

			ObjectNode server = mapper.createObjectNode();
			server.put("type", "remote"); //$NON-NLS-1$ //$NON-NLS-2$
			server.put("url", tmplUrl); //$NON-NLS-1$
			if (authToken != null && desiredAuthHeader != null) {
				server.putObject("headers").put("Authorization", desiredAuthHeader); //$NON-NLS-1$ //$NON-NLS-2$
			}
			// same name already present: replace it where it is, so a mixed block never gets it twice;
			// a name in both positions gets the same entry in both, so opencode sees no conflict
			boolean flatCopy = target != mcp && isDirectLegacyServer(mcp.get(serverName));
			if (!flatCopy || target.has(serverName)) {
				target.set(serverName, server);
			}
			if (flatCopy) {
				mcp.set(serverName, server.deepCopy());
			}
		}

		Path parent = configFile.getParent();
		if (parent != null && !Files.exists(parent)) {
			Files.createDirectories(parent);
		}
		Files.writeString(configFile, mapper.writeValueAsString(root), StandardCharsets.UTF_8);
	}

	/** Private constructor – static utility class. */
	private McpConfigWriter() {
	}
}
