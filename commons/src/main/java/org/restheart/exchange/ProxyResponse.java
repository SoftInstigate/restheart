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

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import org.restheart.http.HttpExchange;
import org.restheart.utils.HttpStatus;

/**
 * The response of a proxied resource. Interceptors at RESPONSE and RESPONSE_ASYNC see it before it goes to the client.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @param <T> the type the content is read and written as
 */
public abstract class ProxyResponse<T> extends Response<T> implements BufferedExchange<T> {
    private static final String CONTENT_KEY = "restheart.proxy-response-content";

    protected ProxyResponse(final HttpExchange exchange) {
        super(exchange);
    }

    /**
     * For who reads the content off the connection and who sends it on. The memory may be on the heap
     * or outside of it, as the server has it: it is valid until the exchange is complete.
     *
     * @param exchange the exchange
     * @return the content of the response, or null if it is not in memory
     */
    public static MemorySegment content(final HttpExchange exchange) {
        return (MemorySegment) exchange.attachments().get(CONTENT_KEY);
    }

    /**
     * @param exchange the exchange
     * @param content the content of the response, or null to drop it
     */
    public static void content(final HttpExchange exchange, final MemorySegment content) {
        if (content == null) {
            exchange.attachments().remove(CONTENT_KEY);
        } else {
            exchange.attachments().put(CONTENT_KEY, content);
        }
    }

    /** The content on the heap: copied, unless it is a whole array already. */
    protected final byte[] bytes() {
        final var content = content(http);
        if (content == null) {
            throw new IllegalStateException("Response content is not available. "
                    + "Add a Response Interceptor with "
                    + "@RegisterPlugin(requiresContent = true) to make "
                    + "the content available.");
        }
        return content.heapBase().orElse(null) instanceof final byte[] array && array.length == content.byteSize()
                ? array
                : content.toArray(ValueLayout.JAVA_BYTE);
    }

    @Override
    public boolean isContentAvailable() {
        return content(http) != null;
    }

    @Override
    public void error(int code, String message, Throwable t) {
        status(code);
        contentTypeAsJson();
        inError(true);
        try {
            writeContent(getErrorContent(code, HttpStatus.getStatusText(code), message, t, false));
        } catch (IOException ioe) {
            throw new RuntimeException(ioe);
        }
    }

    /**
     * @param code the status code
     * @param httpStatusText the description of the status, or null
     * @param message the message, or null
     * @param t what went wrong, or null
     * @param includeStackTrace whether the stack trace goes into the content
     * @return the content of an error response
     * @throws IOException if it cannot be made
     */
    protected abstract T getErrorContent(int code,
                                         String httpStatusText,
                                         String message,
                                         Throwable t,
                                         boolean includeStackTrace) throws IOException;
}
