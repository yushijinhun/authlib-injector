/*
 * Copyright (C) 2022  Haowei Wen <yushijinhun@gmail.com> and contributors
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

import static moe.yushi.authlibinjector.util.IOUtils.CONTENT_TYPE_TEXT;
import static moe.yushi.authlibinjector.util.IOUtils.transfer;
import static moe.yushi.authlibinjector.util.Logging.log;
import static moe.yushi.authlibinjector.util.Logging.Level.DEBUG;
import static moe.yushi.authlibinjector.util.Logging.Level.INFO;
import static moe.yushi.authlibinjector.util.Logging.Level.WARNING;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import moe.yushi.authlibinjector.Config;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.IHTTPSession;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.IStatus;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.NanoHTTPD;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.Response;
import moe.yushi.authlibinjector.internal.fi.iki.elonen.Status;

public class URLProcessor implements AutoCloseable {

	private static final String HOST_PATH = "(?<domain>[a-zA-Z0-9.-]+(?::[0-9]+)?)(?<path>(?:[/#?].*)?)";
	private static final Pattern URL_REGEX = Pattern.compile("(?<protocol>https?|wss?)://" + HOST_PATH, Pattern.CASE_INSENSITIVE);
	private static final Pattern LOCAL_URL_REGEX = Pattern.compile("/(?<protocol>https?)/" + HOST_PATH);

	private final List<URLFilter> filters;
	private final URLRedirector redirector;

	public URLProcessor(List<URLFilter> filters, URLRedirector redirector) {
		this.filters = filters;
		this.redirector = redirector;
	}

	static String host(String domain) {
		int port = domain.indexOf(':');
		return (port < 0 ? domain : domain.substring(0, port)).toLowerCase(Locale.ROOT);
	}

	static boolean isWebSocket(String protocol) {
		return "ws".equals(protocol) || "wss".equals(protocol);
	}

	Optional<String> explicitRoute(String url) {
		Matcher matcher = URL_REGEX.matcher(url);
		if (!matcher.matches()) {
			return Optional.empty();
		}
		return redirector.redirectExplicit(matcher.group("protocol").toLowerCase(Locale.ROOT),
				matcher.group("domain"), matcher.group("path"));
	}

	/**
	 * Transforms an input URL from bytecode or a discovery response.
	 *
	 * If any filter is interested in an HTTP or HTTPS URL, the URL is redirected to the local HTTP server.
	 * Otherwise, the URLRedirector determines whether the URL should be modified
	 * and pointed to the customized authentication server.
	 * WS and WSS URLs go directly to the URLRedirector.
	 *
	 * @return the transformed URL, or empty if it doesn't need to be transformed
	 */
	public Optional<String> transformURL(String inputUrl) {
		if (!inputUrl.regionMatches(true, 0, "http", 0, 4) && !inputUrl.regionMatches(true, 0, "ws", 0, 2)) {
			return Optional.empty();
		}
		Matcher matcher = URL_REGEX.matcher(inputUrl);
		if (!matcher.matches()) {
			return Optional.empty();
		}
		String protocol = matcher.group("protocol").toLowerCase(Locale.ROOT);
		String domain = matcher.group("domain");
		String path = matcher.group("path");

		Optional<String> result = transform(protocol, domain, path);
		if (result.isPresent()) {
			log(DEBUG, "Transformed url [" + inputUrl + "] to [" + result.get() + "]");
		}
		return result;
	}

	private Optional<String> transform(String protocol, String domain, String path) {
		if (isWebSocket(protocol)) {
			return redirector.redirect(protocol, domain, path);
		}
		String host = host(domain);
		for (URLFilter filter : filters) {
			if (filter.canHandle(host)) {
				return Optional.of("http://127.0.0.1:" + getLocalApiPort() + "/" + protocol + "/" + domain + path);
			}
		}

		return redirector.redirect(protocol, domain, path);
	}

	private DebugApiEndpoint debugApi = new DebugApiEndpoint();
	private volatile NanoHTTPD httpd;
	private final Object httpdLock = new Object();

	private int getLocalApiPort() {
		synchronized (httpdLock) {
			if (httpd == null) {
				httpd = createHttpd();
				try {
					httpd.start();
				} catch (IOException e) {
					throw new IllegalStateException("Httpd failed to start");
				}
				log(INFO, "Httpd is running on port " + httpd.getListeningPort());
			}
			return httpd.getListeningPort();
		}
	}

	@Override
	public void close() {
		synchronized (httpdLock) {
			if (httpd != null) {
				httpd.stop();
				httpd = null;
			}
		}
	}

	private NanoHTTPD createHttpd() {
		final URLProcessor urlProcessor = this;
		return new NanoHTTPD("127.0.0.1", Config.httpdPort) {
			@Override
			public Response serve(IHTTPSession session) {
				if (session.getUri().startsWith("/debug/")) {
					return debugApi.serve(session);
				}

				Matcher matcher = LOCAL_URL_REGEX.matcher(session.getUri());
				if (matcher.matches()) {
					String protocol = matcher.group("protocol");
					String domain = matcher.group("domain");
					String host = host(domain);
					String path = matcher.group("path");
					for (URLFilter filter : filters) {
						if (filter.canHandle(host)) {
							Optional<Response> result;
							try {
								result = filter.handle(urlProcessor, host, path, session);
							} catch (Throwable e) {
								log(WARNING, "An error occurred while processing request [" + session.getUri() + "]", e);
								return Response.newFixedLength(Status.INTERNAL_ERROR, CONTENT_TYPE_TEXT, "Internal Server Error");
							}

							if (result.isPresent()) {
								log(DEBUG, "Request to [" + session.getUri() + "] is handled by [" + filter + "]");
								return result.get();
							}
						}
					}

					try {
						String rawPath = new URI(null, null, path, null).toASCIIString();
						String target = redirector.redirect(protocol, domain, rawPath)
								.orElseGet(() -> protocol + "://" + domain + rawPath);
						return reverseProxy(session, target);
					} catch (URISyntaxException e) {
						log(DEBUG, "Cannot re-encode path of [" + session.getUri() + "]", e);
						return Response.newFixedLength(Status.BAD_REQUEST, CONTENT_TYPE_TEXT, "Bad Request");
					} catch (IOException e) {
						log(WARNING, "Reverse proxy error", e);
						return Response.newFixedLength(Status.BAD_GATEWAY, CONTENT_TYPE_TEXT, "Bad Gateway");
					}
				} else {
					log(DEBUG, "No handler is found for [" + session.getUri() + "]");
					return Response.newFixedLength(Status.NOT_FOUND, CONTENT_TYPE_TEXT, "Not Found");
				}
			}
		};
	}

	private static final Set<String> ignoredHeaders = new HashSet<>(Arrays.asList("host", "expect", "connection", "keep-alive", "transfer-encoding"));

	@SuppressWarnings("resource")
	private Response reverseProxy(IHTTPSession session, String upstream) throws IOException {
		String method = session.getMethod();

		String url = session.getQueryParameterString() == null ? upstream : upstream + "?" + session.getQueryParameterString();

		Map<String, String> requestHeaders = new LinkedHashMap<>(session.getHeaders());
		ignoredHeaders.forEach(requestHeaders::remove);

		InputStream clientIn = session.getInputStream();

		log(DEBUG, "Reverse proxy: > " + method + " " + url + ", headers: " + requestHeaders);

		HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
		conn.setRequestMethod(method);
		conn.setDoOutput(clientIn != null);
		requestHeaders.forEach(conn::setRequestProperty);

		if (clientIn != null && !method.equalsIgnoreCase("GET") && !method.equalsIgnoreCase("HEAD")) {
			try (OutputStream upstreamOut = conn.getOutputStream()) {
				transfer(clientIn, upstreamOut);
			}
		}

		int responseCode = conn.getResponseCode();
		String reponseMessage = conn.getResponseMessage();
		Map<String, List<String>> responseHeaders = new LinkedHashMap<>();
		conn.getHeaderFields().forEach((name, values) -> {
			if (name != null && !ignoredHeaders.contains(name.toLowerCase())) {
				responseHeaders.put(name, values);
			}
		});
		InputStream upstreamIn;
		try {
			upstreamIn = conn.getInputStream();
		} catch (IOException e) {
			upstreamIn = conn.getErrorStream();
		}
		log(DEBUG, "Reverse proxy: < " + responseCode + " " + reponseMessage + " , headers: " + responseHeaders);

		IStatus status = new IStatus() {
			@Override
			public int getRequestStatus() {
				return responseCode;
			}

			@Override
			public String getDescription() {
				return responseCode + " " + reponseMessage;
			}
		};

		long contentLength = -1;
		for (Entry<String, List<String>> header : responseHeaders.entrySet()) {
			if ("content-length".equalsIgnoreCase(header.getKey())) {
				contentLength = Long.parseLong(header.getValue().get(0));
				break;
			}
		}

		Response response;
		if (contentLength == -1) {
			if (conn.getHeaderField("transfer-encoding") == null) {
				// no content
				response = Response.newFixedLength(status, null, upstreamIn, 0);
			} else {
				response = Response.newChunked(status, null, upstreamIn);
			}
		} else {
			response = Response.newFixedLength(status, null, upstreamIn, contentLength);
		}
		responseHeaders.forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));

		return response;
	}
}
