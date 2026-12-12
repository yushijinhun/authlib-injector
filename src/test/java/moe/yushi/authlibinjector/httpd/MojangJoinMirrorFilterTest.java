/*
 * Copyright (C) 2026  Haowei Wen <yushijinhun@gmail.com> and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package moe.yushi.authlibinjector.httpd;

import static java.util.Collections.emptyList;
import static java.util.Collections.emptyMap;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.IHTTPSession;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.Response;

public class MojangJoinMirrorFilterTest {

	@Test
	public void testMirrorsJoinAndUsesMojangSuccessWhenCustomRejects() throws Exception {
		HttpServer customServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		HttpServer mojangServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		AtomicInteger customStatus = new AtomicInteger(403);
		AtomicInteger mojangStatus = new AtomicInteger(204);
		AtomicInteger customRequests = new AtomicInteger();
		AtomicInteger mojangRequests = new AtomicInteger();
		AtomicReference<String> customBody = new AtomicReference<>();
		AtomicReference<String> mojangBody = new AtomicReference<>();
		customServer.createContext("/custom", exchange -> {
			customRequests.incrementAndGet();
			customBody.set(readBody(exchange.getRequestBody()));
			exchange.sendResponseHeaders(customStatus.get(), -1);
			exchange.close();
		});
		mojangServer.createContext("/join", exchange -> {
			mojangRequests.incrementAndGet();
			mojangBody.set(readBody(exchange.getRequestBody()));
			exchange.sendResponseHeaders(mojangStatus.get(), -1);
			exchange.close();
		});
		customServer.start();
		mojangServer.start();
		try {
			URLProcessor processor = new URLProcessor(emptyList(), (domain, path) -> Optional.empty());
			String customEndpoint = "http://127.0.0.1:" + customServer.getAddress().getPort() + "/custom";
			String mojangEndpoint = "http://127.0.0.1:" + mojangServer.getAddress().getPort() + "/join";
			String request = "{\"accessToken\":\"token\",\"selectedProfile\":\"uuid\",\"serverId\":\"abc\"}";

			Response firstResponse = processor.reverseProxyJoin(new PostSession(request), customEndpoint, mojangEndpoint, null);
			try {
				assertEquals(204, firstResponse.getStatus().getRequestStatus());
				assertEquals(request, customBody.get());
				assertEquals(request, mojangBody.get());
			} finally {
				firstResponse.close();
			}

			customStatus.set(204);
			mojangStatus.set(403);
			Response secondResponse = processor.reverseProxyJoin(new PostSession(request), customEndpoint, mojangEndpoint, null);
			try {
				assertEquals(204, secondResponse.getStatus().getRequestStatus());
			} finally {
				secondResponse.close();
			}

			assertEquals(2, customRequests.get());
			assertEquals(2, mojangRequests.get());
		} finally {
			customServer.stop(0);
			mojangServer.stop(0);
		}
	}

	@Test
	public void testInterceptsOnlyJoinPath() {
		MojangJoinMirrorFilter filter = new MojangJoinMirrorFilter("https://auth.example/");
		assertTrue(filter.canHandle("sessionserver.mojang.com", "/session/minecraft/join"));
		assertFalse(filter.canHandle("sessionserver.mojang.com", "/session/minecraft/hasJoined"));
		assertFalse(filter.canHandle("api.mojang.com", "/session/minecraft/join"));
	}

	private static String readBody(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buffer = new byte[1024];
		int length;
		while ((length = in.read(buffer)) != -1) {
			out.write(buffer, 0, length);
		}
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}

	private static class PostSession implements IHTTPSession {
		private final byte[] body;

		PostSession(String body) {
			this.body = body.getBytes(StandardCharsets.UTF_8);
		}

		@Override
		public InetSocketAddress getRemoteAddress() {
			return new InetSocketAddress("127.0.0.1", 0);
		}

		@Override
		public String getMethod() {
			return "POST";
		}

		@Override
		public String getUri() {
			return "/join";
		}

		@Override
		public String getQueryParameterString() {
			return null;
		}

		@Override
		public Map<String, List<String>> getParameters() {
			return emptyMap();
		}

		@Override
		public Map<String, String> getHeaders() {
			return emptyMap();
		}

		@Override
		public InputStream getInputStream() {
			return new ByteArrayInputStream(body);
		}
	}
}
