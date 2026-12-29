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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.BadRequestException;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.ByteArrayResponse;
import org.restheart.exchange.PipelineInfo;
import org.restheart.exchange.Request;

/** The limit and the count of the body of a single request. */
public class MeteredRequestBodyTest {
    private static final byte[] TEN = "0123456789".getBytes();

    private static RequestBody chunked(final HttpExchange exchange) {
        return new MeteredRequestBody(exchange, new RequestBodySource() {
            @Override
            public boolean isPresent() {
                return true;
            }

            @Override
            public long length() {
                return -1;
            }

            @Override
            public InputStream stream() {
                return new ByteArrayInputStream(TEN);
            }

            @Override
            public MemorySegment content() {
                return MemorySegment.ofArray(TEN);
            }
        });
    }

    @Test
    public void aDeclaredLengthOverTheLimitIsRefusedBeforeReading() {
        var exchange = new InMemoryExchange("POST", "/", TEN);
        exchange.requestBody().maxSize(9);

        assertEquals(9, assertThrows(BodyTooLargeException.class, () -> exchange.requestBody().bytes()).maxSize());
        assertThrows(BodyTooLargeException.class, () -> exchange.requestBody().stream());
        assertEquals(0, exchange.requestBody().bytesRead());
    }

    @Test
    public void aBodyOfUnknownLengthIsRefusedWhenItPassesTheLimit() {
        var exchange = new InMemoryExchange("POST", "/", null);
        var body = chunked(exchange);
        body.maxSize(9);

        assertThrows(BodyTooLargeException.class, body::bytes);
    }

    @Test
    public void aBodyAtTheLimitIsReadAndCounted() throws IOException {
        var exchange = new InMemoryExchange("POST", "/", null);
        var body = chunked(exchange);
        body.maxSize(10);
        assertArrayEquals(TEN, body.bytes());
        // the count belongs to the exchange, not to the object
        assertEquals(10, chunked(exchange).bytesRead());

        exchange = new InMemoryExchange("POST", "/", TEN);
        assertArrayEquals(TEN, exchange.requestBody().bytes());
        assertEquals(10, exchange.requestBody().bytesRead());
    }

    @Test
    public void aRequestOverItsLimitIsA413() {
        var exchange = new InMemoryExchange("POST", "/", TEN);
        Request.pipelineInfo(exchange, new PipelineInfo(PipelineInfo.PIPELINE_TYPE.SERVICE, "/", "test"));
        ByteArrayResponse.init(exchange);
        var request = ByteArrayRequest.init(exchange);
        request.maxBodySize(5);

        assertEquals(413, assertThrows(BadRequestException.class, request::content).status());
    }
}
