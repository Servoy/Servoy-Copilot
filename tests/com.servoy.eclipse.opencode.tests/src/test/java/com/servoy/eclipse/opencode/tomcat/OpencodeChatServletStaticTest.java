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

import static com.servoy.eclipse.opencode.tomcat.FileCall.fakeRequest;
import static com.servoy.eclipse.opencode.tomcat.FileCall.fakeResponse;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.opencode.tomcat.FileCall.Reply;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Behavioural tests for the static-asset serving branch of
 * {@link OpencodeChatServlet#service} ({@code GET}/{@code HEAD} of the bundled
 * Angular app): the method guard, the hashed-asset / no-cache cache policy, the
 * SPA fallback to {@code index.html}, the {@code 404} when nothing (not even
 * index) resolves, and the byte-exact stream copy.
 * <p>
 * The servlet resolves resources through an injected
 * {@code Function<String,URL>}; the tests point that at real files on disk in a
 * temp "dist" folder, so no OSGi bundle or Tomcat container is involved. The
 * HTTP request/response are the mocks of {@link FileCall}, which record the
 * response bytes.
 * </p>
 *
 * @author generated
 * @since 2026.06
 */
class OpencodeChatServletStaticTest {
	private Path distRoot;

	@BeforeEach
	void createDist() throws IOException {
		distRoot = Files.createTempDirectory("opencode-dist-");
	}

	@AfterEach
	void cleanupDist() throws IOException {
		if (distRoot != null) {
			Files.walk(distRoot).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				} catch (IOException ignored) {
					// best effort temp cleanup
				}
			});
		}
	}

	/** Writes a file under {@code /webui-dist/<rel>} and returns its path. */
	private File writeAsset(String rel, byte[] content) throws IOException {
		// The servlet asks for "/webui-dist/<asset>"; mirror that layout under the
		// temp root so the resolver can map the request path to a real file.
		File f = new File(distRoot.toFile(), "webui-dist" + rel);
		f.getParentFile().mkdirs();
		try (FileOutputStream out = new FileOutputStream(f)) {
			out.write(content);
		}
		return f;
	}

	/** A resolver that maps "/webui-dist/..." bundle paths onto the temp dist root. */
	private Function<String, URL> fileResolver() {
		return bundlePath -> {
			File f = new File(distRoot.toFile(), bundlePath.startsWith("/") ? bundlePath.substring(1) : bundlePath);
			if (!f.isFile())
				return null;
			try {
				return f.toURI().toURL();
			} catch (Exception e) {
				return null;
			}
		};
	}

	private OpencodeChatServlet servlet(Function<String, URL> resolver) {
		IntSupplier port = () -> 5000;
		Supplier<String> noPassword = () -> null;
		BooleanSupplier ready = () -> true;
		OpencodeChatServlet.WaitForServer wait = timeout -> true;
		Supplier<String> projectPath = () -> "/home/proj";
		return new OpencodeChatServlet(port, noPassword, ready, wait, projectPath, resolver);
	}

	private static void service(OpencodeChatServlet s, HttpServletRequest req, HttpServletResponse resp)
			throws ServletException, IOException {
		// OpencodeChatServlet overrides the protected service(HttpServletRequest, HttpServletResponse),
		// so this test, in the same package, calls it directly.
		s.service(req, resp);
	}

	// ----- tests ------------------------------------------------------------

	@Nested
	class MethodGuard {
		@Test
		@DisplayName("POST to a static path is 405 Method Not Allowed")
		void postIsMethodNotAllowed() throws Exception {
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/index.html", "POST"), fakeResponse(cap));
			assertEquals(HttpServletResponse.SC_METHOD_NOT_ALLOWED, cap.errorStatus);
		}

		@Test
		@DisplayName("HEAD is allowed (not 405) and still resolves the asset")
		void headIsAllowed() throws Exception {
			writeAsset("/index.html", "<html></html>".getBytes(StandardCharsets.UTF_8));
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/", "HEAD"), fakeResponse(cap));
			assertAll(() -> assertEquals(-1, cap.errorStatus, "HEAD must not be rejected as 405"),
					() -> assertEquals(HttpServletResponse.SC_OK, cap.status));
		}
	}

	@Nested
	class AssetServing {
		@Test
		@DisplayName("root path serves index.html byte-for-byte with no-cache")
		void rootServesIndex() throws Exception {
			byte[] html = "<html><body>hi</body></html>".getBytes(StandardCharsets.UTF_8);
			writeAsset("/index.html", html);
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/", "GET"), fakeResponse(cap));
			assertAll(() -> assertArrayEquals(html, cap.bytes.toByteArray(), "index body must be copied verbatim"),
					() -> assertEquals("no-cache", cap.headers.get("Cache-Control"),
							"index.html must never be long-cached"),
					() -> assertEquals(html.length, cap.contentLength));
		}

		@Test
		@DisplayName("a content-hashed asset is served with the immutable long-cache header")
		void hashedAssetLongCached() throws Exception {
			byte[] js = "console.log(1)".getBytes(StandardCharsets.UTF_8);
			writeAsset("/main-ABCD1234.js", js);
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/main-ABCD1234.js", "GET"), fakeResponse(cap));
			assertAll(() -> assertArrayEquals(js, cap.bytes.toByteArray()),
					() -> assertEquals("public, max-age=31536000, immutable", cap.headers.get("Cache-Control"),
							"a hashed asset should be immutably cached"));
		}

		@Test
		@DisplayName("a non-hashed asset is served with no-cache")
		void nonHashedAssetNoCache() throws Exception {
			writeAsset("/favicon.ico", new byte[] { 1, 2, 3, 4 });
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/favicon.ico", "GET"), fakeResponse(cap));
			assertEquals("no-cache", cap.headers.get("Cache-Control"));
		}
	}

	@Nested
	class SpaFallback {
		@Test
		@DisplayName("an unknown deep-link path falls back to index.html (SPA routing)")
		void deepLinkFallsBackToIndex() throws Exception {
			byte[] html = "<html>app</html>".getBytes(StandardCharsets.UTF_8);
			writeAsset("/index.html", html);
			// no file for /session/abc - must fall back to index.html
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/session/abc", "GET"), fakeResponse(cap));
			assertAll(() -> assertArrayEquals(html, cap.bytes.toByteArray(), "SPA fallback must serve index.html"),
					() -> assertEquals("no-cache", cap.headers.get("Cache-Control"),
							"the SPA fallback is index.html, which must not be long-cached even for a hashed-looking URL"));
		}

		@Test
		@DisplayName("even a hashed-looking unknown path falls back to index.html with no-cache")
		void hashedLookingMissingFallsBack() throws Exception {
			byte[] html = "<html>app</html>".getBytes(StandardCharsets.UTF_8);
			writeAsset("/index.html", html);
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/missing-DEADBEEF12.js", "GET"), fakeResponse(cap));
			assertAll(() -> assertArrayEquals(html, cap.bytes.toByteArray()),
					() -> assertEquals("no-cache", cap.headers.get("Cache-Control")));
		}
	}

	@Nested
	class NotFound {
		@Test
		@DisplayName("404 when neither the asset nor index.html resolves")
		void noIndexNoAssetIs404() throws Exception {
			// empty dist: nothing resolves, not even index.html
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/anything.js", "GET"), fakeResponse(cap));
			assertEquals(HttpServletResponse.SC_NOT_FOUND, cap.errorStatus);
		}

		@Test
		@DisplayName("a null resource resolver yields 404 (no resources available at all)")
		void nullResolverIs404() throws Exception {
			OpencodeChatServlet s = servlet(p -> null);
			Reply cap = new Reply();
			service(s, fakeRequest("/", "GET"), fakeResponse(cap));
			assertAll(() -> assertEquals(HttpServletResponse.SC_NOT_FOUND, cap.errorStatus),
					() -> assertNull(cap.contentType, "no content-type should be set when nothing is served"));
		}
	}

	@Nested
	class TraversalNeutralized {
		@Test
		@DisplayName("a path-traversal attempt is neutralized and served from index.html, never escaping the root")
		void traversalServesIndex() throws Exception {
			byte[] html = "<html>safe</html>".getBytes(StandardCharsets.UTF_8);
			writeAsset("/index.html", html);
			OpencodeChatServlet s = servlet(fileResolver());
			Reply cap = new Reply();
			service(s, fakeRequest("/../../etc/passwd", "GET"), fakeResponse(cap));
			// normalizeAssetPath() collapses the traversal to /index.html, so the SPA
			// index is served and no file outside the dist root is ever reachable.
			assertArrayEquals(html, cap.bytes.toByteArray(),
					"a traversal path must resolve to index.html, not an out-of-root file");
		}
	}
}
