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
package org.restheart.exchange;

import com.google.common.net.HttpHeaders;
import java.io.IOException;
import java.lang.reflect.Type;

import org.restheart.utils.BuffersUtils;

import com.google.common.reflect.TypeToken;

import io.undertow.connector.PooledByteBuffer;
import io.undertow.server.HttpServerExchange;

/**
 * The request of a proxied resource, with the content as bytes. The content is
 * in memory only for the interceptors registered with {@code requiresContent = true}.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class ByteArrayProxyRequest extends ProxyRequest<byte[]> {
    /**
     * Constructs a new ByteArrayProxyRequest wrapping the given HTTP exchange.
     * <p>
     * This constructor is protected and should only be called by factory methods
     * or subclasses. Use {@link #of(HttpServerExchange)} to create instances.
     * </p>
     *
     * @param exchange the HTTP server exchange to wrap
     */
    protected ByteArrayProxyRequest(org.restheart.http.HttpExchange exchange) {
        super(exchange);
    }

    /**
     * @param exchange the exchange of the request
     * @return the same as {@link #of(io.undertow.server.HttpServerExchange)}
     */
    public static ByteArrayProxyRequest of(final org.restheart.http.HttpExchange exchange) {
        return new ByteArrayProxyRequest(exchange);
    }

    /**
     * Factory method to create a ByteArrayProxyRequest from an HTTP exchange.
     * <p>
     * This method creates a new ByteArrayProxyRequest instance for handling
     * binary content in proxy scenarios. The request will be configured to
     * handle byte array content efficiently.
     * </p>
     *
     * @param exchange the HTTP server exchange containing the binary request
     * @return a new ByteArrayProxyRequest instance
     */
    public static ByteArrayProxyRequest of(HttpServerExchange exchange) {
        return of(UndertowHttpExchange.of(exchange));
    }

    /** Type token for reflection and serialization support. */
    private static final Type _TYPE = new TypeToken<ByteArrayProxyRequest>(ByteArrayProxyRequest.class) {
        private static final long serialVersionUID = 7455691404944194247L;
    }.getType();

    /**
     * Returns the Type information for this class.
     * <p>
     * This method provides type information that can be used for reflection,
     * serialization, or other type-based operations. It returns a Type token
     * that preserves generic type information at runtime.
     * </p>
     *
     * @return the Type representation of this class
     */
    public static Type type() {
        return _TYPE;
    }

    /**
     * @return the content of the request
     * @throws IOException never
     */
    @Override
    public byte[] readContent() throws IOException {
        return bytes();
    }

    /**
     * Replaces the content of the request and updates its length.
     *
     * @param content the new content, or null for none
     * @throws IOException never
     */
    @Override
    public void writeContent(byte[] content) throws IOException {
        final byte[] bytes = content == null ? new byte[0] : content;
        content(http, bytes);
        headers().set(HttpHeaders.CONTENT_LENGTH, bytes.length);
    }
}
