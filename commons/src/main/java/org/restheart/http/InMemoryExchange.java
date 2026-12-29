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
package org.restheart.http;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An {@link HttpExchange} with no server: the request is given in memory and the response is kept
 * in memory. For tests, and for running a service without a network.
 */
public final class InMemoryExchange implements HttpExchange {
    private final String method;
    private final String path;
    private String queryString;
    private final Map<String, Deque<String>> queryParameters = new LinkedHashMap<>();
    private final Headers requestHeaders = new SimpleHeaders();
    private final Headers responseHeaders = new SimpleHeaders();
    private final byte[] requestBody;
    private final ExchangeState state = new ExchangeState();
    private final Map<String, Object> attachments = new HashMap<>();
    private String relativePath;
    private String resolvedPath = "";
    private int status = 200;
    private byte[] responseBody;
    private boolean complete;
    private java.io.ByteArrayOutputStream stream;
    private final java.util.List<Runnable> onComplete = new java.util.ArrayList<>();

    /**
     * @param method the method, such as GET
     * @param uri the path, with the query string if any
     * @param body the body of the request, or null
     */
    public InMemoryExchange(final String method, final String uri, final byte[] body) {
        this.method = method;
        final int q = uri.indexOf('?');
        this.path = q < 0 ? uri : uri.substring(0, q);
        this.queryString = q < 0 ? "" : uri.substring(q + 1);
        this.relativePath = this.path;
        this.requestBody = body == null ? new byte[0] : body;
        if (!queryString.isEmpty()) {
            for (var pair : queryString.split("&")) {
                final int e = pair.indexOf('=');
                final var name = URLDecoder.decode(e < 0 ? pair : pair.substring(0, e), StandardCharsets.UTF_8);
                final var value = e < 0 ? "" : URLDecoder.decode(pair.substring(e + 1), StandardCharsets.UTF_8);
                queryParameters.computeIfAbsent(name, k -> new ArrayDeque<>()).add(value);
            }
        }
    }

    /** @return the body of the response, or null if none was sent */
    public byte[] responseBody() {
        return responseBody == null && stream != null ? stream.toByteArray() : responseBody;
    }

    @Override
    public String method() {
        return method;
    }

    @Override
    public String path() {
        return path;
    }

    @Override
    public String relativePath() {
        return relativePath;
    }

    @Override
    public void relativePath(final String relativePath) {
        this.relativePath = relativePath;
    }

    @Override
    public String resolvedPath() {
        return resolvedPath;
    }

    @Override
    public void resolvedPath(final String resolvedPath) {
        this.resolvedPath = resolvedPath;
    }

    @Override
    public String queryString() {
        return queryString;
    }

    @Override
    public void queryString(final String queryString) {
        this.queryString = queryString;
    }

    @Override
    public String decodedQueryString() {
        return URLDecoder.decode(queryString, StandardCharsets.UTF_8);
    }

    @Override
    public Map<String, Deque<String>> queryParameters() {
        return queryParameters;
    }

    @Override
    public String uri() {
        return path;
    }

    @Override
    public String url() {
        return "http://" + hostAndPort() + path;
    }

    @Override
    public String scheme() {
        return "http";
    }

    @Override
    public String protocol() {
        return "HTTP/1.1";
    }

    @Override
    public String hostName() {
        return hostAndPort().replaceFirst(":\\d+$", "");
    }

    @Override
    public String hostAndPort() {
        return requestHeaders.contains("Host") ? requestHeaders.first("Host") : "localhost";
    }

    @Override
    public boolean isSecure() {
        return false;
    }

    @Override
    public boolean isConnectionSecure() {
        return false;
    }

    @Override
    public InetSocketAddress remoteAddress() {
        return new InetSocketAddress("127.0.0.1", 0);
    }

    @Override
    public InetSocketAddress peerAddress() {
        return remoteAddress();
    }

    @Override
    public InetSocketAddress localAddress() {
        return new InetSocketAddress("127.0.0.1", 0);
    }

    @Override
    public Headers requestHeaders() {
        return requestHeaders;
    }

    @Override
    public String requestCookie(final String name) {
        final var headers = requestHeaders.all("Cookie");
        if (headers == null) {
            return null; // no header of that name
        }
        for (final var header : headers) {
            for (final var cookie : header.split(";")) {
                if (cookie.strip().startsWith(name + "=")) {
                    return cookie.strip().substring(name.length() + 1);
                }
            }
        }
        return null;
    }

    @Override
    public long requestContentLength() {
        return requestBody.length;
    }

    @Override
    public RequestBody requestBody() {
        final var replaced = org.restheart.exchange.BufferedContent.get(this);
        final var body = replaced == null ? requestBody : replaced;

        return new MeteredRequestBody(this, new RequestBodySource() {
            @Override
            public boolean isPresent() {
                return body.length > 0;
            }

            @Override
            public long length() {
                return body.length;
            }

            @Override
            public MemorySegment content() {
                return MemorySegment.ofArray(body);
            }

            @Override
            public byte[] bytes() {
                return body;
            }

            @Override
            public InputStream stream() {
                return new ByteArrayInputStream(body);
            }
        });
    }

    @Override
    public int status() {
        return status;
    }

    @Override
    public void status(final int status) {
        this.status = status;
    }

    @Override
    public Headers responseHeaders() {
        return responseHeaders;
    }

    @Override
    public boolean isResponseStarted() {
        return complete;
    }

    @Override
    public void send(final ByteBuffer[] body) {
        int size = 0;
        for (var b : body) {
            size += b.remaining();
        }
        final var out = new byte[size];
        int pos = 0;
        for (var b : body) {
            final int n = b.remaining();
            b.duplicate().get(out, pos, n);
            pos += n;
        }
        this.responseBody = out;
        end();
    }


    @Override
    public void end() {
        if (!complete) {
            complete = true;
            onComplete.forEach(Runnable::run);
        }
    }

    @Override
    public java.io.OutputStream responseStream() {
        if (stream == null) {
            stream = new java.io.ByteArrayOutputStream();
        }

        return stream;
    }

    @Override
    public void acceptSse(final java.util.function.Consumer<SseConnection> onConnect) {
        throw new UnsupportedOperationException("an exchange in memory has no connection to keep open");
    }

    @Override
    public void acceptWebSocket(final java.util.function.Consumer<WebSocketConnection> onConnect) {
        throw new UnsupportedOperationException("an exchange in memory has no connection to keep open");
    }

    @Override
    public void runBlocking(final BlockingTask task) {
        try {
            task.run();
        } catch (final Exception e) {
            org.restheart.utils.LambdaUtils.throwsSneakyException(e);
        }
    }

    @Override
    public void onComplete(final Runnable action) {
        onComplete.add(action);
    }

    @Override
    public boolean isComplete() {
        return complete;
    }

    @Override
    public boolean isResponseComplete() {
        return complete;
    }

    @Override
    public String requestId() {
        return "in-memory";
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
