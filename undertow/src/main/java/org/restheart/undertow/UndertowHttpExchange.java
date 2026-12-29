/*-
 * ========================LICENSE_START=================================
 * restheart-commons
 * %%
 * Copyright (C) 2019 - 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.undertow;

import java.net.InetSocketAddress;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import org.restheart.http.ExchangeState;
import org.restheart.http.Headers;
import org.restheart.http.HttpExchange;
import org.restheart.http.MeteredRequestBody;
import org.restheart.http.RequestBody;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;

/**
 * The {@link HttpExchange} of a request received by Undertow: a view over its
 * {@link HttpServerExchange}, with no copy of the request.
 *
 * <p>One instance exists for each request, kept as an attachment of the Undertow exchange, so
 * that every {@link Request} and {@link Response} of the request shares it and its
 * attachments.</p>
 */
public final class UndertowHttpExchange implements HttpExchange {
    private static final AttachmentKey<UndertowHttpExchange> KEY = AttachmentKey.create(UndertowHttpExchange.class);

    private final HttpServerExchange exchange;
    private final ExchangeState state = new ExchangeState();
    private final Map<String, Object> attachments = new HashMap<>(8);
    private Headers requestHeaders;
    private Headers responseHeaders;

    private UndertowHttpExchange(final HttpServerExchange exchange) {
        this.exchange = exchange;
    }

    /**
     * @param exchange the Undertow exchange of the request
     * @return its HttpExchange, created the first time
     */
    public static UndertowHttpExchange of(final HttpServerExchange exchange) {
        var ret = exchange.getAttachment(KEY);
        if (ret == null) {
            ret = new UndertowHttpExchange(exchange);
            exchange.putAttachment(KEY, ret);
        }
        return ret;
    }

    /**
     * @param exchange an exchange of RESTHeart received by Undertow
     * @return its Undertow exchange, for the code not yet ported (#864)
     * @throws IllegalArgumentException if the exchange was not received by Undertow
     */
    public static HttpServerExchange undertow(final HttpExchange exchange) {
        if (exchange instanceof UndertowHttpExchange u) {
            return u.exchange;
        }
        throw new IllegalArgumentException("not an exchange received by Undertow: " + exchange);
    }

    /** @return the Undertow exchange, for the code not yet ported (#864) */
    public HttpServerExchange undertowExchange() {
        return exchange;
    }

    @Override
    public String method() {
        return exchange.getRequestMethod().toString();
    }

    @Override
    public String path() {
        return exchange.getRequestPath();
    }

    @Override
    public String relativePath() {
        return exchange.getRelativePath();
    }

    @Override
    public void relativePath(final String relativePath) {
        exchange.setRelativePath(relativePath);
    }

    @Override
    public String resolvedPath() {
        return exchange.getResolvedPath();
    }

    @Override
    public void resolvedPath(final String resolvedPath) {
        exchange.setResolvedPath(resolvedPath);
    }

    @Override
    public void queryString(final String queryString) {
        exchange.setQueryString(queryString);
    }

    @Override
    public java.nio.charset.Charset urlCharset() {
        final var name = exchange.getConnection().getUndertowOptions().get(io.undertow.UndertowOptions.URL_CHARSET);
        try {
            return name == null ? java.nio.charset.StandardCharsets.UTF_8 : java.nio.charset.Charset.forName(name);
        } catch (final IllegalArgumentException unknown) {
            return java.nio.charset.StandardCharsets.UTF_8;
        }
    }

    @Override
    public String queryString() {
        return exchange.getQueryString();
    }

    @Override
    public String decodedQueryString() {
        return exchange.getDecodedQueryString();
    }

    @Override
    public String requestCookie(final String name) {
        final var cookie = exchange.getRequestCookie(name);
        return cookie == null ? null : cookie.getValue();
    }

    @Override
    public Map<String, Deque<String>> queryParameters() {
        return exchange.getQueryParameters();
    }

    @Override
    public String uri() {
        return exchange.getRequestURI();
    }

    @Override
    public String url() {
        return exchange.getRequestURL();
    }

    @Override
    public String scheme() {
        return exchange.getRequestScheme();
    }

    @Override
    public String protocol() {
        return exchange.getProtocol().toString();
    }

    @Override
    public String hostName() {
        return exchange.getHostName();
    }

    @Override
    public String hostAndPort() {
        return exchange.getHostAndPort();
    }

    @Override
    public boolean isSecure() {
        return exchange.isSecure();
    }

    @Override
    public boolean isConnectionSecure() {
        final var connection = exchange.getConnection();
        final var session = connection.getSslSession();
        final var info = connection.getSslSessionInfo();
        return (session != null && session.isValid())
                || (info != null && info.getSSLSession() != null && info.getSSLSession().isValid());
    }

    @Override
    public InetSocketAddress remoteAddress() {
        return exchange.getSourceAddress();
    }

    @Override
    public InetSocketAddress peerAddress() {
        return (InetSocketAddress) exchange.getConnection().getPeerAddress();
    }

    @Override
    public InetSocketAddress localAddress() {
        return (InetSocketAddress) exchange.getConnection().getLocalAddress();
    }

    @Override
    public Headers requestHeaders() {
        if (requestHeaders == null) {
            final var map = exchange.getRequestHeaders();
            // an exchange without headers, as a test double may be
            if (map == null) {
                return null;
            }
            requestHeaders = new UndertowHeaders(map);
        }
        return requestHeaders;
    }

    @Override
    public long requestContentLength() {
        return exchange.getRequestContentLength();
    }

    @Override
    public RequestBody requestBody() {
        return new MeteredRequestBody(this, new UndertowRequestBody(exchange));
    }

    @Override
    public int status() {
        return exchange.getStatusCode();
    }

    @Override
    public void status(final int status) {
        exchange.setStatusCode(status);
    }

    @Override
    public Headers responseHeaders() {
        if (responseHeaders == null) {
            final var map = exchange.getResponseHeaders();
            if (map == null) {
                return null;
            }
            responseHeaders = new UndertowHeaders(map);
        }
        return responseHeaders;
    }

    @Override
    public boolean isResponseStarted() {
        return exchange.isResponseStarted();
    }

    @Override
    public void send(final java.nio.ByteBuffer[] body) {
        exchange.getResponseSender().send(body);
    }

    @Override
    public void end() {
        exchange.endExchange();
    }

    @Override
    public void endWithoutBody() {
        final var encoding = exchange.getRequestHeaders().getFirst("Transfer-Encoding");
        // the channel is shut down only if the body is not chunked, otherwise Undertow fails with
        // UT000029: Channel was closed mid chunk
        if (encoding == null || !encoding.startsWith("chunked")) {
            final var requestChannel = exchange.getRequestChannel();
            if (requestChannel != null) {
                try {
                    requestChannel.shutdownReads();
                } catch (java.io.IOException ie) {
                    // the request is refused anyway
                }
            }
        }
        exchange.endExchange();
    }

    @Override
    public boolean isComplete() {
        return exchange.isComplete();
    }

    @Override
    public boolean isResponseComplete() {
        return exchange.isResponseComplete();
    }

    @Override
    public java.io.OutputStream responseStream() {
        if (!exchange.isBlocking()) {
            exchange.startBlocking();
        }
        return exchange.getOutputStream();
    }

    @Override
    public void acceptSse(final java.util.function.Consumer<org.restheart.http.SseConnection> onConnect) {
        handle(new io.undertow.server.handlers.sse.ServerSentEventHandler(
                (connection, lastEventId) -> onConnect.accept(new UndertowSseConnection(this, connection))));
    }

    @Override
    public void acceptWebSocket(final java.util.function.Consumer<org.restheart.http.WebSocketConnection> onConnect) {
        handle(io.undertow.Handlers.websocket(
                (handshake, channel) -> UndertowWebSocketConnection.open(this, channel, onConnect)));
    }

    private void handle(final io.undertow.server.HttpHandler handler) {
        try {
            handler.handleRequest(exchange);
        } catch (final RuntimeException e) {
            throw e;
        } catch (final java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (final Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void runBlocking(final BlockingTask task) {
        if (exchange.isInIoThread()) {
            exchange.startBlocking();
            exchange.dispatch(org.restheart.utils.ThreadsUtils.virtualThreadsExecutor(), ex -> task.run());
            return;
        }
        // already off the IO thread, e.g. dispatched to the XNIO worker by HttpContinueAcceptingHandler
        // after sending 100 Continue: the exchange is not blocking yet (#795)
        if (!exchange.isBlocking()) {
            exchange.startBlocking();
        }
        try {
            task.run();
        } catch (final Exception e) {
            org.restheart.utils.LambdaUtils.throwsSneakyException(e);
        }
    }

    @Override
    public void onComplete(final Runnable action) {
        exchange.addExchangeCompleteListener((ex, next) -> {
            try {
                action.run();
            } finally {
                next.proceed();
            }
        });
    }

    @Override
    public String requestId() {
        return exchange.getRequestId();
    }

    @Override
    public ExchangeState state() {
        return state;
    }

    @Override
    public Map<String, Object> attachments() {
        return attachments;
    }
}
