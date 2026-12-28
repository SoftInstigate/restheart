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

package org.restheart.utils;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.undertow.connector.PooledByteBuffer;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.restheart.exchange.Exchange;

/** The content of a request or of a response, held in pooled buffers, is copied into a buffer of its own size. */
public class BuffersUtilsTest {
    private static PooledByteBuffer pooled(final byte[] content, final int capacity) {
        final var buffer = ByteBuffer.allocate(capacity);
        buffer.put(content);
        buffer.flip();
        return new PooledByteBuffer() {
            @Override
            public ByteBuffer getBuffer() {
                return buffer;
            }

            @Override
            public void close() {
            }

            @Override
            public boolean isOpen() {
                return true;
            }
        };
    }

    @Test
    public void theBufferIsOfTheSizeOfTheContent_notOfTheLargestContentAllowed() throws IOException {
        final var first = "{\"a\": 1, ".getBytes(StandardCharsets.UTF_8);
        final var second = "\"b\": \"città\"}".getBytes(StandardCharsets.UTF_8);
        final var srcs = new PooledByteBuffer[] {pooled(first, 16384), null, pooled(second, 16384), pooled(new byte[0], 16384)};

        final var buffer = BuffersUtils.toByteBuffer(srcs);
        assertEquals(first.length + second.length, buffer.capacity());
        assertEquals(first.length + second.length, buffer.remaining());

        // the content can be read again: the buffers are left as they were
        assertEquals("{\"a\": 1, \"b\": \"città\"}", BuffersUtils.toString(srcs, StandardCharsets.UTF_8));
        assertArrayEquals("{\"a\": 1, \"b\": \"città\"}".getBytes(StandardCharsets.UTF_8), BuffersUtils.toByteArray(srcs));
    }

    @Test
    public void noBuffers_andNoContent() throws IOException {
        assertNull(BuffersUtils.toByteBuffer(null));
        assertEquals(0, BuffersUtils.toByteArray(new PooledByteBuffer[] {null, null}).length);
        assertEquals(0, BuffersUtils.toByteArray(new PooledByteBuffer[0]).length);
    }

    @Test
    public void aContentLargerThanTheLimitIsRefused() throws IOException {
        final var half = new byte[Exchange.MAX_CONTENT_SIZE / 2];
        // exactly the limit is accepted
        assertEquals(Exchange.MAX_CONTENT_SIZE, BuffersUtils.toByteArray(new PooledByteBuffer[] {pooled(half, half.length), pooled(half, half.length)}).length);
        assertThrows(IOException.class, () -> BuffersUtils.toByteArray(new PooledByteBuffer[] {pooled(half, half.length), pooled(half, half.length), pooled(new byte[1], 1)}));
    }
}
