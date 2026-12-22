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

import org.restheart.exchange.*;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import io.undertow.server.HttpServerExchange;

/**
 * A body read before the pipeline reaches parseContent(RequestBody) with no copy, and the request
 * types read their content from it as they did from the exchange.
 */
class UndertowRequestBodyTest {
    private static HttpServerExchange withBody(byte[] body) {
        var exchange = new HttpServerExchange(null);
        BufferedContent.set(UndertowHttpExchange.of(exchange), body);
        return exchange;
    }

    @Test
    void aBufferedBodyIsNotCopied() throws Exception {
        var body = "{\"a\": \"città\"}".getBytes(StandardCharsets.UTF_8);
        var rb = new UndertowRequestBody(withBody(body));

        assertTrue(rb.isPresent());
        assertEquals(body.length, rb.length());
        assertSame(body, rb.bytes(), "the array read before the pipeline, not a copy");
        assertEquals(body.length, rb.content().byteSize());
        assertEquals("{\"a\": \"città\"}", rb.text());
        assertArrayEquals(body, rb.stream().readAllBytes());
    }

    @Test
    void noBodyIsEmpty() throws Exception {
        var rb = new UndertowRequestBody(new HttpServerExchange(null));

        assertFalse(rb.isPresent());
        assertEquals(0, rb.bytes().length);
        assertEquals("", rb.text());
    }

    @Test
    void theRequestTypesReadTheirContentFromTheBody() throws Exception {
        var json = "{\"a\": 1, \"b\": \"è\"}";
        var bytes = json.getBytes(StandardCharsets.UTF_8);

        assertSame(bytes, ByteArrayRequest.init(UndertowHttpExchange.of(withBody(bytes))).content());
        assertEquals(json, StringRequest.init(UndertowHttpExchange.of(withBody(bytes))).content());
        assertEquals(com.google.gson.JsonParser.parseString(json), JsonRequest.init(UndertowHttpExchange.of(withBody(bytes))).content());
        assertEquals(org.restheart.utils.BsonUtils.parse(json), BsonRequest.init(UndertowHttpExchange.of(withBody(bytes))).content());

        assertNull(StringRequest.init(UndertowHttpExchange.of(new HttpServerExchange(null))).content(), "no body, no content");
        assertEquals(0, ByteArrayRequest.init(UndertowHttpExchange.of(new HttpServerExchange(null))).content().length);
    }
}
