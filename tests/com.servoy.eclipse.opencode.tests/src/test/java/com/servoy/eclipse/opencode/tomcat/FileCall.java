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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

import org.mockito.stubbing.Answer;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Drives {@link OpencodeChatServlet#service} for the {@code /file} and
 * {@code /rest_api} guard paths with mocked requests/responses that understand
 * headers, the {@code path} parameter(s) and a request body.
 */
public final class FileCall {
	public static final String DEFAULT_HOST = "localhost:8183";

	private FileCall() {
	}

	/** What the servlet wrote back. */
	public static final class Reply {
		public int status = HttpServletResponse.SC_OK;
		public int errorStatus = -1;
		public int contentLength = -1;
		public String contentType;
		public final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		public final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		private PrintWriter writer;

		/** What went to the output stream and to the writer. */
		public String body() {
			if (writer != null)
				writer.flush();
			return bytes.toString(StandardCharsets.UTF_8);
		}
	}

	public static OpencodeChatServlet servlet(Supplier<String> project, WorkspaceFileReader reader) {
		return servlet(() -> 5000, () -> true, project, reader);
	}

	public static OpencodeChatServlet servlet(java.util.function.IntSupplier port, java.util.function.BooleanSupplier ready,
			Supplier<String> project, WorkspaceFileReader reader) {
		OpencodeChatServlet s = new OpencodeChatServlet(port, () -> null, ready, t -> false, project, p -> null);
		if (reader != null)
			s.setFileReader(reader);
		return s;
	}

	/** GET {@code /file?path=<value>} with a loopback Host and no other headers. */
	public static Reply get(OpencodeChatServlet s, String path) throws Exception {
		return call(s, "GET", "/file", Map.of("Host", DEFAULT_HOST), new String[] { path }, null, null);
	}

	public static Reply call(OpencodeChatServlet s, String method, String pathInfo, Map<String, String> headers,
			String[] pathParams, String query, String body) throws Exception {
		Map<String, String> h = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		h.putAll(headers);
		byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
		Reply reply = new Reply();
		s.service(fakeRequest(method, pathInfo, h, pathParams, query, bodyBytes), fakeResponse(reply));
		if (reply.writer != null)
			reply.writer.flush();
		return reply;
	}

	/** A request with only a path and a method: no headers, query or body. */
	static HttpServletRequest fakeRequest(String pathInfo, String method) {
		HttpServletRequest req = mock(HttpServletRequest.class);
		when(req.getPathInfo()).thenReturn(pathInfo);
		when(req.getMethod()).thenReturn(method);
		return req;
	}

	private static HttpServletRequest fakeRequest(String method, String pathInfo, Map<String, String> headers,
			String[] pathParams, String query, byte[] body) throws IOException {
		HttpServletRequest req = fakeRequest(pathInfo, method);
		AsyncContext async = mock(AsyncContext.class);
		when(req.getQueryString()).thenReturn(query);
		when(req.getHeader(any())).thenAnswer(i -> headers.get(i.<String>getArgument(0)));
		when(req.getHeaderNames()).thenAnswer(i -> Collections.enumeration(headers.keySet()));
		when(req.getHeaders(any())).thenAnswer(i -> {
			String v = headers.get(i.<String>getArgument(0));
			return Collections.enumeration(v == null ? List.of() : List.of(v));
		});
		when(req.getParameterValues("path")).thenReturn(pathParams);
		when(req.getInputStream()).thenAnswer(i -> new BytesIn(body));
		when(req.startAsync()).thenReturn(async);
		return req;
	}

	/** A response that records in {@code reply} what the servlet writes. */
	static HttpServletResponse fakeResponse(Reply reply) throws IOException {
		HttpServletResponse resp = mock(HttpServletResponse.class);
		doAnswer(i -> {
			reply.status = i.<Integer>getArgument(0).intValue();
			return null;
		}).when(resp).setStatus(anyInt());
		when(resp.getStatus()).thenAnswer(i -> Integer.valueOf(reply.status));
		Answer<Void> sendError = i -> {
			reply.errorStatus = i.<Integer>getArgument(0).intValue();
			reply.status = reply.errorStatus;
			return null;
		};
		doAnswer(sendError).when(resp).sendError(anyInt());
		doAnswer(sendError).when(resp).sendError(anyInt(), any());
		doAnswer(i -> {
			reply.contentType = i.getArgument(0);
			return null;
		}).when(resp).setContentType(any());
		when(resp.getContentType()).thenAnswer(i -> reply.contentType);
		doAnswer(i -> {
			reply.contentLength = i.<Integer>getArgument(0).intValue();
			return null;
		}).when(resp).setContentLength(anyInt());
		doAnswer(i -> {
			reply.headers.put(i.getArgument(0), i.getArgument(1));
			return null;
		}).when(resp).setHeader(any(), any());
		when(resp.getOutputStream()).thenAnswer(i -> new BytesOut(reply.bytes));
		when(resp.getWriter()).thenAnswer(i -> {
			if (reply.writer == null)
				reply.writer = new PrintWriter(new OutputStreamWriter(reply.bytes, StandardCharsets.UTF_8));
			return reply.writer;
		});
		return resp;
	}

	private static final class BytesIn extends ServletInputStream {
		private final java.io.ByteArrayInputStream in;

		BytesIn(byte[] data) {
			this.in = new java.io.ByteArrayInputStream(data);
		}

		@Override
		public int read() {
			return in.read();
		}

		@Override
		public boolean isFinished() {
			return in.available() == 0;
		}

		@Override
		public boolean isReady() {
			return true;
		}

		@Override
		public void setReadListener(ReadListener readListener) {
			throw new UnsupportedOperationException();
		}
	}

	private static final class BytesOut extends ServletOutputStream {
		private final ByteArrayOutputStream out;

		BytesOut(ByteArrayOutputStream out) {
			this.out = out;
		}

		@Override
		public void write(int b) {
			out.write(b);
		}

		@Override
		public boolean isReady() {
			return true;
		}

		@Override
		public void setWriteListener(WriteListener writeListener) {
			throw new UnsupportedOperationException();
		}
	}
}
