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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;

import org.restheart.exchange.BufferedContent;

/**
 * The body a server received, with the limit of the single request and the count of the bytes read.
 * Both belong to the exchange, so every {@link HttpExchange#requestBody()} of a request sees them.
 */
public final class MeteredRequestBody implements RequestBody {
    private static final class Meter {
        private volatile long max = -1;
        private volatile long read;
    }

    private final HttpExchange exchange;
    private final RequestBodySource source;

    /**
     * @param exchange the exchange of the request
     * @param source   the body, as the server received it
     */
    public MeteredRequestBody(final HttpExchange exchange, final RequestBodySource source) {
        this.exchange = exchange;
        this.source = source;
    }

    private Meter meter() {
        final var state = exchange.state();
        if (!(state.requestBodyMeter instanceof Meter)) {
            state.requestBodyMeter = new Meter();
        }
        return (Meter) state.requestBodyMeter;
    }

    private long max() {
        return exchange.state().requestBodyMeter instanceof Meter meter ? meter.max : -1;
    }

    @Override
    public void maxSize(final long bytes) {
        meter().max = bytes;
    }

    @Override
    public long bytesRead() {
        final var buffered = BufferedContent.get(exchange);
        if (buffered != null) {
            return buffered.length;
        }
        return exchange.state().requestBodyMeter instanceof Meter meter ? meter.read : 0;
    }

    @Override
    public boolean isPresent() {
        return source.isPresent();
    }

    @Override
    public long length() {
        return source.length();
    }

    /** @return true if the body must be counted while it is read: there is a limit, and the length is not declared */
    private boolean checkDeclaredLength() throws BodyTooLargeException {
        final var max = max();
        if (max >= 0 && source.length() > max) {
            throw new BodyTooLargeException(max, null);
        }
        return max >= 0 && source.length() < 0 && source.isPresent();
    }

    @Override
    public MemorySegment content() throws IOException {
        if (checkDeclaredLength()) {
            return MemorySegment.ofArray(stream().readAllBytes());
        }
        final var content = source.content();
        meter().read = content.byteSize();
        return content;
    }

    @Override
    public byte[] bytes() throws IOException {
        if (checkDeclaredLength()) {
            return stream().readAllBytes();
        }
        final var bytes = source.bytes();
        meter().read = bytes.length;
        return bytes;
    }

    @Override
    public InputStream stream() throws IOException {
        checkDeclaredLength();
        return new Counted(source.stream(), meter());
    }

    private static final class Counted extends FilterInputStream {
        private final Meter meter;

        Counted(final InputStream in, final Meter meter) {
            super(in);
            this.meter = meter;
        }

        private void count(final long bytes) throws BodyTooLargeException {
            meter.read += bytes;
            if (meter.max >= 0 && meter.read > meter.max) {
                throw new BodyTooLargeException(meter.max, null);
            }
        }

        @Override
        public int read() throws IOException {
            final int b = super.read();
            if (b >= 0) {
                count(1);
            }
            return b;
        }

        @Override
        public int read(final byte[] bytes, final int from, final int length) throws IOException {
            final int n = super.read(bytes, from, length);
            if (n > 0) {
                count(n);
            }
            return n;
        }

        @Override
        public long skip(final long n) throws IOException {
            final long skipped = super.skip(n);
            count(skipped);
            return skipped;
        }

        @Override
        public boolean markSupported() {
            return false;
        }
    }
}
