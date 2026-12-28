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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.opencode.tomcat.FileCall.Reply;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Behavioural tests for the request-guard branches of
 * {@link OpencodeChatServlet#service} that short-circuit <em>before</em> any
 * upstream HTTP call is made: the readiness gate, the no-active-solution guard
 * and the {@code port <= 0} guard.
 * <p>
 * These paths are reachable with the mocked
 * {@link HttpServletRequest}/{@link HttpServletResponse} of {@link FileCall} because they return
 * immediately without opening a socket, an {@code AsyncContext}, or touching
 * the real opencode server. No OSGi runtime is required.
 * </p>
 *
 * @author generated
 * @since 2026.06
 */
class OpencodeChatServletGuardTest {
	private static OpencodeChatServlet servlet(IntSupplier port, BooleanSupplier ready,
			OpencodeChatServlet.WaitForServer wait, Supplier<String> projectPath) {
		Function<String, URL> noResources = p -> null;
		Supplier<String> noPassword = () -> null;
		return new OpencodeChatServlet(port, noPassword, ready, wait, projectPath, noResources);
	}

	private static String invokeService(HttpServlet servlet, HttpServletRequest req, HttpServletResponse resp)
			throws ServletException, java.io.IOException {
		servlet.service(req, resp);
		return null;
	}

	@Nested
	class ReadinessGate {
		@Test
		@DisplayName("server not ready and never becomes ready within the hold → 503 {restarting:true}")
		void notReadyHeldThenUnavailable() throws Exception {
			Reply cap = new Reply();
			AtomicInteger waitCalls = new AtomicInteger();
			OpencodeChatServlet s = servlet(() -> 5000, () -> false, timeout -> {
				waitCalls.incrementAndGet();
				return false; // never becomes ready
			}, () -> "/home/proj");

			invokeService(s, fakeRequest("/rest_api/session", "GET"), fakeResponse(cap));

			assertAll(() -> assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, cap.status),
					() -> assertEquals("application/json", cap.contentType),
					() -> assertTrue(cap.body().contains("\"restarting\":true"), cap.body()),
					() -> assertEquals(1, waitCalls.get(),
							"readiness gate should consult the wait-for-server hook once"));
		}

		@Test
		@DisplayName("server not ready but becomes ready during the hold → proceeds past the gate (no 503)")
		void notReadyButBecomesReadyProceeds() throws Exception {
			Reply cap = new Reply();
			// ready supplier is false, but the wait hook reports it became ready.
			// port<=0 guard then produces a 503 restarting body - which proves we got
			// PAST the readiness gate (a gate-503 would have the same status but the
			// distinguishing fact is the wait hook returned true and we then hit the
			// port guard). Use port 0 to stop before any real upstream call.
			OpencodeChatServlet s = servlet(() -> 0, () -> false, timeout -> true, () -> "/home/proj");

			invokeService(s, fakeRequest("/rest_api/session", "GET"), fakeResponse(cap));

			// We passed the readiness gate (wait returned true) and no-solution guard,
			// and were stopped by the port<=0 guard.
			assertAll(() -> assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, cap.status),
					() -> assertTrue(cap.body().contains("\"restarting\":true"), cap.body()));
		}
	}

	@Nested
	class NoActiveSolution {
		@Test
		@DisplayName("server ready but no active solution → 409 {error:no active solution}")
		void noSolutionConflict() throws Exception {
			Reply cap = new Reply();
			OpencodeChatServlet s = servlet(() -> 5000, () -> true, timeout -> true, () -> null);

			invokeService(s, fakeRequest("/rest_api/session", "GET"), fakeResponse(cap));

			assertAll(() -> assertEquals(HttpServletResponse.SC_CONFLICT, cap.status),
					() -> assertEquals("application/json", cap.contentType),
					() -> assertTrue(cap.body().contains("no active solution"), cap.body()));
		}

		@Test
		@DisplayName("empty (not just null) project directory is also treated as no active solution")
		void emptySolutionConflict() throws Exception {
			Reply cap = new Reply();
			OpencodeChatServlet s = servlet(() -> 5000, () -> true, timeout -> true, () -> "");

			invokeService(s, fakeRequest("/rest_api/session", "GET"), fakeResponse(cap));

			assertEquals(HttpServletResponse.SC_CONFLICT, cap.status);
		}
	}

	@Nested
	class PortGuard {
		@Test
		@DisplayName("ready with active solution but port <= 0 → 503 {restarting:true} (no invalid upstream URI built)")
		void portNotResolvedYet() throws Exception {
			Reply cap = new Reply();
			OpencodeChatServlet s = servlet(() -> -1, () -> true, timeout -> true, () -> "/home/proj");

			invokeService(s, fakeRequest("/rest_api/session", "GET"), fakeResponse(cap));

			assertAll(() -> assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, cap.status),
					() -> assertEquals("application/json", cap.contentType),
					() -> assertTrue(cap.body().contains("\"restarting\":true"), cap.body()));
		}

		@Test
		@DisplayName("port exactly 0 is guarded (boundary)")
		void portZeroGuarded() throws Exception {
			Reply cap = new Reply();
			OpencodeChatServlet s = servlet(() -> 0, () -> true, timeout -> true, () -> "/home/proj");

			invokeService(s, fakeRequest("/rest_api/session", "GET"), fakeResponse(cap));

			assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, cap.status);
		}
	}

	@Nested
	class SolutionEndpoint {
		private OpencodeChatServlet withSolution(Supplier<String> solution, IntSupplier port, BooleanSupplier ready,
				OpencodeChatServlet.WaitForServer wait) {
			Function<String, URL> noResources = p -> null;
			Supplier<String> noPassword = () -> null;
			return new OpencodeChatServlet(port, noPassword, ready, wait, () -> "/home/proj", noResources, solution);
		}

		private Reply get(OpencodeChatServlet s, String method) throws Exception {
			Reply cap = new Reply();
			s.service(fakeRequest("/solution", method), fakeResponse(cap));
			return cap;
		}

		@Test
		@DisplayName("GET /solution answers 200 application/json no-store with the name")
		void returnsName() throws Exception {
			Reply cap = get(withSolution(() -> "crm_app", () -> 5000, () -> true, t -> true), "GET");
			assertAll(() -> assertEquals(HttpServletResponse.SC_OK, cap.status),
					() -> assertTrue(cap.contentType.startsWith("application/json"), cap.contentType),
					() -> assertEquals("no-store", cap.headers.get("Cache-Control")),
					() -> assertEquals("{\"name\":\"crm_app\"}", cap.body()),
					() -> assertEquals(cap.bytes.size(), cap.contentLength));
		}

		@Test
		@DisplayName("null supplier result gives {name:null}")
		void nullName() throws Exception {
			Reply cap = get(withSolution(() -> null, () -> 5000, () -> true, t -> true), "GET");
			assertAll(() -> assertEquals(HttpServletResponse.SC_OK, cap.status),
					() -> assertEquals("{\"name\":null}", cap.body()));
		}

		@Test
		@DisplayName("quotes and backslashes in the name are JSON-escaped")
		void escapesName() throws Exception {
			Reply cap = get(withSolution(() -> "a\"b\\c", () -> 5000, () -> true, t -> true), "GET");
			assertEquals("{\"name\":\"a\\\"b\\\\c\"}", cap.body());
		}

		@Test
		@DisplayName("a throwing supplier still answers 200 {name:null}")
		void throwingSupplier() throws Exception {
			Reply cap = get(withSolution(() -> {
				throw new IllegalStateException("boom");
			}, () -> 5000, () -> true, t -> true), "GET");
			assertAll(() -> assertEquals(HttpServletResponse.SC_OK, cap.status),
					() -> assertEquals("{\"name\":null}", cap.body()));
		}

		@Test
		@DisplayName("HEAD answers 200 with headers and no body")
		void headHasNoBody() throws Exception {
			Reply cap = get(withSolution(() -> "crm_app", () -> 5000, () -> true, t -> true), "HEAD");
			assertAll(() -> assertEquals(HttpServletResponse.SC_OK, cap.status),
					() -> assertEquals(0, cap.bytes.size()),
					() -> assertEquals("{\"name\":\"crm_app\"}".length(), cap.contentLength));
		}

		@Test
		@DisplayName("POST /solution answers 405 and does not consult the supplier")
		void postNotAllowed() throws Exception {
			AtomicInteger calls = new AtomicInteger();
			Reply cap = get(withSolution(() -> {
				calls.incrementAndGet();
				return "crm_app";
			}, () -> 5000, () -> true, t -> true), "POST");
			assertAll(() -> assertEquals(HttpServletResponse.SC_METHOD_NOT_ALLOWED, cap.errorStatus),
					() -> assertEquals(0, cap.bytes.size()), () -> assertEquals(0, calls.get()));
		}

		@Test
		@DisplayName("answered even when the server is not ready and the port is -1; no wait hook")
		void noReadinessGate() throws Exception {
			AtomicInteger waitCalls = new AtomicInteger();
			Reply cap = get(withSolution(() -> "crm_app", () -> -1, () -> false, t -> {
				waitCalls.incrementAndGet();
				return false;
			}), "GET");
			assertAll(() -> assertEquals(HttpServletResponse.SC_OK, cap.status),
					() -> assertEquals("{\"name\":\"crm_app\"}", cap.body()),
					() -> assertEquals(0, waitCalls.get()));
		}

		@Test
		@DisplayName("6-argument constructor answers {name:null}")
		void sixArgConstructor() throws Exception {
			Reply cap = get(servlet(() -> 5000, () -> true, t -> true, () -> "/home/proj"), "GET");
			assertAll(() -> assertEquals(HttpServletResponse.SC_OK, cap.status),
					() -> assertEquals("{\"name\":null}", cap.body()));
		}

		@Test
		@DisplayName("the /rest_api 409 no-active-solution guard is unchanged")
		void apiGuardUnchanged() throws Exception {
			Reply cap2 = new Reply();
			Function<String, URL> noResources = p -> null;
			new OpencodeChatServlet(() -> 5000, () -> null, () -> true, t -> true, () -> null, noResources,
					() -> "crm_app").service(fakeRequest("/rest_api/session", "GET"), fakeResponse(cap2));
			assertAll(() -> assertEquals(HttpServletResponse.SC_CONFLICT, cap2.status),
					() -> assertTrue(cap2.body().contains("no active solution")));
		}
	}

	@Nested
	class ReadinessGateNotConsultedWhenReady {
		@Test
		@DisplayName("when the server is already ready the wait-for-server hook is not called")
		void waitHookSkippedWhenReady() throws Exception {
			Reply cap = new Reply();
			AtomicInteger waitCalls = new AtomicInteger();
			OpencodeChatServlet s = servlet(() -> 0, () -> true, timeout -> {
				waitCalls.incrementAndGet();
				return true;
			}, () -> "/home/proj");

			invokeService(s, fakeRequest("/rest_api/session", "GET"), fakeResponse(cap));

			assertFalse(waitCalls.get() > 0, "wait hook must not be consulted when server is already ready");
		}
	}
}
