/*
 * Copyright (C) 2019  Haowei Wen <yushijinhun@gmail.com> and contributors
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

import java.util.Optional;

/**
 * A URLRedirector modifies the URLs found in the bytecode,
 * and points them to the customized authentication server.
 */
public interface URLRedirector {
	Optional<String> redirect(String domain, String path);

	default Optional<String> redirect(String protocol, String domain, String path) {
		return "http".equals(protocol) || "https".equals(protocol) ? redirect(domain, path) : Optional.empty();
	}

	/** Resolve only serverRoutes entries. */
	default Optional<String> redirectExplicit(String protocol, String domain, String path) {
		return Optional.empty();
	}
}
