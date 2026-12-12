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

import static java.util.Optional.empty;
import java.io.IOException;
import java.util.Optional;
import moe.yushi.authlibinjector.Config;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.IHTTPSession;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.Response;

public class HasJoinedFallbackFilter implements URLFilter {

	private static final String HAS_JOINED_PATH = "/session/minecraft/hasJoined";

	private final String apiRoot;

	public HasJoinedFallbackFilter(String apiRoot) {
		this.apiRoot = apiRoot;
	}

	@Override
	public boolean canHandle(String domain) {
		return domain.equals("sessionserver.mojang.com");
	}

	@Override
	public boolean canHandle(String domain, String path) {
		return canHandle(domain) && getPathname(path).equals(HAS_JOINED_PATH);
	}

	@Override
	public Optional<Response> handle(URLProcessor urlProcessor, String domain, String path, IHTTPSession session) throws IOException {
		if (!canHandle(domain) || !getPathname(path).equals(HAS_JOINED_PATH) || !session.getMethod().equals("GET")) {
			return empty();
		}

		String customEndpoint = apiRoot + "sessionserver" + HAS_JOINED_PATH;
		String mojangEndpoint = "https://sessionserver.mojang.com" + HAS_JOINED_PATH;
		return Optional.of(urlProcessor.reverseProxy(session, customEndpoint, mojangEndpoint, Config.mojangProxy));
	}

	private static String getPathname(String path) {
		int queryStart = path.indexOf('?');
		return queryStart == -1 ? path : path.substring(0, queryStart);
	}
}
