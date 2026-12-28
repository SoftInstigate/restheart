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

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.restheart.http.ResponseBody;

/**
 * A response body held in memory, in chunks that grow with it: 1 KB, then twice the previous chunk
 * up to 64 KB, or the room asked for when that is larger. The server sends the chunks as they are,
 * with {@link #buffers()}, in a single gathering write.
 *
 * <p>It is the implementation of {@link ResponseBody} for a server that sends the body once the
 * service has written it all. A server that streams writes the regions into its own buffers.</p>
 */
public final class BufferedResponseBody implements ResponseBody {
    private static final int FIRST = 1024;
    private static final int MAX = 64 * 1024;

    private final List<ByteBuffer> full = new ArrayList<>(2);
    private ByteBuffer current;
    private int next = FIRST;
    private long size;

    @Override
    public MemorySegment buffer(final int minBytes) {
        if (current == null || current.remaining() < minBytes) {
            if (current != null && current.position() > 0) {
                full.add(current.flip());
            }
            current = ByteBuffer.allocate(Math.max(next, minBytes));
            next = Math.min(next * 2, MAX);
        }
        return MemorySegment.ofBuffer(current.slice());
    }

    @Override
    public void advance(final int written) {
        current.position(current.position() + written);
        size += written;
    }

    /**
     * Keeps an array as a chunk of its own, with no copy, when it is of 1 KB or more, or when it is the
     * first thing written: most responses are one array, and copying a small one would cost a chunk of
     * 1 KB for it. A small array written after something else is copied, so that many small pieces do not
     * become as many chunks. The caller must not change the array afterwards, as the contract of
     * {@link ResponseBody#write(byte[])} says.
     */
    @Override
    public void write(final byte[] data) throws java.io.IOException {
        if (data.length == 0) {
            return;
        }
        if (data.length < FIRST && (current != null || !full.isEmpty())) {
            ResponseBody.super.write(data);
            return;
        }
        if (current != null && current.position() > 0) {
            full.add(current.flip());
        }
        current = null;
        full.add(ByteBuffer.wrap(data));
        size += data.length;
    }

    /**
     * Keeps the part of the array as a chunk of its own, with no copy, when it is of 1 KB or more or the
     * first thing written, as {@link #write(byte[])} does.
     */
    @Override
    public void write(final byte[] data, final int offset, final int length) throws java.io.IOException {
        if (length == 0) {
            return;
        }
        if (length < FIRST && (current != null || !full.isEmpty())) {
            ResponseBody.super.write(data, offset, length);
            return;
        }
        if (current != null && current.position() > 0) {
            full.add(current.flip());
        }
        current = null;
        full.add(ByteBuffer.wrap(data, offset, length).slice());
        size += length;
    }

    /** @return how many bytes were written */
    public long size() {
        return size;
    }

    /** @return the chunks written, ready to be sent; the body must not be written after this call */
    public ByteBuffer[] buffers() {
        final var ret = new ArrayList<ByteBuffer>(full.size() + 1);
        for (var b : full) {
            ret.add(b.duplicate());
        }
        if (current != null && current.position() > 0) {
            ret.add(current.duplicate().flip());
        }
        return ret.toArray(ByteBuffer[]::new);
    }

    /** @return the bytes written, decoded as UTF-8 */
    public String toUtf8String() {
        final var bytes = new byte[(int) size];
        int pos = 0;
        for (var b : buffers()) {
            final int n = b.remaining();
            b.get(bytes, pos, n);
            pos += n;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
