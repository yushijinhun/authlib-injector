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

import static moe.yushi.authlibinjector.util.IOUtils.CONTENT_TYPE_JSON;
import static moe.yushi.authlibinjector.util.IOUtils.asBytes;
import static moe.yushi.authlibinjector.util.IOUtils.asString;
import static moe.yushi.authlibinjector.util.JsonUtils.asJsonObject;
import static moe.yushi.authlibinjector.util.JsonUtils.parseJson;
import static moe.yushi.authlibinjector.util.Logging.log;
import static moe.yushi.authlibinjector.util.Logging.Level.WARNING;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Optional;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.IHTTPSession;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.Response;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.Status;
import moe.yushi.authlibinjector.internal.org.json.simple.JSONArray;
import moe.yushi.authlibinjector.internal.org.json.simple.JSONObject;

public class DiscoveryFilter implements URLFilter {

	public static final JSONObject MOJANG_DISCOVERY_JSON;

	private static final int TIMEOUT_MS = 5000;

	static {
		// Keep a bundled response in case Mojang moves an endpoint to a URL
		// that the authlib-injector filters don't recognize.
		try (InputStream in = DiscoveryFilter.class.getResourceAsStream("/discovery_minecraftservices_com_minecraft_client.json")) {
			MOJANG_DISCOVERY_JSON = asJsonObject(parseJson(asString(asBytes(in))));
		} catch (IOException | UncheckedIOException e) {
			throw new RuntimeException("Failed to load bundled discovery response", e);
		}
	}

	@Override
	public boolean canHandle(String domain) {
		return domain.equals("discovery.minecraftservices.com");
	}

	@Override
	public Optional<Response> handle(URLProcessor urlProcessor, String domain, String path, IHTTPSession session) {
		if (!canHandle(domain) || !path.equals("/minecraft/client") || !session.getMethod().equals("GET")) {
			return Optional.empty();
		}

		// The local URI has the form /<protocol>/<domain><path>
		String uri = session.getUri();
		int split = uri.indexOf('/', 1);
		String query = session.getQueryParameterString();
		String url = uri.substring(1, split) + ":/" + uri.substring(split) + (query == null ? "" : "?" + query);
		Optional<String> upstream = urlProcessor.explicitRoute(url);
		JSONObject live = new JSONObject();
		if (upstream.isPresent()) {
			try {
				live = fetchDiscovery(upstream.get());
			} catch (IOException | UncheckedIOException | NumberFormatException e) {
				log(WARNING, "Failed to fetch discovery document, using bundled endpoints", e);
			}
		}

		JSONObject response = mergeDiscovery(MOJANG_DISCOVERY_JSON, live, urlProcessor);
		return Optional.of(Response.newFixedLength(Status.OK, CONTENT_TYPE_JSON, response.toJSONString()));
	}

	private static JSONObject fetchDiscovery(String url) throws IOException {
		HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
		connection.setConnectTimeout(TIMEOUT_MS);
		connection.setReadTimeout(TIMEOUT_MS);
		try {
			int status = connection.getResponseCode();
			if (status < 200 || status >= 300) {
				throw new IOException("Discovery returned HTTP " + status);
			}
			try (InputStream in = connection.getInputStream()) {
				return asJsonObject(parseJson(asString(asBytes(in))));
			}
		} finally {
			connection.disconnect();
		}
	}

	// Merge live discovery with the bundled defaults without modifying either input.
	// Run endpoint URIs in uri and validUris through URLProcessor.transformURL,
	// leaving unrelated strings in the response unchanged.
	private static JSONObject mergeDiscovery(JSONObject template, JSONObject live, URLProcessor processor) {
		JSONObject result = new JSONObject(template);
		result.putAll(live);
		result.replaceAll((key, value) -> {
			Object fallback = template.get(key);
			if (fallback != null && !fallback.getClass().isInstance(value)) {
				value = fallback;
			}
			if (value instanceof JSONObject) {
				JSONObject defaults = fallback instanceof JSONObject ? (JSONObject) fallback : new JSONObject();
				return mergeDiscovery(defaults, (JSONObject) value, processor);
			}
			if ("uri".equals(key)) {
				if (fallback instanceof String && !fallback.equals(value)
						&& processor.explicitRoute((String) fallback).isPresent()) {
					// Explicit routes take precedence over live discovery.
					value = fallback;
				}
				return transformUri(value, processor);
			}
			if ("validUris".equals(key) && value instanceof JSONArray) {
				JSONArray uris = new JSONArray();
				for (Object uri : (JSONArray) value) {
					uris.add(transformUri(uri, processor));
				}
				return uris;
			}
			return value;
		});
		return result;
	}

	private static Object transformUri(Object value, URLProcessor processor) {
		if (value instanceof String) {
			String uri = (String) value;
			return processor.transformURL(uri).orElse(uri);
		}
		return value;
	}
}
