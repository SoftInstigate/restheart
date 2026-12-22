/*-
 * ========================LICENSE_START=================================
 * restheart-vtserver
 * %%
 * Copyright (C) 2026 SoftInstigate
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * =========================LICENSE_END==================================
 */
package org.restheart.vtserver;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.restheart.configuration.ProxiedResource;
import org.restheart.exchange.ByteArrayProxyResponse;
import org.restheart.exchange.Exchange;
import org.restheart.exchange.ProxyRequest;
import org.restheart.exchange.ProxyResponse;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.http.HttpExchange;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Passes requests on to a backend with the client of the JDK. It does not pass on a WebSocket. */
final class Proxy extends PipelinedHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(Proxy.class);
    /** they are about one connection, and here there are two; the client of the JDK writes its own */
    private static final Set<String> HOP_BY_HOP = Set.of("connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "proxy-connection",
            "te", "trailer", "transfer-encoding", "upgrade", "expect", "content-length", "http2-settings");
    /** written here for each request; the others, such as those with the authenticated account, go to the backend */
    private static final Set<String> FORWARDED = Set.of("x-forwarded-for", "x-forwarded-host", "x-forwarded-proto", "x-forwarded-server", "x-forwarded-port");
    private static final Map<String, String> STANDARD = Stream.of("Accept-Ranges", "Age", "Allow", "Cache-Control", "Content-Disposition",
            "Content-Encoding", "Content-Language", "Content-Location", "Content-Range", "Content-Security-Policy", "Content-Type", "Date", "ETag",
            "Expires", "Last-Modified", "Link", "Location", "Referrer-Policy", "Retry-After", "Server", "Set-Cookie", "Strict-Transport-Security",
            "Vary", "Via", "WWW-Authenticate", "X-Content-Type-Options", "X-Frame-Options")
            .collect(Collectors.toUnmodifiableMap(name -> name.toLowerCase(Locale.ROOT), name -> name));
    private static final String ALLOWED = "jdk.httpclient.allowRestrictedHeaders";

    private final ProxiedResource resource;
    private final List<URI> targets;
    private final PipelinedHandler onResponse;
    private final boolean needsContent;
    private final AtomicInteger next = new AtomicInteger();
    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    Proxy(final ProxiedResource resource, final List<URI> targets, final PipelinedHandler onResponse, final boolean needsContent) {
        this.resource = resource;
        this.targets = List.copyOf(targets);
        this.onResponse = onResponse;
        this.needsContent = needsContent;
    }

    /** The client of the JDK refuses to set Host unless told otherwise, before it is used the first time. */
    static void allowHostHeader() {
        final var allowed = System.getProperty(ALLOWED);
        if (allowed == null) {
            System.setProperty(ALLOWED, "host");
        } else if (Arrays.stream(allowed.split(",")).noneMatch(h -> h.strip().equalsIgnoreCase("host"))) {
            System.setProperty(ALLOWED, allowed + ",host");
        }
    }

    @Override
    public void handleRequest(final HttpExchange exchange) throws Exception {
        if (exchange.requestHeaders().contains("Upgrade") && "websocket".equalsIgnoreCase(exchange.requestHeaders().first("Upgrade"))) {
            end(exchange, HttpStatus.SC_NOT_IMPLEMENTED);
            return;
        }

        HttpResponse<InputStream> answer = null;
        for (int i = 0; i < targets.size() && answer == null; i++) {
            final var target = targets.get(Math.floorMod(next.getAndIncrement(), targets.size()));
            try {
                answer = client.send(request(exchange, target), BodyHandlers.ofInputStream());
            } catch (final ConnectException | HttpConnectTimeoutException e) {
                // nothing of the request has been sent: the next backend can have it
                LOGGER.warn("Cannot connect to the backend {}: {}", target, e.toString());
            } catch (final IOException e) {
                LOGGER.warn("Error from the backend {}: {}", target, e.toString());
                break;
            }
        }
        if (answer == null) {
            end(exchange, HttpStatus.SC_SERVICE_UNAVAILABLE);
            return;
        }

        try (var body = answer.body()) {
            respond(exchange, answer, body);
        }
    }

    private HttpRequest request(final HttpExchange exchange, final URI target) throws IOException {
        final var headers = exchange.requestHeaders();
        final var ret = HttpRequest.newBuilder(address(exchange, target)).method(exchange.method(), body(exchange));

        final var skipped = connectionHeaders(headers.first("Connection"));
        headers.forEach((name, value) -> {
            final var lower = name.toLowerCase(Locale.ROOT);
            if (!skipped.contains(lower) && !lower.equals("host") && !FORWARDED.contains(lower) && !(needsContent && lower.equals("accept-encoding"))) {
                ret.header(name, value);
            }
        });
        if (needsContent) {
            ret.setHeader("Accept-Encoding", "identity"); // interceptors do not deal with compressed content
        }

        final var host = headers.first("Host");
        if (host != null) {
            if (resource.rewriteHostHeader()) {
                ret.setHeader("X-Forwarded-Host", host);
            } else {
                ret.setHeader("Host", host);
            }
        }
        final var peer = exchange.remoteAddress();
        ret.setHeader("X-Forwarded-For", peer.getAddress() == null ? peer.getHostString() : peer.getAddress().getHostAddress());
        ret.setHeader("X-Forwarded-Proto", exchange.scheme());
        ret.setHeader("X-Forwarded-Server", exchange.hostName());
        ret.setHeader("X-Forwarded-Port", String.valueOf(exchange.localAddress().getPort()));
        return ret.build();
    }

    /** What the client asked for, without the location of the proxy, after the path of the backend. */
    private static URI address(final HttpExchange exchange, final URI target) {
        var path = exchange.uri();
        if (!path.startsWith("/")) {
            path = URI.create(path).getRawPath();
        }
        if (!exchange.resolvedPath().isEmpty() && path.startsWith(exchange.resolvedPath())) {
            path = path.substring(exchange.resolvedPath().length());
        }
        final var base = target.getRawPath() == null || target.getRawPath().equals("/") ? "" : target.getRawPath();
        final var query = exchange.queryString();
        return URI.create(target.getScheme() + "://" + target.getRawAuthority()
                + base + (path.isEmpty() || path.startsWith("/") ? path : "/" + path) + (query.isEmpty() ? "" : "?" + query));
    }

    private static BodyPublisher body(final HttpExchange exchange) throws IOException {
        final var read = ProxyRequest.content(exchange);
        if (read != null) {
            return read.byteSize() == 0 ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(read.toArray(ValueLayout.JAVA_BYTE));
        }
        final var body = exchange.requestBody();
        if (!body.isPresent()) {
            return BodyPublishers.noBody();
        }
        final var in = body.stream();
        final var stream = BodyPublishers.ofInputStream(() -> in);
        return body.length() > 0 ? BodyPublishers.fromPublisher(stream, body.length()) : stream;
    }

    private static Set<String> connectionHeaders(final String connection) {
        if (connection == null) {
            return HOP_BY_HOP;
        }
        final var ret = new HashSet<>(HOP_BY_HOP);
        for (final var name : connection.split(",")) {
            ret.add(name.strip().toLowerCase(Locale.ROOT));
        }
        return ret;
    }

    /**
     * The client of the JDK gives the names in lower case. HTTP makes no difference, some clients do:
     * they get the standard ones as servers usually write them, such as Content-Type, and the others as they are.
     */
    static String usualCase(final String name) {
        return STANDARD.getOrDefault(name, name);
    }

    private void respond(final HttpExchange exchange, final HttpResponse<InputStream> answer, final InputStream body) throws Exception {
        exchange.status(answer.statusCode());
        final var skipped = connectionHeaders(answer.headers().firstValue("Connection").orElse(null));
        final var headers = exchange.responseHeaders();
        answer.headers().map().forEach((name, values) -> {
            if (!name.startsWith(":") && !skipped.contains(name.toLowerCase(Locale.ROOT))) {
                final var usual = usualCase(name);
                headers.remove(usual);
                values.forEach(value -> headers.add(usual, value));
            }
        });

        byte[] content = null;
        if (needsContent) {
            content = body.readNBytes(Exchange.MAX_CONTENT_SIZE + 1);
            if (content.length > Exchange.MAX_CONTENT_SIZE) {
                LOGGER.error("The response of the backend is larger than {} bytes and an interceptor needs it whole", Exchange.MAX_CONTENT_SIZE);
                headers.clear();
                end(exchange, HttpStatus.SC_BAD_GATEWAY);
                return;
            }
            ProxyResponse.content(exchange, MemorySegment.ofArray(content));
        }

        onResponse.handleRequest(exchange);
        final int status = ByteArrayProxyResponse.of(exchange).status();
        if (status > 0) {
            exchange.status(status);
        }

        if (needsContent) {
            final var changed = ProxyResponse.content(exchange);
            exchange.send(new ByteBuffer[] {ByteBuffer.wrap(changed == null ? new byte[0] : changed.toArray(ValueLayout.JAVA_BYTE))});
            return;
        }
        final long length = answer.headers().firstValueAsLong("Content-Length").orElse(-1);
        if (length >= 0) {
            headers.set("Content-Length", length);
        }
        if (length == 0 || "HEAD".equals(exchange.method()) || exchange.status() == 204 || exchange.status() == 304) {
            exchange.end();
            return;
        }
        final var out = exchange.responseStream();
        final var buffer = new byte[16 * 1024];
        int n;
        while ((n = body.read(buffer)) >= 0) {
            out.write(buffer, 0, n);
            if (length < 0) {
                out.flush(); // the backend may be sending events: they do not wait for a full buffer
            }
        }
        out.close();
    }

    private static void end(final HttpExchange exchange, final int status) {
        exchange.status(status);
        exchange.end();
    }
}
