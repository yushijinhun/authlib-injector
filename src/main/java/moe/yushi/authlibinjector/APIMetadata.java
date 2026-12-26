/*
 * Copyright (C) 2020  Haowei Wen <yushijinhun@gmail.com> and contributors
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
package moe.yushi.authlibinjector;

import static java.text.MessageFormat.format;
import static java.util.Collections.emptyList;
import static java.util.Collections.emptyMap;
import static java.util.Collections.unmodifiableList;
import static java.util.Collections.unmodifiableMap;
import static java.util.Objects.requireNonNull;
import static java.util.Optional.ofNullable;
import static java.util.stream.Collectors.toList;
import static moe.yushi.authlibinjector.util.JsonUtils.asJsonArray;
import static moe.yushi.authlibinjector.util.JsonUtils.asJsonObject;
import static moe.yushi.authlibinjector.util.JsonUtils.parseJson;
import static moe.yushi.authlibinjector.util.Logging.log;
import static moe.yushi.authlibinjector.util.Logging.Level.WARNING;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import moe.yushi.authlibinjector.internal.org.json.simple.JSONObject;
import moe.yushi.authlibinjector.util.JsonUtils;
import moe.yushi.authlibinjector.util.KeyUtils;

public class APIMetadata {

	public static APIMetadata parse(String apiRoot, String metadataResponse) throws UncheckedIOException {
		JSONObject response = asJsonObject(parseJson(metadataResponse));

		List<String> skinDomains =
				ofNullable(response.get("skinDomains"))
						.map(it -> asJsonArray(it).stream()
								.map(JsonUtils::asJsonString)
								.collect(toList()))
						.orElse(emptyList());

		Optional<PublicKey> decodedPublickey =
				ofNullable(response.get("signaturePublickey"))
						.map(JsonUtils::asJsonString)
						.map(KeyUtils::parseSignaturePublicKey);

		Map<String, Object> meta =
				ofNullable(response.get("meta"))
						.map(it -> (Map<String, Object>) new TreeMap<>(asJsonObject(it)))
						.orElse(emptyMap());

		return new APIMetadata(apiRoot, unmodifiableList(skinDomains), unmodifiableMap(meta), decodedPublickey,
				parseServerRoutes(response.get("serverRoutes")));
	}

	// TODO: Keep in sync with https://github.com/yushijinhun/authlib-injector/blob/develop/wiki/src/en/yggdrasil-server-technical-specification.md#allowed-domains
	private static final List<String> ROUTE_HOSTS = Arrays.asList(
			"api.mojang.com", "authserver.mojang.com", "sessionserver.mojang.com",
			"api.minecraftservices.com", "discovery.minecraftservices.com",
			"signaling-afd.franchise.minecraft-services.net", "mcoapi.minecraft.net",
			"pc.realms.minecraft.net", "www.minecraft.net");

	private static final Pattern ROUTE_KEY = Pattern.compile(
			"(?:(?:https?|wss?)://)?(?<host>[^:/]+)(?::(?<port>[1-9][0-9]{0,4}))?", Pattern.CASE_INSENSITIVE);

	private static Map<String, String> parseServerRoutes(Object value) {
		if (!(value instanceof JSONObject)) {
			return emptyMap();
		}

		Map<String, String> routes = new TreeMap<>();
		((JSONObject) value).forEach((key, destination) -> {
			String problem = validateKey(key);
			if (problem == null) {
				problem = destination instanceof String ? validateDestination((String) destination) : "destination is not a string";
			}
			if (problem == null) {
				routes.put(normalizeKey(key), (String) destination);
			} else {
				log(WARNING, "Ignoring serverRoutes entry [" + key + "] => [" + destination + "]: " + problem);
			}
		});
		return unmodifiableMap(routes);
	}

	private static String normalizeKey(String key) {
		String normalized = key.toLowerCase(Locale.ROOT);
		int schemeEnd = normalized.indexOf("://");
		if (schemeEnd < 0 || normalized.lastIndexOf(':') > schemeEnd) {
			return normalized;
		}
		return normalized + ":" + defaultPort(normalized.substring(0, schemeEnd));
	}

	public static int defaultPort(String scheme) {
		return "http".equals(scheme) || "ws".equals(scheme) ? 80 : 443;
	}

	/** @return a description of what is wrong with the key, or null if it is valid */
	private static String validateKey(String key) {
		Matcher matcher = ROUTE_KEY.matcher(key);
		if (!matcher.matches()) {
			return "key must have the form [scheme://]host[:port], with scheme http, https, ws or wss, and port 1-65535 without leading zeros";
		}
		if (!ROUTE_HOSTS.contains(matcher.group("host").toLowerCase(Locale.ROOT))) {
			return "host is not in the allowed domains";
		}
		String port = matcher.group("port");
		if (port != null && Integer.parseInt(port) > 65535) {
			return "invalid port";
		}
		return null;
	}

	/** @return a description of what is wrong with the destination, or null if it is valid */
	private static String validateDestination(String destination) {
		if (destination.endsWith("/")) {
			return "must not end with a slash";
		}
		URI uri;
		try {
			uri = new URI(destination).parseServerAuthority();
		} catch (URISyntaxException e) {
			return "malformed URL: " + e.getMessage();
		}
		String scheme = uri.getScheme();
		if (scheme != null && !"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
			return "scheme must be http or https, or omitted";
		}
		if (uri.getHost() == null) {
			return "missing host";
		}
		if (uri.getRawUserInfo() != null) {
			return "must not contain user information";
		}
		if (uri.getRawQuery() != null) {
			return "must not contain a query";
		}
		if (uri.getRawFragment() != null) {
			return "must not contain a fragment";
		}
		if (uri.getRawAuthority().endsWith(":") || uri.getPort() == 0 || uri.getPort() > 65535) {
			return "invalid port";
		}
		return null;
	}

	private final Map<String, String> serverRoutes;
	private final String apiRoot;
	private final List<String> skinDomains;
	private final Optional<PublicKey> decodedPublickey;
	private final Map<String, Object> meta;

	public APIMetadata(String apiRoot, List<String> skinDomains, Map<String, Object> meta, Optional<PublicKey> decodedPublickey) {
		this(apiRoot, skinDomains, meta, decodedPublickey, emptyMap());
	}

	private APIMetadata(String apiRoot, List<String> skinDomains, Map<String, Object> meta,
			Optional<PublicKey> decodedPublickey, Map<String, String> serverRoutes) {
		this.serverRoutes = serverRoutes;
		this.apiRoot = requireNonNull(apiRoot);
		this.skinDomains = requireNonNull(skinDomains);
		this.meta = requireNonNull(meta);
		this.decodedPublickey = requireNonNull(decodedPublickey);
	}

	public Map<String, String> getServerRoutes() {
		return serverRoutes;
	}

	public String getApiRoot() {
		return apiRoot;
	}

	public List<String> getSkinDomains() {
		return skinDomains;
	}

	public Map<String, Object> getMeta() {
		return meta;
	}

	public Optional<PublicKey> getDecodedPublickey() {
		return decodedPublickey;
	}

	@Override
	public String toString() {
		return format("APIMetadata [apiRoot={0}, skinDomains={1}, decodedPublickey={2}, meta={3}, serverRoutes={4}]",
				apiRoot, skinDomains, decodedPublickey, meta, serverRoutes);
	}
}
