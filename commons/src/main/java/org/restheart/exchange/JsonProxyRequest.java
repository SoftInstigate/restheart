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
import java.nio.charset.StandardCharsets;

import org.restheart.utils.BuffersUtils;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import io.undertow.connector.PooledByteBuffer;
import io.undertow.server.HttpServerExchange;

/**
 * The request of a proxied resource, with the content as JSON. The content is
 * in memory only for the interceptors registered with {@code requiresContent = true}.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class JsonProxyRequest extends ProxyRequest<JsonElement> {
    /**
     * Constructs a new JsonProxyRequest wrapping the given HTTP exchange.
     * <p>
     * This constructor is protected and should only be called by factory methods
     * or subclasses. Use {@link #of(HttpServerExchange)} to create instances.
     * </p>
     *
     * @param exchange the HTTP server exchange to wrap
     */
    protected JsonProxyRequest(org.restheart.http.HttpExchange exchange) {
        super(exchange);
    }

    /**
     * @param exchange the exchange of the request
     * @return the same as {@link #of(io.undertow.server.HttpServerExchange)}
     */
    public static JsonProxyRequest of(final org.restheart.http.HttpExchange exchange) {
        return new JsonProxyRequest(exchange);
    }

    /**
     * Factory method to create a JsonProxyRequest from an HTTP exchange.
     * <p>
     * This method creates a new JsonProxyRequest instance for handling
     * JSON content in proxy scenarios. The request will be configured to
     * handle JsonElement content efficiently with proper buffering support.
     * </p>
     *
     * @param exchange the HTTP server exchange containing the JSON request
     * @return a new JsonProxyRequest instance
     */
    public static JsonProxyRequest of(HttpServerExchange exchange) {
        return of(UndertowHttpExchange.of(exchange));
    }

    /**
     * @return the content of the request, JSON null when it is empty, null when it is not in memory
     * @throws IOException if it is not JSON
     */
    @Override
    public JsonElement readContent() throws IOException {
        if (!isContentAvailable()) {
            return null;
        }

        try {
            return JsonParser.parseString(new String(bytes(), StandardCharsets.UTF_8));
        } catch (JsonParseException ex) {
            throw new IOException("Error parsing json", ex);
        }
    }

    /**
     * Replaces the content of the request, which becomes JSON and updates its length.
     *
     * @param content the new content, or null for none
     * @throws IOException never
     */
    @Override
    public void writeContent(JsonElement content) throws IOException {
        contentTypeAsJson();
        final byte[] bytes = content == null ? new byte[0] : content.toString().getBytes(StandardCharsets.UTF_8);
        content(http, bytes);
        headers().set(HttpHeaders.CONTENT_LENGTH, bytes.length);
    }
}
