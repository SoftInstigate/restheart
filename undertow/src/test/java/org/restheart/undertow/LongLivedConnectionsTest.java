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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.SseConnection;
import org.restheart.http.WebSocketConnection;

import io.undertow.Undertow;

/** The connections that stay open, SSE and WebSocket, seen by the clients of the JDK. */
@Timeout(20)
class LongLivedConnectionsTest {
    private final CompletableFuture<SseConnection> sse = new CompletableFuture<>();
    private final CompletableFuture<WebSocketConnection> webSocket = new CompletableFuture<>();
    private Undertow server;
    private String authority;
    private HttpClient client;

    @BeforeEach
    void start() {
        server = Undertow.builder().addHttpListener(0, "localhost").setHandler(e -> {
            var exchange = UndertowHttpExchange.of(e);
            exchange.attachments().put("user", "bob");
            if (exchange.path().equals("/sse")) {
                exchange.acceptSse(sse::complete);
            } else {
                exchange.acceptWebSocket(webSocket::complete);
            }
        }).build();
        server.start();
        authority = "localhost:" + ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort();
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void stop() {
        client.shutdownNow();
        server.stop();
    }

    @Test
    void eventsArriveInOrderAndTheStreamEndsAfterTheLast() throws Exception {
        var response = client.send(HttpRequest.newBuilder(URI.create("http://" + authority + "/sse?a=1")).build(), BodyHandlers.ofLines());
        var connection = sse.get();
        var closed = new CountDownLatch(1);
        connection.onClose(closed::countDown);

        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("text/event-stream"));
        assertEquals("1", connection.exchange().queryParameters().get("a").getFirst());
        assertEquals("bob", connection.exchange().attachments().get("user"));
        assertTrue(connection.isOpen());

        connection.send("plain");
        connection.send("two\nlines", "tick", "7");
        connection.shutdown();

        var lines = response.body().filter(line -> !line.isEmpty()).map(String::strip).toList();
        assertEquals(1, lines.stream().filter("data:plain"::equals).count(), lines.toString());
        assertTrue(lines.containsAll(List.of("id:7", "event:tick", "data:two", "data:lines")), lines.toString());
        assertTrue(lines.indexOf("data:plain") < lines.indexOf("data:two"));
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        assertFalse(connection.isOpen());
    }

    @Test
    void anActionAddedAfterTheCloseRunsAtOnce() throws Exception {
        client.sendAsync(HttpRequest.newBuilder(URI.create("http://" + authority + "/sse")).build(), BodyHandlers.ofLines());
        var connection = sse.get();
        connection.close();

        var ran = new CountDownLatch(1);
        connection.onClose(ran::countDown);
        assertTrue(ran.await(5, TimeUnit.SECONDS));
    }

    @Test
    void anIdleStreamIsKeptAlive() throws Exception {
        var response = client.send(HttpRequest.newBuilder(URI.create("http://" + authority + "/sse")).build(), BodyHandlers.ofLines());
        sse.get().keepAlive(Duration.ofMillis(100));

        assertTrue(response.body().filter(line -> line.startsWith(":")).findFirst().isPresent());
        sse.get().close();
    }

    @Test
    void messagesPingsAndClose() throws Exception {
        var received = new LinkedBlockingQueue<String>();
        client.newWebSocketBuilder().buildAsync(URI.create("ws://" + authority + "/ws?a=1"), listener(received)).get();
        var connection = webSocket.get();
        var closed = new CountDownLatch(1);
        connection.onClose(closed::countDown);

        assertEquals("1", connection.exchange().queryParameters().get("a").getFirst());
        assertEquals("bob", connection.exchange().attachments().get("user"));

        connection.send("è un messaggio");
        assertEquals("text è un messaggio", received.poll(5, TimeUnit.SECONDS));
        connection.keepAlive(Duration.ofMillis(100));
        assertEquals("ping", received.poll(5, TimeUnit.SECONDS));

        connection.close();
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        assertFalse(connection.isOpen());
    }

    @Test
    void theServerNoticesTheCloseOfTheClient() throws Exception {
        var socket = client.newWebSocketBuilder().buildAsync(URI.create("ws://" + authority + "/ws"), listener(new LinkedBlockingQueue<>())).get();
        var closed = new CountDownLatch(1);
        webSocket.get().onClose(closed::countDown);

        socket.sendText("ignored", true).get();
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get();
        assertTrue(closed.await(5, TimeUnit.SECONDS));
    }

    private static WebSocket.Listener listener(final LinkedBlockingQueue<String> received) {
        return new WebSocket.Listener() {
            @Override
            public CompletionStage<?> onText(final WebSocket socket, final CharSequence text, final boolean last) {
                received.add("text " + text);
                socket.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onPing(final WebSocket socket, final ByteBuffer message) {
                received.add("ping");
                socket.request(1);
                return null;
            }
        };
    }
}
