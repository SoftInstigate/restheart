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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.restheart.configuration.Configuration;
import org.restheart.configuration.ProxiedResource;
import org.restheart.exchange.ByteArrayProxyRequest;
import org.restheart.exchange.ByteArrayProxyResponse;
import org.restheart.exchange.ProxyRequest;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.http.HttpExchange;

import io.undertow.Undertow;
import io.undertow.server.handlers.BlockingHandler;
import io.undertow.util.HttpString;

/** Requests through the proxy to a real backend, that answers with the body it received. */
@Timeout(30)
class UndertowProxyTest {
    // more than the sockets hold, less than the 2 MB a request can be by default
    private static final byte[] LARGE = random(3 * 512 * 1024);

    @FunctionalInterface
    private interface Change {
        void on(HttpExchange exchange) throws Exception;
    }

    private Undertow backend;
    private Undertow front;
    private HttpClient client;

    // what the backend saw of the last request
    private volatile String length;
    private volatile String transferEncoding;

    @BeforeEach
    void start() {
        backend = Undertow.builder().addHttpListener(0, "localhost").setHandler(new BlockingHandler(e -> {
            length = e.getRequestHeaders().getFirst("Content-Length");
            transferEncoding = e.getRequestHeaders().getFirst("Transfer-Encoding");
            e.setStatusCode(201);
            e.getResponseHeaders().put(new HttpString("X-Backend"), e.getRequestPath() + "?" + e.getQueryString());
            var body = e.getInputStream().readAllBytes();
            if (e.getQueryParameters().containsKey("size")) {
                body = new byte[Integer.parseInt(e.getQueryParameters().get("size").getFirst())];
            }
            if (e.getQueryParameters().containsKey("chunked")) {
                e.getOutputStream().write(body);
            } else {
                e.getResponseSender().send(java.nio.ByteBuffer.wrap(body));
            }
        })).build();
        backend.start();
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    }

    @AfterEach
    void stop() {
        client.shutdownNow();
        if (front != null) {
            front.stop();
        }
        backend.stop();
    }

    private static int port(final Undertow server) {
        return ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort();
    }

    private static byte[] random(final int size) {
        final var ret = new byte[size];
        new Random(size).nextBytes(ret);
        return ret;
    }

    /** The defaults: the file they come from is in the core module. */
    private static Configuration configuration() throws Exception {
        final var file = Files.createTempFile("restheart", ".yml");
        try {
            Files.writeString(file, "core:\n  name: test\n");
            return Configuration.Builder.build(file, null, true, true);
        } finally {
            Files.delete(file);
        }
    }

    private static PipelinedHandler handler(final Change change) {
        return new PipelinedHandler() {
            @Override
            public void handleRequest(final HttpExchange exchange) throws Exception {
                change.on(exchange);
                next(exchange);
            }
        };
    }

    /** @param onRequest what an interceptor does with the content of the request, or null to pass it on as it arrives */
    private void proxy(final Change onRequest, final boolean needsContent, final Change onResponse) throws Exception {
        final var resource = new ProxiedResource("test", "/", List.of(), true, 20, 0, 5, -1, 10);
        final var proxy = new UndertowProxy(resource, List.of(new URI("http://localhost:" + port(backend) + "/base")),
                handler(onResponse), needsContent, handler(e -> e.end()), configuration());
        final var entry = new org.restheart.handlers.WorkingThreadsPoolDispatcher();
        final var pipe = onRequest == null
                ? PipelinedHandler.pipe(entry, proxy)
                : PipelinedHandler.pipe(entry, handler(e -> {
                    ProxyRequest.content(e, e.requestBody().content());
                    onRequest.on(e);
                }), proxy);
        front = Undertow.builder().addHttpListener(0, "localhost").setHandler(UndertowHandlers.undertow(pipe)).build();
        front.start();
    }

    private HttpResponse<byte[]> post(final String target, final BodyPublisher body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port(front) + target)).POST(body).build(), BodyHandlers.ofByteArray());
    }

    private static BodyPublisher chunked(final byte[] body) {
        return BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body));
    }

    @Test
    void whatNobodyReadsGoesThroughAsItIs() throws Exception {
        proxy(null, false, e -> {
            assertFalse(ByteArrayProxyResponse.of(e).isContentAvailable());
            e.responseHeaders().set("X-Front", "seen " + e.status());
            ByteArrayProxyResponse.of(e).status(202);
        });

        for (final var target : List.of("/a?q=1", "/a?chunked=1")) {
            final var response = post(target, BodyPublishers.ofByteArray(LARGE));
            assertEquals(202, response.statusCode());
            assertArrayEquals(LARGE, response.body());
            assertEquals("/base" + target, response.headers().firstValue("X-Backend").orElseThrow());
            assertEquals("seen 201", response.headers().firstValue("X-Front").orElseThrow());
        }
    }

    @Test
    void theContentOfTheRequestIsReadAndPassedOn() throws Exception {
        proxy(e -> { }, false, e -> { });

        assertArrayEquals(LARGE, post("/a", BodyPublishers.ofByteArray(LARGE)).body());

        // the length is known once it has been read, and is the only framing the backend gets
        assertArrayEquals(LARGE, post("/a", chunked(LARGE)).body());
        assertEquals("" + LARGE.length, length);
        assertNull(transferEncoding);

        assertEquals(0, post("/a", BodyPublishers.noBody()).body().length);
        assertEquals(201, client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port(front) + "/a")).build(), BodyHandlers.ofByteArray()).statusCode());
    }

    @Test
    void anInterceptorChangesTheContentOfTheRequest() throws Exception {
        for (final var changed : List.of("x".getBytes(), new byte[0], LARGE)) {
            proxy(e -> ByteArrayProxyRequest.of(e).writeContent(changed), false, e -> { });
            assertArrayEquals(changed, post("/a", BodyPublishers.ofString("something else")).body());
            assertEquals("" + changed.length, length);
            assertArrayEquals(changed, post("/a", chunked("something else".getBytes())).body());
            front.stop();
        }
    }

    @Test
    void anInterceptorChangesTheContentOfTheResponse() throws Exception {
        for (final var changed : List.of("x".getBytes(), new byte[0], LARGE)) {
            proxy(null, true, e -> {
                final var response = ByteArrayProxyResponse.of(e);
                assertEquals("something", new String(response.readContent()));
                response.headers().set("X-Front", "seen");
                response.writeContent(changed);
            });
            for (final var target : List.of("/a", "/a?chunked=1")) {
                final var response = post(target, BodyPublishers.ofString("something"));
                assertEquals("seen", response.headers().firstValue("X-Front").orElseThrow());
                assertArrayEquals(changed, response.body());
            }
            front.stop();
        }
    }

    @Test
    void aResponseTooLargeToBeHeldIsAnError() throws Exception {
        proxy(null, true, e -> { });

        final var most = org.restheart.exchange.Exchange.MAX_CONTENT_SIZE;
        assertEquals(most, post("/a?size=" + most, BodyPublishers.noBody()).body().length);
        assertEquals(most, post("/a?chunked=1&size=" + most, BodyPublishers.noBody()).body().length);

        final var response = post("/a?size=" + (most + 1), BodyPublishers.noBody());
        assertEquals(502, response.statusCode());
        assertEquals(0, response.body().length);
        assertThrows(IOException.class, () -> post("/a?chunked=1&size=" + (most + 1), BodyPublishers.noBody()));
    }

    @Test
    void aLargeResponseIsHeldAndSentWhole() throws Exception {
        proxy(null, true, e -> assertTrue(ByteArrayProxyResponse.of(e).isContentAvailable()));

        for (int i = 0; i < 5; i++) {
            final var response = post("/a", BodyPublishers.ofByteArray(LARGE));
            assertArrayEquals(LARGE, response.body());
            assertEquals("" + LARGE.length, response.headers().firstValue("Content-Length").orElseThrow());
        }
    }
}
