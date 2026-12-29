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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;

import org.restheart.http.BodyTooLargeException;
import org.restheart.http.RequestBodySource;
import org.restheart.exchange.BufferedContent;
import org.restheart.exchange.Exchange;
import io.undertow.util.Headers;

import io.undertow.UndertowOptions;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.RequestTooBigException;

/**
 * The body of a request received by Undertow. A body read before the pipeline, see
 * {@link BufferedContent}, is returned with no copy; any other body is read from the request.
 */
final class UndertowRequestBody implements RequestBodySource {
    private final HttpServerExchange exchange;

    UndertowRequestBody(final HttpServerExchange exchange) {
        this.exchange = exchange;
    }

    @Override
    public boolean isPresent() {
        // no Content-Length does not mean no body: chunked requests have none (#793)
        return BufferedContent.get(UndertowHttpExchange.of(exchange)) != null || hasBody(exchange);
    }

    @Override
    public long length() {
        final var buffered = BufferedContent.get(UndertowHttpExchange.of(exchange));
        return buffered != null ? buffered.length : exchange.getRequestContentLength();
    }

    @Override
    public MemorySegment content() throws IOException {
        return MemorySegment.ofArray(bytes());
    }

    @Override
    public byte[] bytes() throws IOException {
        if (!isPresent()) {
            return new byte[0];
        }
        limitMultipart();
        final var buffered = BufferedContent.get(UndertowHttpExchange.of(exchange));
        if (buffered != null) {
            return buffered;
        }
        // on a thread that may wait, the read waits for the whole body, as stream() does. On the thread of the I/O it
        // cannot: there the receiver of Undertow gives the body only if it has all arrived already
        if (!exchange.isBlocking() && !exchange.isInIoThread()) {
            exchange.startBlocking();
        }
        final var received = new byte[1][];
        final var failure = new IOException[1];
        exchange.getRequestReceiver().receiveFullBytes(
                (ex, data) -> received[0] = data,
                (ex, ioe) -> failure[0] = ioe);
        if (failure[0] instanceof RequestTooBigException e) {
            throw new BodyTooLargeException(exchange.getMaxEntitySize(), e);
        } else if (failure[0] != null) {
            throw failure[0];
        }
        if (received[0] == null) {
            // the receiver returned before the end of the body, which is still arriving: an empty body here would
            // be taken for the body of the request, by a service or by the backend of a proxy
            throw new IOException("The body of the request has not arrived yet, and this thread cannot wait for it: "
                    + "it must be read by a blocking service, or be within the limit of what is read in advance");
        }
        return received[0];
    }

    @Override
    public InputStream stream() throws IOException {
        final var buffered = BufferedContent.get(UndertowHttpExchange.of(exchange));
        if (buffered != null) {
            return new ByteArrayInputStream(buffered);
        }
        if (!exchange.isBlocking()) {
            exchange.startBlocking();
        }
        limitMultipart();
        return new Limited(exchange.getInputStream());
    }

    /** Whether the request declares a body: a positive Content-Length or a Transfer-Encoding. */
    static boolean hasBody(final HttpServerExchange exchange) {
        return exchange.getRequestContentLength() > 0 || exchange.getRequestHeaders().contains(Headers.TRANSFER_ENCODING);
    }

    /** A form with files has a limit of its own, MULTIPART_MAX_ENTITY_SIZE, where the server sets no other. */
    private void limitMultipart() {
        if (BufferedContent.get(UndertowHttpExchange.of(exchange)) == null && exchange.getMaxEntitySize() <= 0 && Exchange.isContentTypeMultipartFormData(UndertowHttpExchange.of(exchange))) {
            final long limit = exchange.getConnection().getUndertowOptions().get(UndertowOptions.MULTIPART_MAX_ENTITY_SIZE,
                    UndertowOptions.DEFAULT_MULTIPART_MAX_ENTITY_SIZE);

            if (limit > 0) {
                exchange.setMaxEntitySize(limit);
            }
        }
    }

    /** Reports a body over the limit with the exception of RESTHeart. */
    private final class Limited extends java.io.FilterInputStream {
        Limited(final InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            try {
                return super.read();
            } catch (RequestTooBigException e) {
                throw new BodyTooLargeException(exchange.getMaxEntitySize(), e);
            }
        }

        @Override
        public int read(final byte[] bytes, final int from, final int length) throws IOException {
            try {
                return super.read(bytes, from, length);
            } catch (RequestTooBigException e) {
                throw new BodyTooLargeException(exchange.getMaxEntitySize(), e);
            }
        }
    }
}
