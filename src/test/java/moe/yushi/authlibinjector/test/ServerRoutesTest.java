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
package moe.yushi.authlibinjector.test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static moe.yushi.authlibinjector.util.IOUtils.asString;
import static moe.yushi.authlibinjector.util.IOUtils.http;
import static moe.yushi.authlibinjector.util.JsonUtils.asJsonObject;
import static moe.yushi.authlibinjector.util.JsonUtils.parseJson;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import com.sun.net.httpserver.HttpServer;
import moe.yushi.authlibinjector.APIMetadata;
import moe.yushi.authlibinjector.httpd.DefaultURLRedirector;
import moe.yushi.authlibinjector.httpd.DiscoveryFilter;
import moe.yushi.authlibinjector.httpd.URLProcessor;
import moe.yushi.authlibinjector.internal.org.json.simple.JSONObject;
import moe.yushi.authlibinjector.yggdrasil.CustomYggdrasilAPIProvider;

public class ServerRoutesTest {
	private static final String ROOT = "http://legacy.example.com/yggdrasil/";
	private static final String DISCOVERY = "https://discovery.minecraftservices.com/minecraft/client";

	private static APIMetadata metadata(JSONObject routes) {
		return APIMetadata.parse(ROOT, "{\"serverRoutes\":" + routes + "}");
	}

	@Test
	public void allowedHosts() {
		for (String host : new String[] {
				"api.mojang.com", "authserver.mojang.com", "sessionserver.mojang.com",
				"api.minecraftservices.com", "discovery.minecraftservices.com",
				"signaling-afd.franchise.minecraft-services.net", "mcoapi.minecraft.net",
				"pc.realms.minecraft.net", "www.minecraft.net" }) {
			JSONObject routes = new JSONObject();
			routes.put(host, "//example.com:8443/base");
			URLProcessor processor = new URLProcessor(emptyList(), new DefaultURLRedirector(metadata(routes)));
			String path = "/foo%2F+/{name}/%s?a=1&a=%26";
			assertEquals("http://example.com:8443/base" + path,
					processor.transformURL("http://" + host + ":8080" + path).get());
			assertEquals("http://example.com:8443/base?q", processor.transformURL("https://" + host + "?q").get());
			assertEquals("wss://example.com:8443/base", processor.transformURL("wss://" + host).get());
			assertFalse(processor.transformURL("ws://" + host).isPresent());
			assertFalse(processor.transformURL("https://" + host + ".example.com").isPresent());
		}
	}

	@Test
	public void destinationSchemes() {
		for (String scheme : new String[] { "http", "https" }) {
			for (String prefix : new String[] { "", "http:", "https:" }) {
				JSONObject routes = new JSONObject();
				routes.put("api.mojang.com", prefix + "//example.com:8443/base");
				APIMetadata config = APIMetadata.parse(scheme + "://legacy.example.com/api/", "{\"serverRoutes\":" + routes + "}");
				DefaultURLRedirector redirector = new DefaultURLRedirector(config);
				String expected = (prefix.isEmpty() ? scheme + ":" : prefix) + "//example.com:8443/base/path?q";
				for (String protocol : new String[] { "http", "https" }) {
					assertEquals(expected, redirector.redirect(protocol, "api.mojang.com", "/path?q").get());
				}
				assertEquals("wss://example.com:8443/base/ws", redirector.redirect("wss", "api.mojang.com", "/ws").get());
			}
		}
	}

	@Test
	public void invalidEntriesAreIndependent() {
		JSONObject routes = new JSONObject();
		routes.put("api.mojang.com", "//account.example.com");
		for (String key : new String[] { "example.com", "skins.minecraft.net", "api.mojang.com:80",
				"*.mojang.com", "https://api.mojang.com", "api.mojang.com/path" }) {
			routes.put(key, "//ignored.example.com");
		}
		for (Object bad : new Object[] { null, 2, false, new JSONObject(),
				"host", "/path", "ftp://host", "http:/host", "https://host/", "wss://host",
				"//", "///path", "//host/", "//host/path/", "//user@host", "//host?q", "//host#",
				"//host:", "//host:abc", "//host:0", "//host:65536", "//host/a b", "//host/%zz" }) {
			routes.put("sessionserver.mojang.com", bad);
			routes.put("www.minecraft.net", bad);
			APIMetadata config = metadata(routes);
			assertEquals(1, config.getServerRoutes().size(), String.valueOf(bad));
			DefaultURLRedirector redirector = new DefaultURLRedirector(config);
			assertEquals(ROOT + "sessionserver/a", redirector.redirect("sessionserver.mojang.com", "/a").get());
			assertFalse(redirector.redirect("www.minecraft.net", "").isPresent());
			assertEquals("http://account.example.com", redirector.redirect("API.MOJANG.COM:80", "").get());
		}
		for (String value : new String[] { "null", "[]", "true" }) {
			assertTrue(APIMetadata.parse(ROOT, "{\"serverRoutes\":" + value + "}").getServerRoutes().isEmpty());
		}
	}

	@Test
	public void internalProfileRequests() {
		JSONObject routes = new JSONObject();
		routes.put("api.mojang.com", "//accounts.example.com/api");
		routes.put("sessionserver.mojang.com", "//session.example.com");
		CustomYggdrasilAPIProvider provider = new CustomYggdrasilAPIProvider(metadata(routes));
		assertEquals("http://accounts.example.com/api/profiles/minecraft", provider.queryUUIDsByNames());
		assertEquals("http://session.example.com/session/minecraft/profile/00000000000000000000000000000000",
				provider.queryProfile(new UUID(0, 0)));
	}

	private static Object field(JSONObject object, String... keys) {
		Object value = object;
		for (String key : keys) {
			value = asJsonObject(value).get(key);
		}
		return value;
	}

	@Test
	public void bundledDiscoveryAndLegacyFallbacks() throws IOException {
		DefaultURLRedirector redirector = new DefaultURLRedirector(APIMetadata.parse(ROOT, "{}"));
		assertEquals(ROOT + "minecraftservices", redirector.redirect("api.minecraftservices.com", "").get());
		assertFalse(redirector.redirect("discovery.minecraftservices.com", "/minecraft/client").isPresent());
		try (URLProcessor processor = new URLProcessor(singletonList(new DiscoveryFilter()), redirector)) {
			String url = processor.transformURL(DISCOVERY).get();
			JSONObject fallback = asJsonObject(parseJson(asString(http("GET", url))));
			assertEquals(ROOT + "sessionserver/session/minecraft/join",
					field(fallback, "discovery", "session", "endpoints", "join", "uri"));
		}
	}

	@Nested
	class LiveDiscovery {
		private static final String JOIN = "http://session.example.com/v2/session/minecraft/join";
		private final AtomicReference<String> response = new AtomicReference<>();
		private HttpServer server;
		private URLProcessor processor;
		private String url;

		@BeforeEach
		void start() throws IOException {
			JSONObject routes = new JSONObject();
			routes.put("sessionserver.mojang.com", "//session.example.com/v2");
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", exchange -> {
				String body = exchange.getRequestURI().toString().equals("/base/minecraft/client?q=%26")
						? response.get() : exchange.getRequestURI().toString();
				byte[] bytes = String.valueOf(body).getBytes(UTF_8);
				exchange.sendResponseHeaders(body == null ? 503 : 200, bytes.length);
				exchange.getResponseBody().write(bytes);
				exchange.close();
			});
			server.start();
			String origin = "http://127.0.0.1:" + server.getAddress().getPort();
			routes.put("discovery.minecraftservices.com", origin + "/base");
			processor = new URLProcessor(singletonList(new DiscoveryFilter()), new DefaultURLRedirector(metadata(routes)));
			url = processor.transformURL(DISCOVERY + "?q=%26").get();
		}

		@AfterEach
		void stop() {
			processor.close();
			if (server != null) {
				server.stop(0);
			}
		}

		private JSONObject discover() throws IOException {
			return asJsonObject(parseJson(asString(http("GET", url))));
		}

		@Test
		void recoversFromInvalidResponses() throws IOException {
			for (String invalid : new String[] { null, "bad json", "[]", "{\"extra\":999999999999999999999}" }) {
				response.set(invalid);
				assertEquals(JOIN, field(discover(), "discovery", "session", "endpoints", "join", "uri"));
			}
			response.set("{\"extra\":true}");
			assertEquals(true, discover().get("extra"));
			server.stop(0);
			server = null;
			assertFalse(discover().containsKey("extra"));
		}

		@Test
		void fillsMalformedSectionsAndPreservesMetadata() throws IOException {
			response.set("{\"discovery\":{\"session\":null},\"help\":\"https://api.mojang.com/help\"}");
			JSONObject live = discover();
			assertEquals(JOIN, field(live, "discovery", "session", "endpoints", "join", "uri"));
			assertEquals("https://api.mojang.com/help", live.get("help"));
		}

		@Test
		void explicitRoutesWinAndMissingEndpointsAreFilled() throws IOException {
			for (String uri : new String[] { "https://old.example.com/wrong", JOIN }) {
				response.set("{\"discovery\":{"
						+ "\"session\":{\"endpoints\":{\"join\":{\"uri\":\"" + uri + "\",\"extra\":true}}},"
						+ "\"player\":{\"endpoints\":{\"getFriends\":{\"uri\":\"https://custom.example.com\"}}}"
						+ "},\"extra\":[1]}");
				JSONObject live = discover();
				JSONObject endpoints = asJsonObject(field(live, "discovery", "session", "endpoints"));
				assertEquals(JOIN, field(endpoints, "join", "uri"));
				assertEquals(true, field(endpoints, "join", "extra"));
				assertEquals("http://session.example.com/v2/session/minecraft/hasJoined", field(endpoints, "verify", "uri"));
				assertEquals("https://custom.example.com", field(live, "discovery", "player", "endpoints", "getFriends", "uri"));
				assertEquals(singletonList(1L), live.get("extra"));
				assertEquals("minecraft", live.get("product"));
			}
		}

		@Test
		void forwardsRawPathAndQuery() throws IOException {
			String other = processor.transformURL("https://DISCOVERY.minecraftservices.com:90/a%2Fb+c?q=%26").get();
			assertEquals("/base/a%2Fb+c?q=%26", asString(http("GET", other)));
		}
	}
}
