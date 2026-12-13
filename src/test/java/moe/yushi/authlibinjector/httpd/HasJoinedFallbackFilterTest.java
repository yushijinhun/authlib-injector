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

public class HasJoinedFallbackFilterTest {

	@Test
	public void testInterceptsOnlyHasJoinedPaths() {
		HasJoinedFallbackFilter filter = new HasJoinedFallbackFilter("https://auth.example/");
		assertTrue(filter.canHandle("sessionserver.mojang.com", "/session/minecraft/hasJoined?username=Player"));
		assertTrue(filter.canHandle("sessionserver.mojang.com", "/session/minecraft/hasJoined"));
		assertFalse(filter.canHandle("sessionserver.mojang.com", "/session/minecraft/profile/uuid"));
		assertFalse(filter.canHandle("api.mojang.com", "/session/minecraft/hasJoined"));
	}

	@Test
	public void testFallbacksOnlyOnNoContentAndForwardsQuery() throws Exception {
		HttpServer customServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		HttpServer fallbackServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		AtomicInteger customRequests = new AtomicInteger();
		AtomicInteger fallbackRequests = new AtomicInteger();
		AtomicReference<String> fallbackQuery = new AtomicReference<>();
		String profileResponse = "{\"id\":\"uuid\",\"name\":\"Player\",\"properties\":[{\"name\":\"textures\",\"value\":\"texture-payload\",\"signature\":\"mojang-signature\"}]}";
		customServer.createContext("/custom", exchange -> {
			customRequests.incrementAndGet();
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
		});
		fallbackServer.createContext("/fallback", exchange -> {
			fallbackRequests.incrementAndGet();
			fallbackQuery.set(exchange.getRequestURI().getRawQuery());
			byte[] response = profileResponse.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		customServer.start();
		fallbackServer.start();
		try {
			URLProcessor processor = new URLProcessor(emptyList(), (domain, path) -> Optional.empty());
			Response response = processor.reverseProxy(
					new GetSession("username=Player&serverId=abc"),
					"http://127.0.0.1:" + customServer.getAddress().getPort() + "/custom",
					"http://127.0.0.1:" + fallbackServer.getAddress().getPort() + "/fallback",
					null);
			try {
				assertEquals(200, response.getStatus().getRequestStatus());
				assertEquals(1, customRequests.get());
				assertEquals(1, fallbackRequests.get());
				assertEquals("username=Player&serverId=abc", fallbackQuery.get());
				assertEquals(profileResponse, readResponse(response.getData()));
			} finally {
				response.close();
			}
		} finally {
			customServer.stop(0);
			fallbackServer.stop(0);
		}
	}

	private static String readResponse(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buffer = new byte[1024];
		int length;
		while ((length = in.read(buffer)) != -1) {
			out.write(buffer, 0, length);
		}
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}

	@Test
	public void testFallsBackWhenCustomAuthenticationRejectsSession() throws Exception {
		HttpServer customServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		HttpServer fallbackServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		AtomicInteger fallbackRequests = new AtomicInteger();
		customServer.createContext("/custom", exchange -> {
			exchange.sendResponseHeaders(403, -1);
			exchange.close();
		});
		fallbackServer.createContext("/fallback", exchange -> {
			fallbackRequests.incrementAndGet();
			byte[] response = "{\"id\":\"uuid\",\"name\":\"Player\"}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, response.length);
			exchange.getResponseBody().write(response);
			exchange.close();
		});
		customServer.start();
		fallbackServer.start();
		try {
			URLProcessor processor = new URLProcessor(emptyList(), (domain, path) -> Optional.empty());
			Response response = processor.reverseProxy(
					new GetSession("username=Player&serverId=abc"),
					"http://127.0.0.1:" + customServer.getAddress().getPort() + "/custom",
					"http://127.0.0.1:" + fallbackServer.getAddress().getPort() + "/fallback",
					null);
			try {
				assertEquals(200, response.getStatus().getRequestStatus());
				assertEquals(1, fallbackRequests.get());
			} finally {
				response.close();
			}
		} finally {
			customServer.stop(0);
			fallbackServer.stop(0);
		}
	}

	@Test
	public void testDoesNotFallbackOnUpstreamServerError() throws Exception {
		HttpServer customServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		HttpServer fallbackServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		AtomicInteger fallbackRequests = new AtomicInteger();
		customServer.createContext("/custom", exchange -> {
			exchange.sendResponseHeaders(500, -1);
			exchange.close();
		});
		fallbackServer.createContext("/fallback", exchange -> {
			fallbackRequests.incrementAndGet();
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		customServer.start();
		fallbackServer.start();
		try {
			URLProcessor processor = new URLProcessor(emptyList(), (domain, path) -> Optional.empty());
			Response response = processor.reverseProxy(
					new GetSession("username=Player&serverId=abc"),
					"http://127.0.0.1:" + customServer.getAddress().getPort() + "/custom",
					"http://127.0.0.1:" + fallbackServer.getAddress().getPort() + "/fallback",
					null);
			try {
				assertEquals(500, response.getStatus().getRequestStatus());
				assertEquals(0, fallbackRequests.get());
			} finally {
				response.close();
			}
		} finally {
			customServer.stop(0);
			fallbackServer.stop(0);
		}
	}

	private static class GetSession implements IHTTPSession {
		private final String query;

		GetSession(String query) {
			this.query = query;
		}

		@Override
		public InetSocketAddress getRemoteAddress() {
			return new InetSocketAddress("127.0.0.1", 0);
		}

		@Override
		public String getMethod() {
			return "GET";
		}

		@Override
		public String getUri() {
			return "/hasJoined";
		}

		@Override
		public String getQueryParameterString() {
			return query;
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
		public InputStream getInputStream() throws IOException {
			return null;
		}
	}
}
