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
import static moe.yushi.authlibinjector.util.IOUtils.asBytes;
import static moe.yushi.authlibinjector.util.IOUtils.transfer;
import static moe.yushi.authlibinjector.util.Logging.log;
import static moe.yushi.authlibinjector.util.Logging.Level.DEBUG;
import static moe.yushi.authlibinjector.util.Logging.Level.INFO;
import static moe.yushi.authlibinjector.util.Logging.Level.WARNING;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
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

public class URLProcessor {

	private static final Pattern URL_REGEX = Pattern.compile("^(?<protocol>https?):\\/\\/(?<domain>[^\\/]+)(?<path>\\/?.*)$");
	private static final Pattern LOCAL_URL_REGEX = Pattern.compile("^/(?<protocol>https?)/(?<domain>[^\\/]+)(?<path>\\/.*)$");

	private List<URLFilter> filters;
	private URLRedirector redirector;

	public URLProcessor(List<URLFilter> filters, URLRedirector redirector) {
		this.filters = filters;
		this.redirector = redirector;
	}

	/**
	 * Transforms the input URL(which is grabbed from the bytecode).
	 *
	 * If any filter is interested in the URL, the URL will be redirected to the local HTTP server.
	 * Otherwise, the URLRedirector will be invoked to determine whether the URL should be modified
	 * and pointed to the customized authentication server.
	 * If none of above happens, empty is returned.
	 *
	 * @return the transformed URL, or empty if it doesn't need to be transformed
	 */
	public Optional<String> transformURL(String inputUrl) {
		if (!inputUrl.startsWith("http")) {
			// fast path
			return Optional.empty();
		}
		Matcher matcher = URL_REGEX.matcher(inputUrl);
		if (!matcher.find()) {
			return Optional.empty();
		}
		String protocol = matcher.group("protocol");
		String domain = matcher.group("domain");
		String path = matcher.group("path");

		Optional<String> result = transform(protocol, domain, path);
		if (result.isPresent()) {
			log(DEBUG, "Transformed url [" + inputUrl + "] to [" + result.get() + "]");
		}
		return result;
	}

	private Optional<String> transform(String protocol, String domain, String path) {
		boolean handleLocally = false;
		for (URLFilter filter : filters) {
			if (filter.canHandle(domain, path)) {
				handleLocally = true;
				break;
			}
		}

		if (handleLocally) {
			return Optional.of("http://127.0.0.1:" + getLocalApiPort() + "/" + protocol + "/" + domain + path);
		}

		return redirector.redirect(domain, path);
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

	private NanoHTTPD createHttpd() {
		final URLProcessor urlProcessor = this;
		return new NanoHTTPD("127.0.0.1", Config.httpdPort) {
			@Override
			public Response serve(IHTTPSession session) {
				if (session.getUri().startsWith("/debug/")) {
					return debugApi.serve(session);
				}

				Matcher matcher = LOCAL_URL_REGEX.matcher(session.getUri());
				if (matcher.find()) {
					String protocol = matcher.group("protocol");
					String domain = matcher.group("domain");
					String path = matcher.group("path");
					for (URLFilter filter : filters) {
						if (filter.canHandle(domain)) {
							Optional<Response> result;
							try {
								result = filter.handle(urlProcessor, domain, path, session);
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

					String target = redirector.redirect(domain, path)
							.orElseGet(() -> protocol + "://" + domain + path);
					try {
						return reverseProxy(session, target, null, null);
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
	Response reverseProxy(IHTTPSession session, String upstream, String fallback, Proxy fallbackProxy) throws IOException {
		String url = session.getQueryParameterString() == null ? upstream : upstream + "?" + session.getQueryParameterString();

		HttpURLConnection conn = openConnection(session, url, null);
		int responseCode = conn.getResponseCode();
		if (fallback != null && isAuthenticationRejected(responseCode)) {
			conn.disconnect();
			String fallbackUrl = session.getQueryParameterString() == null ? fallback : fallback + "?" + session.getQueryParameterString();
			log(INFO, "Custom authentication rejected the session with HTTP " + responseCode + "; trying Mojang authentication");
			conn = openConnection(session, fallbackUrl, fallbackProxy);
		}
		return responseFromConnection(conn);
	}

	private static boolean isAuthenticationRejected(int responseCode) {
		return responseCode == Status.NO_CONTENT.getRequestStatus()
				|| (responseCode >= 400 && responseCode < 500);
	}

	Response reverseProxyJoin(IHTTPSession session, String upstream, String fallback, Proxy fallbackProxy) throws IOException {
		InputStream requestBodyStream = session.getInputStream();
		byte[] requestBody = requestBodyStream == null ? new byte[0] : asBytes(requestBodyStream);
		HttpURLConnection customConnection = openConnection(session, upstream, null, requestBody);
		int customResponseCode = customConnection.getResponseCode();
		HttpURLConnection mojangConnection = null;
		try {
			mojangConnection = openConnection(session, fallback, fallbackProxy, requestBody);
			int mojangResponseCode = mojangConnection.getResponseCode();
			log(DEBUG, "Mojang join registration returned HTTP " + mojangResponseCode);
			if (mojangResponseCode == Status.NO_CONTENT.getRequestStatus()
					&& customResponseCode != Status.NO_CONTENT.getRequestStatus()) {
				discardResponse(customConnection);
				return responseFromConnection(mojangConnection);
			}
		} catch (IOException e) {
			log(WARNING, "Failed to register the session with Mojang for authentication fallback", e);
		}
		if (mojangConnection != null) {
			discardResponse(mojangConnection);
		}
		return responseFromConnection(customConnection);
	}

	private void discardResponse(HttpURLConnection conn) {
		try {
			InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
			if (in != null) {
				in.close();
			}
		} catch (IOException e) {
			log(DEBUG, "Failed to close a mirrored join response", e);
		} finally {
			conn.disconnect();
		}
	}

	private Response responseFromConnection(HttpURLConnection conn) throws IOException {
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

		final int finalResponseCode = responseCode;
		final String finalResponseMessage = reponseMessage;
		IStatus status = new IStatus() {
			@Override
			public int getRequestStatus() {
				return finalResponseCode;
			}

			@Override
			public String getDescription() {
				return finalResponseCode + " " + finalResponseMessage;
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

	private HttpURLConnection openConnection(IHTTPSession session, String url, Proxy proxy) throws IOException {
		Map<String, String> requestHeaders = new LinkedHashMap<>(session.getHeaders());
		ignoredHeaders.forEach(requestHeaders::remove);

		InputStream clientIn = session.getInputStream();

		log(DEBUG, "Reverse proxy: > " + session.getMethod() + " " + url + ", headers: " + requestHeaders);

		HttpURLConnection conn = (HttpURLConnection) (proxy == null
				? new URL(url).openConnection()
				: new URL(url).openConnection(proxy));
		conn.setRequestMethod(session.getMethod());
		conn.setDoOutput(clientIn != null);
		requestHeaders.forEach(conn::setRequestProperty);

		if (clientIn != null && !session.getMethod().equalsIgnoreCase("GET") && !session.getMethod().equalsIgnoreCase("HEAD")) {
			try (OutputStream upstreamOut = conn.getOutputStream()) {
				transfer(clientIn, upstreamOut);
			}
		}
		return conn;
	}

	private HttpURLConnection openConnection(IHTTPSession session, String url, Proxy proxy, byte[] requestBody) throws IOException {
		Map<String, String> requestHeaders = new LinkedHashMap<>(session.getHeaders());
		ignoredHeaders.forEach(requestHeaders::remove);

		log(DEBUG, "Reverse proxy: > " + session.getMethod() + " " + url + ", headers: " + requestHeaders);

		HttpURLConnection conn = (HttpURLConnection) (proxy == null
				? new URL(url).openConnection()
				: new URL(url).openConnection(proxy));
		conn.setRequestMethod(session.getMethod());
		conn.setDoOutput(true);
		requestHeaders.forEach(conn::setRequestProperty);

		try (OutputStream upstreamOut = conn.getOutputStream()) {
			upstreamOut.write(requestBody);
		}
		return conn;
	}
}
