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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

public class BufferedResponseBodyTest {
    private static byte[] ascii(final String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    public void theFirstArrayIsSentAsItIs_withNoCopy() throws Exception {
        final var body = new BufferedResponseBody();
        final var content = ascii("{\"msg\": \"a small response\"}");
        body.write(content);

        final var buffers = body.buffers();
        assertEquals(1, buffers.length);
        assertSame(content, buffers[0].array());
        assertEquals(content.length, buffers[0].remaining());
        assertEquals(content.length, body.size());
        assertEquals("{\"msg\": \"a small response\"}", body.toUtf8String());
    }

    @Test
    public void smallArraysAfterTheFirstAreCopiedInOneChunk() throws Exception {
        final var body = new BufferedResponseBody();
        body.write(ascii("["));
        for (int i = 0; i < 10; i++) {
            body.write(ascii("{\"n\": " + i + "},"));
        }
        body.write(ascii("{}]"));

        assertEquals(2, body.buffers().length, "the first array, then one chunk with the others");
        assertEquals("[{\"n\": 0},{\"n\": 1},{\"n\": 2},{\"n\": 3},{\"n\": 4},{\"n\": 5},{\"n\": 6},{\"n\": 7},{\"n\": 8},{\"n\": 9},{}]", body.toUtf8String());
    }

    @Test
    public void aLargeArrayIsAChunkOfItsOwn_inItsPlace() throws Exception {
        final var body = new BufferedResponseBody();
        final var large = new byte[4096];
        java.util.Arrays.fill(large, (byte) 'x');
        body.write(ascii("start,"));
        body.write(ascii("more,"));
        body.write(large);
        body.write(ascii(",end"));

        final var buffers = body.buffers();
        assertEquals(4, buffers.length);
        assertSame(large, buffers[2].array());
        assertEquals("start,more," + "x".repeat(4096) + ",end", body.toUtf8String());
        assertEquals(6 + 5 + 4096 + 4, body.size());
    }

    @Test
    public void anEmptyArrayWritesNothing() throws Exception {
        final var body = new BufferedResponseBody();
        body.write(new byte[0]);
        assertEquals(0, body.size());
        assertEquals(0, body.buffers().length);

        body.write(ascii("after"));
        assertEquals("after", body.toUtf8String());
    }
}
