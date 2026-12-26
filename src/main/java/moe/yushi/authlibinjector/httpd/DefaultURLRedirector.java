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
package moe.yushi.authlibinjector.httpd;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import moe.yushi.authlibinjector.APIMetadata;

public class DefaultURLRedirector implements URLRedirector {

	private static final Map<String, String> LEGACY_PATHS = new HashMap<>();

	static {
		LEGACY_PATHS.put("api.mojang.com", "api");
		LEGACY_PATHS.put("authserver.mojang.com", "authserver");
		LEGACY_PATHS.put("sessionserver.mojang.com", "sessionserver");
		LEGACY_PATHS.put("skins.minecraft.net", "skins");
		LEGACY_PATHS.put("api.minecraftservices.com", "minecraftservices");
	}

	private final Map<String, String> routes;
	private final String apiRoot;

	public DefaultURLRedirector(APIMetadata config) {
		routes = config.getServerRoutes();
		apiRoot = config.getApiRoot();
	}

	@Override
	public Optional<String> redirect(String domain, String path) {
		return redirect("https", domain, path);
	}

	private static boolean isHttp(String protocol) {
		return "http".equals(protocol) || "https".equals(protocol);
	}

	@Override
	public Optional<String> redirectExplicit(String protocol, String domain, String path) {
		if (!isHttp(protocol) && !URLProcessor.isWebSocket(protocol)) {
			return Optional.empty();
		}
		String destination = lookup(protocol, domain);
		if (destination == null) {
			return Optional.empty();
		}
		if (URLProcessor.isWebSocket(protocol)) {
			destination = protocol + ":" + destination.substring(destination.indexOf("//"));
		} else if (destination.startsWith("//")) {
			destination = apiRoot.substring(0, apiRoot.indexOf(':') + 1) + destination;
		}
		return Optional.of(destination + path);
	}

	private String lookup(String protocol, String domain) {
		String host = URLProcessor.host(domain);
		int colon = domain.indexOf(':');
		String port = colon < 0
				? String.valueOf(APIMetadata.defaultPort(protocol))
				: domain.substring(colon + 1).replaceFirst("^0+(?=.)", "");
		for (String key : new String[] { protocol + "://" + host + ":" + port, host + ":" + port, host }) {
			String destination = routes.get(key);
			if (destination != null) {
				return destination;
			}
		}
		return null;
	}

	@Override
	public Optional<String> redirect(String protocol, String domain, String path) {
		Optional<String> explicit = redirectExplicit(protocol, domain, path);
		if (explicit.isPresent() || !isHttp(protocol)) {
			return explicit;
		}

		String subdirectory = LEGACY_PATHS.get(URLProcessor.host(domain));
		if (subdirectory == null) {
			return Optional.empty();
		}

		return Optional.of(apiRoot + subdirectory + path);
	}

}
