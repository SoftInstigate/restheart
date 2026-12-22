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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;

import org.restheart.http.BodyTooLargeException;
import org.restheart.http.RequestBody;
import org.restheart.utils.ChannelReader;

import io.undertow.UndertowOptions;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.RequestTooBigException;

/**
 * The {@link RequestBody} of a request received by Undertow. A body read before the pipeline, see
 * {@link BufferedContent}, is returned with no copy; any other body is read from the request.
 */
final class UndertowRequestBody implements RequestBody {
    private final HttpServerExchange exchange;

    UndertowRequestBody(final HttpServerExchange exchange) {
        this.exchange = exchange;
    }

    @Override
    public boolean isPresent() {
        // no Content-Length does not mean no body: chunked requests have none (#793)
        return BufferedContent.get(exchange) != null || BufferedContent.hasBody(exchange);
    }

    @Override
    public long length() {
        final var buffered = BufferedContent.get(exchange);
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
        final byte[] content;
        try {
            content = ChannelReader.readBytes(exchange);
        } catch (RequestTooBigException e) {
            throw new BodyTooLargeException(exchange.getMaxEntitySize(), e);
        }
        return content == null ? new byte[0] : content;
    }

    @Override
    public InputStream stream() throws IOException {
        final var buffered = BufferedContent.get(exchange);
        if (buffered != null) {
            return new ByteArrayInputStream(buffered);
        }
        if (!exchange.isBlocking()) {
            exchange.startBlocking();
        }
        limitMultipart();
        return new Limited(exchange.getInputStream());
    }

    /** A form with files has a limit of its own, MULTIPART_MAX_ENTITY_SIZE, where the server sets no other. */
    private void limitMultipart() {
        if (BufferedContent.get(exchange) == null && exchange.getMaxEntitySize() <= 0 && Exchange.isContentTypeMultipartFormData(exchange)) {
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
