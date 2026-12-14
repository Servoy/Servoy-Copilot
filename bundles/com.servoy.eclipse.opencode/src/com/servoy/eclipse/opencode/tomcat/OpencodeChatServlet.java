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

package com.servoy.eclipse.opencode.tomcat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.j2db.util.MimeTypes;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Backend-for-frontend (BFF) servlet for the Servoy AI chat UI.
 * <p>
 * Mounted at {@code /servoy_ai/*} on the Servoy Developer's embedded Tomcat.
 * Serves the Angular application shipped in the bundle under
 * {@code /webui-dist/} and proxies the opencode-cli HTTP + SSE API (running on
 * a loopback port) under {@code /servoy_ai/rest_api/**}. Routing everything
 * through a single same-origin servlet avoids the browser same-origin policy
 * (crucial for {@code EventSource}), and centralises project-directory
 * injection, the cold-start readiness gate, and any future auth header
 * injection.
 * </p>
 * <p>
 * Security: {@code GET /servoy_ai/file?path=} serves workspace text files
 * read-only through {@link WorkspaceFileReader} (the boundary lives there). The
 * proxy never lets a client choose the opencode directory (query param, header
 * and body {@code location} are always overwritten with the BFF value), never
 * forwards client {@code authorization}, and refuses every {@code fs} API path
 * ({@link #isBlockedApiPath}).
 * </p>
 * <p>
 * The servlet is constructed with suppliers so it can reach bundle runtime
 * state (the opencode port, readiness, the active project directory) without
 * relying on container no-arg instantiation.
 * </p>
 *
 * @author jcompagner
 * @since 2026.06
 */
public class OpencodeChatServlet extends HttpServlet {
	private static final long serialVersionUID = 1L;

	/** Servlet mount path (also the Angular base href). */
	public static final String BASE_PATH = "/servoy_ai";

	/** Sub-path under the mount reserved for the proxied opencode API. */
	static final String API_PREFIX = "/rest_api";

	/** BFF-owned read-only endpoint that reports the active Servoy solution name. */
	static final String SOLUTION_PATH = "/solution";

	/** BFF-owned read-only workspace file reader ({@link WorkspaceFileReader}). */
	static final String FILE_PATH = "/file";

	/** BFF-owned read-only Kiro credit snapshot (whitelisted numbers only). */
	static final String USAGE_PATH = "/usage";

	private static final String USAGE_UNAVAILABLE_JSON = "{\"available\":false}";

	private static final String JSON_UTF8 = "application/json;charset=UTF-8";
	private static final String FORBIDDEN_JSON = "{\"error\":\"forbidden\"}";

	/**
	 * Prefix opencode 2.x expects on every HTTP API path (e.g.
	 * {@code /api/session}). The front-end keeps using the stable
	 * {@link #API_PREFIX} paths; the servlet rewrites them to this upstream prefix
	 * so the Angular app stays version-agnostic.
	 */
	static final String UPSTREAM_API_PREFIX = "/api";

	/**
	 * Fixed HTTP basic-auth username opencode uses when
	 * {@code OPENCODE_SERVER_PASSWORD} is set (see opencode docs). The password is
	 * supplied per launch by {@link #passwordSupplier}.
	 */
	static final String SERVER_AUTH_USER = "opencode";

	/** Bundle-relative directory that holds the built Angular application. */
	private static final String WEBUI_DIST = "/webui-dist";

	/** SSE heartbeat comment interval. */
	private static final long SSE_HEARTBEAT_INTERVAL_MS = 20_000L;
	/**
	 * SSE stall timeout: if no upstream bytes are received within this window the
	 * upstream is torn down. Kept well above the heartbeat interval so a healthy
	 * but idle stream (kept alive by heartbeats) is never killed.
	 */
	private static final long SSE_STALL_TIMEOUT_MS = 120_000L;

	/** Pre-encoded SSE heartbeat comment written on each heartbeat tick. */
	private static final byte[] HEARTBEAT_BYTES = ":heartbeat\n\n".getBytes(StandardCharsets.UTF_8);

	/** Upstream connection timeout for proxied API requests. */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

	/** How long the readiness gate holds a request while opencode is starting. */
	private static final long READINESS_HOLD_MAX_MS = 6_000L;

	/**
	 * Request headers that must never be forwarded verbatim to the upstream (hop by
	 * hop or otherwise recomputed by the HTTP client).
	 */
	private static final Set<String> HOP_BY_HOP_REQUEST_HEADERS = Set.of("host", "connection", "keep-alive",
			"proxy-authenticate", "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade",
			"content-length", "accept-encoding");

	/**
	 * Response headers that must never be copied back to the client (hop by hop or
	 * content-encoding related, since we forward the decoded body).
	 */
	private static final Set<String> HOP_BY_HOP_RESPONSE_HEADERS = Set.of("connection", "keep-alive",
			"proxy-authenticate", "proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade",
			"content-length", "content-encoding");

	private final IntSupplier portSupplier;
	private final Supplier<String> serverPasswordSupplier;
	private final BooleanSupplier serverReadySupplier;
	private final transient WaitForServer waitForServer;
	private final Supplier<String> projectPathSupplier;
	private final transient java.util.function.Function<String, URL> resourceResolver;
	private final Supplier<String> solutionNameSupplier;
	private final Supplier<String> usageJsonSupplier;

	private transient WorkspaceFileReader fileReader = WorkspaceFileReader.createDefault();

	private transient volatile HttpClient httpClient;

	/**
	 * Shared, lazily created scheduler driving SSE heartbeats and stall detection
	 * for all active event streams. Daemon-threaded so it never blocks JVM
	 * shutdown.
	 */
	private transient volatile ScheduledExecutorService sseScheduler;

	/**
	 * Waits for the opencode server to become ready.
	 */
	@FunctionalInterface
	public interface WaitForServer {
		/**
		 * Blocks up to {@code timeoutMs} for the server to be ready.
		 *
		 * @return {@code true} if the server became ready within the timeout
		 */
		boolean waitForServer(long timeoutMs) throws InterruptedException;
	}

	/**
	 * @param portSupplier        resolves the opencode loopback port (lazily, per
	 *                            request, as it is only known after startup)
	 * @param serverPasswordSupplier resolves the opencode basic-auth password
	 *                            (lazily, as it is only known after the server
	 *                            launches), or {@code null} when unsecured
	 * @param serverReadySupplier whether the opencode server is ready now
	 * @param waitForServer       blocks until the server is ready (readiness gate)
	 * @param projectPathSupplier resolves the working directory: the active
	 *                            solution's directory, else the fallback
	 *                            (workspace root); {@code null} only when even
	 *                            the fallback cannot be resolved
	 * @param resourceResolver    resolves a bundle-relative resource path to a URL;
	 *                            the argument is the path (e.g.
	 *                            {@code /webui-dist/index.html})
	 */
	public OpencodeChatServlet(IntSupplier portSupplier, Supplier<String> serverPasswordSupplier,
			BooleanSupplier serverReadySupplier, WaitForServer waitForServer, Supplier<String> projectPathSupplier,
			java.util.function.Function<String, URL> resourceResolver) {
		this(portSupplier, serverPasswordSupplier, serverReadySupplier, waitForServer, projectPathSupplier,
				resourceResolver, () -> null);
	}

	/**
	 * Same as the 6-argument constructor, additionally taking the supplier of the
	 * active Servoy solution name served by {@code GET /solution}.
	 *
	 * @param solutionNameSupplier resolves the active solution name, or
	 *                             {@code null} if no solution is active
	 */
	public OpencodeChatServlet(IntSupplier portSupplier, Supplier<String> serverPasswordSupplier,
			BooleanSupplier serverReadySupplier, WaitForServer waitForServer, Supplier<String> projectPathSupplier,
			java.util.function.Function<String, URL> resourceResolver, Supplier<String> solutionNameSupplier) {
		this(portSupplier, serverPasswordSupplier, serverReadySupplier, waitForServer, projectPathSupplier,
				resourceResolver, solutionNameSupplier, () -> USAGE_UNAVAILABLE_JSON);
	}

	/**
	 * Same as the 7-argument constructor, additionally taking the supplier of the
	 * JSON answer of {@code GET /usage}. The servlet only sends what it returns.
	 *
	 * @param usageJsonSupplier resolves the whitelisted usage JSON
	 */
	public OpencodeChatServlet(IntSupplier portSupplier, Supplier<String> serverPasswordSupplier,
			BooleanSupplier serverReadySupplier, WaitForServer waitForServer, Supplier<String> projectPathSupplier,
			java.util.function.Function<String, URL> resourceResolver, Supplier<String> solutionNameSupplier,
			Supplier<String> usageJsonSupplier) {
		this.usageJsonSupplier = usageJsonSupplier;
		this.solutionNameSupplier = solutionNameSupplier;
		this.portSupplier = portSupplier;
		this.serverPasswordSupplier = serverPasswordSupplier;
		this.serverReadySupplier = serverReadySupplier;
		this.waitForServer = waitForServer;
		this.projectPathSupplier = projectPathSupplier;
		this.resourceResolver = resourceResolver;
	}

	// -----------------------------------------------------------------------
	// Route classification (package-visible for unit tests)
	// -----------------------------------------------------------------------

	/**
	 * @return {@code true} if the given path-info is exactly the BFF solution
	 *         endpoint ({@code /solution})
	 */
	public static boolean isSolutionRequest(String pathInfo) {
		return SOLUTION_PATH.equals(pathInfo);
	}

	/**
	 * @return {@code true} if the given path-info is exactly the BFF usage
	 *         endpoint ({@code /usage})
	 */
	public static boolean isUsageRequest(String pathInfo) {
		return USAGE_PATH.equals(pathInfo);
	}

	/**
	 * @return {@code true} if the given path-info targets the proxied opencode API
	 *         (i.e. starts with {@link #API_PREFIX})
	 */
	public static boolean isApiRequest(String pathInfo) {
		if (pathInfo == null)
			return false;
		return pathInfo.equals(API_PREFIX) || pathInfo.startsWith(API_PREFIX + "/");
	}

	/**
	 * Route classification only: {@code handleApi} itself detects the event stream
	 * on the normalised upstream target (see {@link #toSafeUpstreamPath}).
	 *
	 * @return {@code true} if the given path-info targets the opencode SSE event
	 *         stream ({@code /rest_api/event})
	 */
	public static boolean isEventStreamRequest(String pathInfo) {
		if (pathInfo == null)
			return false;
		return pathInfo.equals(API_PREFIX + "/event");
	}

	/**
	 * Strips the front-end {@link #API_PREFIX} from the servlet path-info and
	 * prepends the opencode 2.x {@link #UPSTREAM_API_PREFIX}, yielding the upstream
	 * opencode path (always starting with {@code /}). For example
	 * {@code /rest_api/session} maps to {@code /api/session} and bare
	 * {@code /rest_api} maps to {@code /api}.
	 * <p>
	 * Plain prefix mapping only, without normalisation or encoding.
	 * {@code handleApi} uses {@link #toSafeUpstreamPath} instead.
	 * </p>
	 */
	public static String toUpstreamPath(String pathInfo) {
		if (pathInfo == null)
			return UPSTREAM_API_PREFIX;
		String rest = pathInfo.substring(API_PREFIX.length());
		if (rest.isEmpty())
			return UPSTREAM_API_PREFIX;
		return UPSTREAM_API_PREFIX + rest;
	}

	/**
	 * The opencode-cli is directory-scoped; the BFF always injects the single
	 * Servoy project directory so the front-end never carries directory state.
	 *
	 * @param upstreamPath the path (may include an existing query string)
	 * @param directory    the project directory, or {@code null}
	 * @return the path with the directory query param ensured
	 */
	public static String injectDirectory(String upstreamPath, String directory) {
		int q = upstreamPath.indexOf('?');
		String path = q >= 0 ? upstreamPath.substring(0, q) : upstreamPath;
		String query = stripDirectoryParam(q >= 0 ? upstreamPath.substring(q + 1) : "");
		if (directory != null && !directory.isEmpty()) {
			String param = "directory=" + URLEncoder.encode(directory, StandardCharsets.UTF_8);
			query = query.isEmpty() ? param : query + "&" + param;
		}
		return query.isEmpty() ? path : path + "?" + query;
	}

	/**
	 * Removes every {@code directory} and {@code workspace} query parameter (name
	 * compared after percent-decoding, case-insensitive, any number of
	 * occurrences) so a client can never choose the opencode directory/workspace
	 * scope (the webui sends neither); other parameters keep their order.
	 *
	 * @return the remaining query (without leading {@code ?}), never {@code null}
	 */
	public static String stripDirectoryParam(String query) {
		if (query == null || query.isEmpty())
			return "";
		StringBuilder sb = new StringBuilder();
		for (String pair : query.split("&")) {
			if (pair.isEmpty())
				continue;
			int eq = pair.indexOf('=');
			String rawName = eq >= 0 ? pair.substring(0, eq) : pair;
			String name;
			try {
				name = java.net.URLDecoder.decode(rawName, StandardCharsets.UTF_8);
			} catch (IllegalArgumentException e) {
				name = rawName;
			}
			String trimmed = name.trim();
			if ("directory".equalsIgnoreCase(trimmed) || "workspace".equalsIgnoreCase(trimmed))
				continue;
			if (sb.length() > 0)
				sb.append('&');
			sb.append(pair);
		}
		return sb.toString();
	}

	/**
	 * @return {@code true} for the {@code rest_api/**} paths that must never be
	 *         proxied: any {@code fs} segment (opencode file system read/list/find/
	 *         write, which can reach outside the workspace) or a {@code .}/{@code ..}
	 *         segment
	 */
	public static boolean isBlockedApiPath(String pathInfo) {
		if (pathInfo == null || !isApiRequest(pathInfo))
			return false;
		for (String segment : pathInfo.substring(API_PREFIX.length()).split("/")) {
			if (segment.isEmpty())
				continue;
			if (segment.equalsIgnoreCase("fs") || segment.equals("..") || segment.equals(".")
					|| hasSuspiciousSegmentChar(segment))
				return true;
		}
		return false;
	}

	/**
	 * pathInfo is already percent-decoded once by the container, so a remaining
	 * {@code %}, a backslash or a control character means a double-encoded or
	 * otherwise smuggled segment (e.g. {@code %66s} for {@code fs}) that the
	 * upstream could decode a second time.
	 */
	private static boolean hasSuspiciousSegmentChar(String segment) {
		for (int i = 0; i < segment.length(); i++) {
			char c = segment.charAt(i);
			if (c == '%' || c == '\\' || c < 0x20 || c == 0x7F)
				return true;
		}
		return false;
	}

	/**
	 * Builds the upstream path from the (container-decoded) path-info: empty
	 * segments and a trailing slash are dropped, and every segment is
	 * percent-encoded so the result is interpreted exactly once by the upstream
	 * and cannot inject a query, fragment or a second decoding. The
	 * {@link #API_PREFIX} is replaced by {@link #UPSTREAM_API_PREFIX}.
	 */
	public static String toSafeUpstreamPath(String pathInfo) {
		StringBuilder sb = new StringBuilder(UPSTREAM_API_PREFIX);
		if (pathInfo == null || pathInfo.length() <= API_PREFIX.length())
			return sb.toString();
		for (String segment : pathInfo.substring(API_PREFIX.length()).split("/")) {
			if (!segment.isEmpty())
				sb.append('/').append(encodePathSegment(segment));
		}
		return sb.toString();
	}

	private static String encodePathSegment(String segment) {
		StringBuilder sb = new StringBuilder(segment.length() + 8);
		for (byte b : segment.getBytes(StandardCharsets.UTF_8)) {
			int c = b & 0xFF;
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.'
					|| c == '_' || c == '~' || c == ':' || c == '@') {
				sb.append((char) c);
			} else {
				sb.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
						.append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
			}
		}
		return sb.toString();
	}

	/** @return {@code true} if the given path-info is exactly the BFF file reader endpoint */
	public static boolean isFileRequest(String pathInfo) {
		return FILE_PATH.equals(pathInfo);
	}

	/**
	 * @return {@code false} for hop-by-hop headers, for the headers the BFF sets
	 *         itself ({@code x-opencode-directory}, {@code authorization}) and for
	 *         {@code x-opencode-workspace}, {@code cookie} and {@code origin}; a
	 *         client must never be able to supply these upstream (the webui uses
	 *         none of them)
	 */
	public static boolean isForwardableRequestHeader(String name) {
		if (name == null)
			return false;
		String lower = name.toLowerCase(Locale.ROOT);
		return !HOP_BY_HOP_REQUEST_HEADERS.contains(lower) && !"x-opencode-directory".equals(lower)
				&& !"x-opencode-workspace".equals(lower) && !"authorization".equals(lower) && !"cookie".equals(lower)
				&& !"origin".equals(lower);
	}

	/**
	 * Builds the {@code Authorization: Basic ...} header value for the opencode
	 * server from the {@link #SERVER_AUTH_USER} username and the supplied password,
	 * or {@code null} when no password is set (unsecured server).
	 */
	static String basicAuthHeader(String password) {
		if (password == null || password.isEmpty())
			return null;
		String credentials = SERVER_AUTH_USER + ":" + password;
		return "Basic " + java.util.Base64.getEncoder()
				.encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * True for the POST endpoints that carry the target directory in their JSON
	 * body ({@code location.directory}) instead of the query string. Unlike
	 * {@code session.list} - which reads {@code ?directory=} and is handled by
	 * {@link #injectDirectory} - opencode's {@code session.create} and
	 * {@code session.import} ignore the query/header and default a missing
	 * {@code location} to the server's own working directory. Without body
	 * injection a created session lands under opencode's state folder rather than
	 * the project, so it never matches the directory-scoped list and appears to
	 * vanish. See {@code packages/protocol/src/groups/session.ts} (create takes a
	 * {@code location} payload) and the handler default
	 * {@code ctx.payload.location ?? { directory: process.cwd() }}.
	 *
	 * @param upstreamPath the upstream path with the {@link #UPSTREAM_API_PREFIX},
	 *                     possibly with a query string
	 * @return {@code true} if a {@code location} should be ensured in the body
	 */
	public static boolean isBodyLocationEndpoint(String upstreamPath) {
		if (upstreamPath == null)
			return false;
		int q = upstreamPath.indexOf('?');
		String path = q >= 0 ? upstreamPath.substring(0, q) : upstreamPath;
		path = path.toLowerCase(Locale.ROOT);
		while (path.length() > 1 && path.endsWith("/"))
			path = path.substring(0, path.length() - 1);
		return path.equals(UPSTREAM_API_PREFIX + "/session")
				|| path.equals(UPSTREAM_API_PREFIX + "/experimental/session/import");
	}

	/**
	 * Ensures the JSON request body carries {@code "location":{"directory":...}}
	 * so directory-scoped POST endpoints (see {@link #isBodyLocationEndpoint})
	 * create their session under the active project rather than opencode's own
	 * working directory.
	 * <p>
	 * A client-supplied {@code location} is always replaced (the BFF directory is
	 * the only one that may reach opencode). An empty or blank body becomes a
	 * fresh object with just the location. A body that is not a JSON object, or
	 * does not parse, is returned unchanged.
	 *
	 * @param body      the original request body bytes (may be {@code null}/empty)
	 * @param directory the project directory to inject (must be non-empty)
	 * @return the body bytes with a location ensured, UTF-8 encoded
	 */
	public static byte[] ensureBodyLocation(byte[] body, String directory) {
		String json = (body == null || body.length == 0) ? "" : new String(body, StandardCharsets.UTF_8);
		if (json.trim().isEmpty()) {
			String locationMember = "\"location\":{\"directory\":\"" + jsonEscape(directory) + "\"}";
			return ("{" + locationMember + "}").getBytes(StandardCharsets.UTF_8);
		}
		try {
			com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
			com.fasterxml.jackson.databind.JsonNode node = mapper.readTree(json);
			if (node == null || !node.isObject())
				return body;
			com.fasterxml.jackson.databind.node.ObjectNode obj = (com.fasterxml.jackson.databind.node.ObjectNode) node;
			obj.putObject("location").put("directory", directory);
			return mapper.writeValueAsBytes(obj);
		} catch (IOException | RuntimeException e) {
			return body;
		}
	}

	/** Minimal JSON string escaping for the characters that occur in file paths. */
	public static String jsonEscape(String value) {
		StringBuilder sb = new StringBuilder(value.length() + 8);
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '\\' -> sb.append("\\\\");
				case '"' -> sb.append("\\\"");
				case '\n' -> sb.append("\\n");
				case '\r' -> sb.append("\\r");
				case '\t' -> sb.append("\\t");
				default -> {
					if (c < 0x20) {
						sb.append(String.format("\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
				}
			}
		}
		return sb.toString();
	}

	// -----------------------------------------------------------------------
	// HttpServlet entry points
	// -----------------------------------------------------------------------

	@Override
	protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
		String pathInfo = req.getPathInfo();
		if (isSolutionRequest(pathInfo)) {
			handleSolution(req, resp);
		} else if (isUsageRequest(pathInfo)) {
			handleUsage(req, resp);
		} else if (isFileRequest(pathInfo)) {
			handleFile(req, resp);
		} else if (isApiRequest(pathInfo)) {
			handleApi(req, resp, pathInfo);
		} else {
			serveStatic(req, resp, pathInfo);
		}
	}

	/** Replaces the file reader (tests only). */
	void setFileReader(WorkspaceFileReader reader) {
		this.fileReader = reader;
	}

	private static void sendJson(HttpServletRequest req, HttpServletResponse resp, int status, String json)
			throws IOException {
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		resp.setStatus(status);
		resp.setContentType(JSON_UTF8);
		resp.setHeader("Cache-Control", "no-store");
		resp.setHeader("X-Content-Type-Options", "nosniff");
		resp.setContentLength(bytes.length);
		if (!"HEAD".equalsIgnoreCase(req.getMethod())) {
			try (OutputStream out = resp.getOutputStream()) {
				out.write(bytes);
				out.flush();
			}
		}
	}

	/**
	 * @return {@code true} when Host is loopback and Sec-Fetch-Site/Origin (if
	 *         present) are same-origin: cheap DNS-rebinding / CSRF defence
	 */
	static boolean isSameOriginLoopbackRequest(String host, String secFetchSite, String origin) {
		if (host == null || host.isEmpty())
			return false;
		String hostName;
		if (host.startsWith("[")) {
			int end = host.indexOf(']');
			if (end < 0)
				return false;
			hostName = host.substring(0, end + 1);
		} else {
			int colon = host.indexOf(':');
			hostName = colon >= 0 ? host.substring(0, colon) : host;
		}
		hostName = hostName.toLowerCase(Locale.ROOT);
		if (!hostName.equals("127.0.0.1") && !hostName.equals("localhost") && !hostName.equals("[::1]"))
			return false;
		if (secFetchSite != null && !"same-origin".equalsIgnoreCase(secFetchSite.trim()))
			return false;
		if (origin != null) {
			int scheme = origin.indexOf("://");
			String authority = scheme >= 0 ? origin.substring(scheme + 3) : origin;
			if (!authority.equalsIgnoreCase(host))
				return false;
		}
		return true;
	}

	private void handleUsage(HttpServletRequest req, HttpServletResponse resp) throws IOException {
		String method = req.getMethod();
		if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
			resp.setHeader("Allow", "GET, HEAD");
			resp.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
			return;
		}
		if (!isSameOriginLoopbackRequest(req.getHeader("Host"), req.getHeader("Sec-Fetch-Site"),
				req.getHeader("Origin"))) {
			sendJson(req, resp, HttpServletResponse.SC_FORBIDDEN, FORBIDDEN_JSON);
			return;
		}
		String json = null;
		try {
			json = usageJsonSupplier.get();
		} catch (RuntimeException e) {
			safeLogInfo("OpencodeChatServlet: cannot resolve usage snapshot (" + e.getClass().getSimpleName() + ")");
		}
		sendJson(req, resp, HttpServletResponse.SC_OK, json == null || json.isEmpty() ? USAGE_UNAVAILABLE_JSON : json);
	}

	private void handleFile(HttpServletRequest req, HttpServletResponse resp) throws IOException {
		String method = req.getMethod();
		if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
			resp.setHeader("Allow", "GET, HEAD");
			resp.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
			return;
		}
		if (!isSameOriginLoopbackRequest(req.getHeader("Host"), req.getHeader("Sec-Fetch-Site"),
				req.getHeader("Origin"))) {
			sendJson(req, resp, HttpServletResponse.SC_FORBIDDEN, FORBIDDEN_JSON);
			return;
		}
		String root = null;
		try {
			root = projectPathSupplier.get();
		} catch (RuntimeException e) {
			try {
				ServoyLog.logError("OpencodeChatServlet: cannot resolve active project for file reader", e);
			} catch (Throwable t) { // NOSONAR logging failure is intentionally ignored
				// ignored on purpose
			}
		}
		if (root == null || root.isEmpty()) {
			sendJson(req, resp, HttpServletResponse.SC_CONFLICT, "{\"error\":\"no_active_solution\"}");
			return;
		}
		String[] values = req.getParameterValues("path");
		if (values == null || values.length != 1 || values[0] == null || values[0].replace(" ", "").isEmpty()) {
			// only spaces count as blank: control chars (tab, NUL) are a FORBIDDEN path, decided by the reader
			sendJson(req, resp, HttpServletResponse.SC_BAD_REQUEST, "{\"error\":\"bad_request\"}");
			return;
		}
		WorkspaceFileReader.Result result = fileReader.read(root, values[0]);
		switch (result.getStatus()) {
			case OK -> sendJson(req, resp, HttpServletResponse.SC_OK,
					"{\"path\":\"" + jsonEscape(result.getPath()) + "\",\"name\":\"" + jsonEscape(result.getName())
							+ "\",\"size\":" + result.getSize() + ",\"modified\":" + result.getModified()
							+ ",\"content\":\"" + jsonEscape(result.getContent()) + "\"}");
			case BAD_REQUEST -> sendJson(req, resp, HttpServletResponse.SC_BAD_REQUEST, "{\"error\":\"bad_request\"}");
			case FORBIDDEN -> sendJson(req, resp, HttpServletResponse.SC_FORBIDDEN, FORBIDDEN_JSON);
			case NOT_FOUND -> sendJson(req, resp, HttpServletResponse.SC_NOT_FOUND, "{\"error\":\"not_found\"}");
			case TOO_LARGE -> sendJson(req, resp, 413, "{\"error\":\"too_large\"}");
			case BINARY -> sendJson(req, resp, 415, "{\"error\":\"binary\"}");
			default -> sendJson(req, resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "{\"error\":\"read_failed\"}");
		}
		if (result.getStatus() != WorkspaceFileReader.Status.OK) {
			safeLogInfo("OpencodeChatServlet: file request " + result.getStatus() + " for " + sanitizeForLog(values[0]));
		}
	}

	private static String sanitizeForLog(String value) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < value.length() && sb.length() < 200; i++) {
			char c = value.charAt(i);
			sb.append(c < 0x20 || c == 0x7F ? '?' : c);
		}
		return sb.toString();
	}

	private void handleSolution(HttpServletRequest req, HttpServletResponse resp) throws IOException {
		if (!"GET".equalsIgnoreCase(req.getMethod()) && !"HEAD".equalsIgnoreCase(req.getMethod())) {
			resp.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
			return;
		}
		String name = null;
		try {
			name = solutionNameSupplier.get();
		} catch (RuntimeException e) {
			ServoyLog.logError("OpencodeChatServlet: cannot resolve active solution name", e);
		}
		String json = name == null ? "{\"name\":null}" : "{\"name\":\"" + jsonEscape(name) + "\"}";
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		resp.setStatus(HttpServletResponse.SC_OK);
		resp.setContentType("application/json;charset=UTF-8");
		resp.setHeader("Cache-Control", "no-store");
		resp.setContentLength(bytes.length);
		if (!"HEAD".equalsIgnoreCase(req.getMethod())) {
			try (OutputStream out = resp.getOutputStream()) {
				out.write(bytes);
				out.flush();
			}
		}
	}

	// -----------------------------------------------------------------------
	// Static asset serving (Angular dist with SPA fallback)
	// -----------------------------------------------------------------------

	private void serveStatic(HttpServletRequest req, HttpServletResponse resp, String pathInfo) throws IOException {
		if (!"GET".equalsIgnoreCase(req.getMethod()) && !"HEAD".equalsIgnoreCase(req.getMethod())) {
			resp.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
			return;
		}

		String assetPath = normalizeAssetPath(pathInfo);
		URL resource = resolveResource(WEBUI_DIST + assetPath);
		boolean spaFallback = false;
		if (resource == null) {
			// SPA deep-link support: unknown non-asset paths fall back to index.html.
			resource = resolveResource(WEBUI_DIST + "/index.html");
			spaFallback = true;
		}
		if (resource == null) {
			resp.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}

		String contentType = MimeTypes.guessContentTypeFromName(spaFallback ? "index.html" : assetPath);
		if (contentType == null && !spaFallback && assetPath.endsWith(".woff2"))
			contentType = "font/woff2";
		if (contentType != null)
			resp.setContentType(contentType);

		// Long-cache hashed assets; never cache index.html so new builds are picked up.
		if (!spaFallback && isHashedAsset(assetPath)) {
			resp.setHeader("Cache-Control", "public, max-age=31536000, immutable");
		} else {
			resp.setHeader("Cache-Control", "no-cache");
		}

		URLConnection uc = resource.openConnection();
		int length = uc.getContentLength();
		if (length >= 0)
			resp.setContentLength(length);
		try (InputStream in = uc.getInputStream(); OutputStream out = resp.getOutputStream()) {
			in.transferTo(out);
			out.flush();
		}
	}

	/**
	 * Maps a servlet path-info to a bundle asset path. An empty or root path-info
	 * (i.e. the app root) resolves to {@code /index.html}.
	 */
	public static String normalizeAssetPath(String pathInfo) {
		if (pathInfo == null || pathInfo.isEmpty() || "/".equals(pathInfo)) {
			return "/index.html";
		}
		// Normalize away any traversal and ensure a single leading slash.
		String cleaned = URI.create("/").resolve(pathInfo.startsWith("/") ? pathInfo.substring(1) : pathInfo)
				.normalize().getPath();
		if (!cleaned.startsWith("/"))
			cleaned = "/" + cleaned;
		if (cleaned.contains(".."))
			return "/index.html";
		return cleaned;
	}

	/**
	 * A hashed asset carries an 8+ hex chunk before its extension (e.g.
	 * main-AB12CD34.js).
	 */
	public static boolean isHashedAsset(String assetPath) {
		return assetPath.matches(".*-[0-9A-Za-z]{8,}\\.[a-zA-Z0-9]+$");
	}

	private URL resolveResource(String bundlePath) {
		return resourceResolver != null ? resourceResolver.apply(bundlePath) : null;
	}

	// -----------------------------------------------------------------------
	// API proxy
	// -----------------------------------------------------------------------

	private void handleApi(HttpServletRequest req, HttpServletResponse resp, String pathInfo) throws IOException {
		if (isBlockedApiPath(pathInfo)) {
			sendJson(req, resp, HttpServletResponse.SC_FORBIDDEN, FORBIDDEN_JSON);
			return;
		}
		// Readiness gate: hold the request briefly while opencode is starting
		// rather than 503-ing immediately (avoids client backoff storms).
		if (!serverReadySupplier.getAsBoolean()) {
			boolean ready = false;
			try {
				ready = waitForServer.waitForServer(READINESS_HOLD_MAX_MS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			if (!ready) {
				resp.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
				resp.setContentType("application/json");
				resp.getWriter().write("{\"restarting\":true}");
				return;
			}
		}

		String directory = projectPathSupplier.get();
		if (directory == null || directory.isEmpty()) {
			resp.setStatus(HttpServletResponse.SC_CONFLICT);
			resp.setContentType("application/json");
			resp.getWriter().write("{\"error\":\"no active solution\"}");
			return;
		}

		int port = portSupplier.getAsInt();
		if (port <= 0) {
			// Port not resolved yet (server not started) - fail clearly instead of
			// building an invalid upstream URL with a -1 port.
			resp.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
			resp.setContentType("application/json");
			resp.getWriter().write("{\"restarting\":true}");
			return;
		}
		String upstreamPath = injectDirectory(toSafeUpstreamPath(pathInfo) + queryString(req), directory);
		URI target;
		try {
			target = new URI("http", null, "127.0.0.1", port, null, null, null).resolve(upstreamPath);
		} catch (URISyntaxException | IllegalArgumentException e) {
			sendJson(req, resp, HttpServletResponse.SC_BAD_REQUEST, "{\"error\":\"bad_request\"}");
			return;
		}

		if (UPSTREAM_API_PREFIX.concat("/event").equals(target.getRawPath())) {
			forwardSse(req, resp, target, directory);
		} else {
			forwardRequest(req, resp, target, directory);
		}
	}

	private static String queryString(HttpServletRequest req) {
		String q = req.getQueryString();
		// a raw '#' would start a fragment and swallow the BFF directory param appended later
		return q != null && !q.isEmpty() ? "?" + q.replace("#", "%23") : "";
	}

	/** Logging must never break a request, also when the OSGi logging service is unavailable. */
	private static void safeLogInfo(String message) {
		try {
			ServoyLog.logInfo(message);
		} catch (Throwable t) { // NOSONAR logging failure is intentionally ignored
			// ignored on purpose
		}
	}

	private void forwardRequest(HttpServletRequest req, HttpServletResponse resp, URI target, String directory)
			throws IOException {
		HttpRequest.Builder builder = HttpRequest.newBuilder(target).timeout(Duration.ofMinutes(4));

		byte[] body = readBody(req);
		String method = req.getMethod().toUpperCase(Locale.ROOT);
		// session.create / session.import read their target directory from the JSON
		// body (location.directory), not the query/header the proxy injects, so
		// splice it in - otherwise the session lands under opencode's own working
		// directory and never matches the directory-scoped session list.
		if ("POST".equals(method) && directory != null && !directory.isEmpty()
				&& isBodyLocationEndpoint(target.getRawPath())) {
			body = ensureBodyLocation(body, directory);
		}
		if ("GET".equals(method) || "HEAD".equals(method) || body == null || body.length == 0) {
			builder.method(method, BodyPublishers.noBody());
		} else {
			builder.method(method, BodyPublishers.ofByteArray(body));
		}

		copyRequestHeaders(req, builder);
		// opencode-cli also accepts a directory header; inject it alongside the
		// query param so directory-scoping is unconditional.
		builder.setHeader("x-opencode-directory", directory);
		builder.setHeader("accept-encoding", "identity");
		String auth = basicAuthHeader(serverPasswordSupplier != null ? serverPasswordSupplier.get() : null);
		if (auth != null)
			builder.setHeader("authorization", auth);

		HttpResponse<InputStream> upstream;
		try {
			upstream = client().send(builder.build(), BodyHandlers.ofInputStream());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			resp.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
			return;
		} catch (IOException e) {
			resp.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
			resp.setContentType("application/json");
			resp.getWriter().write("{\"error\":\"opencode service unavailable\"}");
			return;
		}

		resp.setStatus(upstream.statusCode());
		copyResponseHeaders(upstream, resp);
		try (InputStream in = upstream.body(); OutputStream out = resp.getOutputStream()) {
			in.transferTo(out);
			out.flush();
		}
	}

	// -----------------------------------------------------------------------
	// SSE streaming
	// -----------------------------------------------------------------------

	private void forwardSse(HttpServletRequest req, HttpServletResponse resp, URI target, String directory) {
		AsyncContext async = req.startAsync();
		// The async context itself does not time out; the pump's own stall deadline
		// and the client-disconnect AsyncListener manage the lifecycle.
		async.setTimeout(0);

		Thread pump = new Thread(() -> pumpSse(async, resp, target, directory), "opencode-sse-" + target.getPort());
		pump.setDaemon(true);
		pump.start();
	}

	private void pumpSse(AsyncContext async, HttpServletResponse resp, URI target, String directory) {
		// Guards teardown so it runs exactly once regardless of which path triggers it
		// (normal end, upstream error, client disconnect, stall, or heartbeat failure).
		AtomicBoolean closed = new AtomicBoolean(false);
		// Last time we successfully observed activity from the upstream; used by the
		// stall watchdog to tear down a wedged (silent) upstream.
		long[] lastActivity = { System.currentTimeMillis() };
		// Serialises writes to the single response output stream between the pump
		// thread (data) and the scheduler thread (heartbeats).
		Object writeLock = new Object();

		CompletableFuture<HttpResponse<InputStream>> upstreamFuture;
		try {
			HttpRequest.Builder sseBuilder = HttpRequest.newBuilder(target).timeout(Duration.ofDays(1))
					.setHeader("accept", "text/event-stream").setHeader("cache-control", "no-cache")
					.setHeader("x-opencode-directory", directory);
			String auth = basicAuthHeader(serverPasswordSupplier != null ? serverPasswordSupplier.get() : null);
			if (auth != null)
				sseBuilder.setHeader("authorization", auth);
			HttpRequest request = sseBuilder.GET().build();
			upstreamFuture = client().sendAsync(request, BodyHandlers.ofInputStream());
		} catch (RuntimeException e) {
			ServoyLog.logError("OpencodeChatServlet: SSE upstream request build failed for " + target, e);
			safeComplete(async);
			return;
		}

		// Tears down everything once: cancels the upstream future (breaking a parked
		// blocking read), closes the upstream body, and completes the async context.
		Runnable teardown = () -> {
			if (!closed.compareAndSet(false, true))
				return;
			upstreamFuture.cancel(true);
			upstreamFuture.thenAccept(r -> {
				try {
					r.body().close();
				} catch (IOException ignored) {
					// upstream already closed
				}
			});
			safeComplete(async);
		};

		// When the client disconnects (or the async context errors/times out), Tomcat
		// fires this listener; tearing down cancels the upstream and unblocks the pump.
		async.addListener(new AsyncListener() {
			@Override
			public void onComplete(AsyncEvent event) {
				// Also tear down here, not just set closed: if the container completes
				// the async context on a client disconnect without firing onError, the
				// pump's blocking upstream read would otherwise stay parked until the
				// stall watchdog fires (up to SSE_STALL_TIMEOUT_MS later). teardown is
				// idempotent (guarded by compareAndSet) and safeComplete tolerates an
				// already-completed context, so running it on every completion path is
				// safe and releases the upstream immediately.
				teardown.run();
			}

			@Override
			public void onTimeout(AsyncEvent event) {
				teardown.run();
			}

			@Override
			public void onError(AsyncEvent event) {
				teardown.run();
			}

			@Override
			public void onStartAsync(AsyncEvent event) {
				// no-op
			}
		});

		HttpResponse<InputStream> upstream;
		try {
			upstream = upstreamFuture.join();
		} catch (CancellationException | CompletionException e) {
			// Cancelled (client already gone) or connection failed - normal for SSE.
			teardown.run();
			return;
		}

		ScheduledFuture<?> heartbeat = null;
		try {
			resp.setStatus(upstream.statusCode());
			resp.setContentType("text/event-stream");
			resp.setHeader("Cache-Control", "no-cache");
			resp.setHeader("Connection", "keep-alive");
			resp.setHeader("X-Accel-Buffering", "no");

			ServletOutputStream out = resp.getOutputStream();
			resp.flushBuffer();

			// Independent heartbeat + stall watchdog. Heartbeats keep the connection
			// alive during idle periods; a heartbeat write that fails (client gone)
			// tears everything down, as does an upstream that goes silent past the
			// stall deadline.
			heartbeat = scheduler().scheduleWithFixedDelay(() -> {
				if (closed.get())
					return;
				if (System.currentTimeMillis() - lastActivity[0] > SSE_STALL_TIMEOUT_MS) {
					teardown.run();
					return;
				}
				try {
					synchronized (writeLock) {
						out.write(HEARTBEAT_BYTES);
						out.flush();
					}
				} catch (IOException e) {
					// Client disconnected - discovered on the heartbeat write.
					teardown.run();
				}
			}, SSE_HEARTBEAT_INTERVAL_MS, SSE_HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS);

			byte[] buffer = new byte[8192];
			try (InputStream in = upstream.body()) {
				int read;
				while (!closed.get() && (read = in.read(buffer)) != -1) {
					if (read > 0) {
						synchronized (writeLock) {
							out.write(buffer, 0, read);
							out.flush();
						}
						lastActivity[0] = System.currentTimeMillis();
					}
				}
			}
		} catch (IOException e) {
			// Client disconnected or upstream dropped - normal for SSE.
		} finally {
			if (heartbeat != null)
				heartbeat.cancel(false);
			teardown.run();
		}
	}

	private static void safeComplete(AsyncContext async) {
		try {
			async.complete();
		} catch (RuntimeException ignored) {
			// async already completed
		}
	}

	// -----------------------------------------------------------------------
	// Header / body helpers
	// -----------------------------------------------------------------------

	private static byte[] readBody(HttpServletRequest req) throws IOException {
		try (InputStream in = req.getInputStream()) {
			return in.readAllBytes();
		}
	}

	private static void copyRequestHeaders(HttpServletRequest req, HttpRequest.Builder builder) {
		java.util.Enumeration<String> names = req.getHeaderNames();
		if (names == null)
			return;
		while (names.hasMoreElements()) {
			String name = names.nextElement();
			if (!isForwardableRequestHeader(name))
				continue;
			java.util.Enumeration<String> values = req.getHeaders(name);
			while (values.hasMoreElements()) {
				try {
					builder.header(name, values.nextElement());
				} catch (IllegalArgumentException ignored) {
					// restricted header - skip
				}
			}
		}
	}

	private static void copyResponseHeaders(HttpResponse<InputStream> upstream, HttpServletResponse resp) {
		upstream.headers().map().forEach((name, values) -> {
			if (HOP_BY_HOP_RESPONSE_HEADERS.contains(name.toLowerCase(Locale.ROOT)))
				return;
			for (String value : values) {
				resp.addHeader(name, value);
			}
		});
	}

	private HttpClient client() {
		HttpClient c = httpClient;
		if (c == null) {
			synchronized (this) {
				c = httpClient;
				if (c == null) {
					// Pin to HTTP/1.1: opencode-cli serves cleartext HTTP/1.1 and
					// does not support the HTTP/2 (h2c) upgrade the JDK client
					// attempts by default. With the default (HTTP_2) version every
					// request that carries a body (POST /session, /prompt_async, ...)
					// hangs until it times out, while bodyless GETs happen to succeed.
					// Forcing 1.1 avoids the failed upgrade handshake entirely.
					c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT_TIMEOUT)
							.build();
					httpClient = c;
				}
			}
		}
		return c;
	}

	private ScheduledExecutorService scheduler() {
		ScheduledExecutorService s = sseScheduler;
		if (s == null) {
			synchronized (this) {
				s = sseScheduler;
				if (s == null) {
					ThreadFactory tf = r -> {
						Thread t = new Thread(r, "opencode-sse-heartbeat");
						t.setDaemon(true);
						return t;
					};
					s = Executors.newSingleThreadScheduledExecutor(tf);
					sseScheduler = s;
				}
			}
		}
		return s;
	}

	@Override
	public void destroy() {
		ScheduledExecutorService s = sseScheduler;
		if (s != null) {
			s.shutdownNow();
			sseScheduler = null;
		}
		super.destroy();
	}
}
