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

import java.io.IOException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Text written as UTF-8 straight into a {@link ResponseBody}, with no String in between.
 *
 * <p>It keeps one region of the body until the region is full, so many small writes, such as the
 * tokens of a JSON writer, cost no call to the body each. {@link #flush()} and {@link #close()}
 * report the bytes written; nothing else may write to the body until then.</p>
 *
 * <p>Unpaired surrogates are written as {@code '?'}, as {@link String#getBytes} does.</p>
 */
public final class Utf8Writer extends Writer {
    private static final int REGION = 4096;
    /** From this length a String is encoded with String.getBytes */
    private static final int LONG = 64;

    private final ResponseBody out;
    private ByteBuffer region;
    private char pendingHigh;

    public Utf8Writer(final ResponseBody out) {
        this.out = out;
    }

    @Override
    public void write(final int c) throws IOException {
        put((char) c);
    }

    @Override
    public void write(final char[] cbuf, final int off, final int len) throws IOException {
        for (int i = off, end = off + len; i < end; i++) {
            put(cbuf[i]);
        }
    }

    @Override
    public void write(final String str, final int off, final int len) throws IOException {
        if (len < LONG) {
            for (int i = off, end = off + len; i < end; i++) {
                put(str.charAt(i));
            }
            return;
        }
        // a long run: String.getBytes is vectorized by the JDK, much faster than a loop on chars.
        // The edges go through put(), which keeps a surrogate pair split across two writes.
        int start = off;
        int end = off + len;
        if (pendingHigh != 0) {
            put(str.charAt(start++));
        }
        final boolean holdLast = Character.isHighSurrogate(str.charAt(end - 1));
        if (holdLast) {
            end--;
        }
        if (end > start) {
            putBytes(str.substring(start, end).getBytes(StandardCharsets.UTF_8));
        }
        if (holdLast) {
            put(str.charAt(off + len - 1));
        }
    }

    private void putBytes(final byte[] bytes) throws IOException {
        int pos = 0;
        while (pos < bytes.length) {
            if (region == null || !region.hasRemaining()) {
                next();
            }
            final int n = Math.min(region.remaining(), bytes.length - pos);
            region.put(bytes, pos, n);
            pos += n;
        }
    }

    private void put(final char c) throws IOException {
        if (region == null || region.remaining() < 4) {
            next();
        }
        if (pendingHigh != 0) {
            final var high = pendingHigh;
            pendingHigh = 0;
            if (Character.isLowSurrogate(c)) {
                final int cp = Character.toCodePoint(high, c);
                region.put((byte) (0xF0 | (cp >> 18)));
                region.put((byte) (0x80 | ((cp >> 12) & 0x3F)));
                region.put((byte) (0x80 | ((cp >> 6) & 0x3F)));
                region.put((byte) (0x80 | (cp & 0x3F)));
                return;
            }
            region.put((byte) '?');
            if (region.remaining() < 4) {
                next();
            }
        }
        if (c < 0x80) {
            region.put((byte) c);
        } else if (c < 0x800) {
            region.put((byte) (0xC0 | (c >> 6)));
            region.put((byte) (0x80 | (c & 0x3F)));
        } else if (Character.isHighSurrogate(c)) {
            pendingHigh = c;
        } else if (Character.isLowSurrogate(c)) {
            region.put((byte) '?');
        } else {
            region.put((byte) (0xE0 | (c >> 12)));
            region.put((byte) (0x80 | ((c >> 6) & 0x3F)));
            region.put((byte) (0x80 | (c & 0x3F)));
        }
    }

    /** Reports the filled part of the current region and asks the body for a new one. */
    private void next() throws IOException {
        release();
        region = out.buffer(REGION).asByteBuffer();
    }

    private void release() {
        if (region != null) {
            out.advance(region.position());
            region = null;
        }
    }

    @Override
    public void flush() {
        release();
    }

    @Override
    public void close() throws IOException {
        if (pendingHigh != 0) {
            pendingHigh = 0;
            if (region == null || !region.hasRemaining()) {
                next();
            }
            region.put((byte) '?');
        }
        release();
    }
}
