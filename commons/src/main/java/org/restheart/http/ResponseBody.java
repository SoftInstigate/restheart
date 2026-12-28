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
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * The body of a response, written straight into the memory the server sends from.
 *
 * <p>{@link #buffer(int)} returns a writable region of that memory and {@link #advance(int)} says how
 * much of it was filled: the bytes are written once, where they leave from. A region is valid only
 * until the next call to {@code buffer} or {@code advance}; it must not be kept.</p>
 *
 * <pre>{@code
 * var region = out.buffer(64);
 * int written = encodeInto(region);
 * out.advance(written);
 * }</pre>
 *
 * <p>{@link #write(MemorySegment)} is for bytes the caller already has: they are copied once.</p>
 */
public interface ResponseBody {
    /**
     * @param minBytes the room the caller needs, at least 1
     * @return a writable region of at least {@code minBytes} bytes, valid until the next call to
     *         {@code buffer} or {@code advance}
     * @throws IOException if the server cannot provide the room, e.g. the connection is closed
     */
    MemorySegment buffer(int minBytes) throws IOException;

    /**
     * @param written how many bytes of the region returned by the last {@link #buffer(int)} were
     *        filled, from its start
     */
    void advance(int written);

    /**
     * Copies the given bytes into the body.
     *
     * @param data the bytes to write
     * @throws IOException if the server cannot take them
     */
    default void write(final MemorySegment data) throws IOException {
        long offset = 0;
        final long size = data.byteSize();
        while (offset < size) {
            final var chunk = (int) Math.min(size - offset, 64 * 1024);
            final var region = buffer(chunk);
            MemorySegment.copy(data, ValueLayout.JAVA_BYTE, offset, region, ValueLayout.JAVA_BYTE, 0, chunk);
            advance(chunk);
            offset += chunk;
        }
    }

    /**
     * Writes the given bytes into the body. An implementation may keep the array instead of
     * copying it: the caller must not change it afterwards.
     *
     * @param data the bytes to write
     * @throws IOException if the server cannot take them
     */
    default void write(final byte[] data) throws IOException {
        write(MemorySegment.ofArray(data));
    }

    /**
     * Writes a part of an array. As for {@link #write(byte[])}, the caller must not change the array
     * afterwards: an implementation may keep it, with no copy.
     *
     * @param data the array
     * @param offset where the bytes to write start
     * @param length how many they are
     * @throws IOException if the body cannot be written
     */
    default void write(final byte[] data, final int offset, final int length) throws IOException {
        write(MemorySegment.ofArray(data).asSlice(offset, length));
    }
}
