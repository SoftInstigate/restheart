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

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.http.BodyTooLargeException;

import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.BlockingHandler;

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
        var rb = UndertowHttpExchange.of(withBody(body)).requestBody();

        assertTrue(rb.isPresent());
        assertEquals(body.length, rb.length());
        assertSame(body, rb.bytes(), "the array read before the pipeline, not a copy");
        assertEquals(body.length, rb.content().byteSize());
        assertEquals("{\"a\": \"città\"}", rb.text());
        assertArrayEquals(body, rb.stream().readAllBytes());
    }

    @Test
    void noBodyIsEmpty() throws Exception {
        var rb = UndertowHttpExchange.of(new HttpServerExchange(null)).requestBody();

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

    /**
     * The limit of a single request, on a real connection. A chunked body, whose length is not known
     * in advance, gets an answer too: the limit of the server closes the connection instead.
     */
    @Test
    void theLimitOfARequestIsAnsweredOnTheWire() throws Exception {
        var server = Undertow.builder().addHttpListener(0, "localhost").setHandler(new BlockingHandler(ex -> {
            var body = UndertowHttpExchange.of(ex).requestBody();
            body.maxSize(100_000);
            try {
                ex.getResponseSender().send(body.bytes().length + " " + body.bytesRead());
            } catch (BodyTooLargeException e) {
                ex.setStatusCode(413);
                ex.getResponseSender().send(e.getMessage());
            }
        })).build();
        server.start();

        try (var client = HttpClient.newHttpClient()) {
            var uri = URI.create("http://localhost:" + ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort());

            for (var chunked : new boolean[]{false, true}) {
                for (var size : new int[]{100_000, 100_001, 300_000}) {
                    var bytes = BodyPublishers.ofByteArray(new byte[size]);
                    var request = HttpRequest.newBuilder(uri).POST(chunked ? BodyPublishers.fromPublisher(bytes) : bytes).build();
                    var response = client.send(request, BodyHandlers.ofString());

                    assertEquals(size > 100_000 ? 413 : 200, response.statusCode(), "chunked " + chunked + ", " + size + " bytes");
                    if (size <= 100_000) {
                        assertEquals(size + " " + size, response.body());
                    }
                }
            }
        } finally {
            server.stop();
        }
    }

    /** A limit of the server smaller than what is read before the service: still a 413, not the 400 of a broken body. */
    @Test
    void aSmallLimitOfTheServerIsA413() throws Exception {
        for (var blocking : new boolean[]{true, false}) {
            var buffer = blocking ? RequestContentBuffer.forBlockingService(65536) : RequestContentBuffer.forNonBlockingService(65536);
            var pipe = PipelinedHandler.pipe(buffer, new PipelinedHandler() {
                @Override
                public void handleRequest(org.restheart.http.HttpExchange exchange) throws Exception {
                    try {
                        exchange.requestBody().bytes();
                        exchange.status(200);
                    } catch (BodyTooLargeException e) {
                        exchange.status(413);
                    }
                    exchange.end();
                }
            });
            var server = Undertow.builder().addHttpListener(0, "localhost").setServerOption(UndertowOptions.MAX_ENTITY_SIZE, 1000L)
                    .setHandler(UndertowHandlers.undertow(pipe)).build();
            server.start();

            try (var client = HttpClient.newHttpClient()) {
                var uri = URI.create("http://localhost:" + ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort());
                for (var size : new int[]{1000, 1001, 5000}) {
                    var request = HttpRequest.newBuilder(uri).POST(BodyPublishers.ofByteArray(new byte[size])).build();
                    assertEquals(size > 1000 ? 413 : 200, client.send(request, BodyHandlers.discarding()).statusCode(), "blocking " + blocking + ", " + size + " bytes");
                }
            } finally {
                server.stop();
            }
        }
    }

    /**
     * A handler that did not say it waits, on a thread that may: the body is the whole body. The receiver of Undertow
     * that does not wait returns before the bytes have arrived, and the body looked empty.
     */
    @Test
    void theWholeBodyIsReadAlsoWhenTheHandlerDidNotSayItWaits() throws Exception {
        var server = Undertow.builder().addHttpListener(0, "localhost").setHandler(new io.undertow.server.HttpHandler() {
            @Override
            public void handleRequest(final io.undertow.server.HttpServerExchange ex) throws Exception {
                if (ex.isInIoThread()) {
                    ex.dispatch(this); // to a thread that may wait, without saying that it will
                    return;
                }
                ex.getResponseSender().send(Integer.toString(UndertowHttpExchange.of(ex).requestBody().bytes().length));
            }
        }).build();
        server.start();

        try (var client = HttpClient.newHttpClient()) {
            var uri = URI.create("http://localhost:" + ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort());
            for (var size : new int[]{10, 1_500_000}) {
                var response = client.send(HttpRequest.newBuilder(uri).POST(BodyPublishers.ofByteArray(new byte[size])).build(), BodyHandlers.ofString());
                assertEquals(200, response.statusCode());
                assertEquals(Integer.toString(size), response.body());
            }
        } finally {
            server.stop();
        }
    }
}
