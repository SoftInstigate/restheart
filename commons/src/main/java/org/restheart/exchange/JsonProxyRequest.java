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
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;


import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;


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
     * or subclasses. Use {@link #of(HttpExchange)} to create instances.
     * </p>
     *
     * @param exchange the HTTP server exchange to wrap
     */
    protected JsonProxyRequest(org.restheart.http.HttpExchange exchange) {
        super(exchange);
    }

    /**
     * @param exchange the exchange of the request
     * @return the same as {@link #of(org.restheart.http.HttpExchange)}
     */
    public static JsonProxyRequest of(final org.restheart.http.HttpExchange exchange) {
        return new JsonProxyRequest(exchange);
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
        content(http, MemorySegment.ofArray(bytes));
        headers().set(HttpHeaders.CONTENT_LENGTH, bytes.length);
    }
}
