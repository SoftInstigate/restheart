/*-
 * ========================LICENSE_START=================================
 * restheart-vtserver
 * %%
 * Copyright (C) 2026 SoftInstigate
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * =========================LICENSE_END==================================
 */
package org.restheart.vtserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the server writes before the body of a response: the status line and the headers. */
public class ResponseHeadTest {
    private static final byte[] REQUEST = "GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

    /** Sends a request and returns the whole response, as ISO-8859-1 text. */
    private static String exchange(final TestServer server) throws IOException {
        try (var socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(REQUEST);
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @Test
    public void theStatusLineAndTheHeadersInTheOrderTheyWereSet(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", exchange -> {
                 exchange.status(201);
                 exchange.responseHeaders().set("X-First", "1").add("Set-Cookie", "a=1").add("Set-Cookie", "b=2").set("X-Last", "caf\u00e9");
                 exchange.send(new ByteBuffer[]{ByteBuffer.wrap("done".getBytes(StandardCharsets.US_ASCII))});
             })) {
            final var response = exchange(server);
            assertTrue(response.startsWith("HTTP/1.1 201 Created\r\n"), response);
            final int first = response.indexOf("X-First: 1\r\n");
            final int a = response.indexOf("Set-Cookie: a=1\r\n");
            final int b = response.indexOf("Set-Cookie: b=2\r\n");
            final int last = response.indexOf("X-Last: caf\u00e9\r\n");
            assertTrue(first > 0 && first < a && a < b && b < last, response);
            assertTrue(response.endsWith("\r\n\r\ndone"), response);
        }
    }

    @Test
    public void aValueCannotStartAnotherHeader(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", exchange -> {
                 // a line break, and two characters whose low bytes are a line break: U+010D and U+010A
                 exchange.responseHeaders().set("X-Value", "a\r\nInjected: 1").set("X-Wide", "b\u010d\u010aInjected: 2");
                 exchange.send(new ByteBuffer[]{ByteBuffer.wrap("done".getBytes(StandardCharsets.US_ASCII))});
             })) {
            final var response = exchange(server);
            assertTrue(response.contains("X-Value: a  Injected: 1\r\n"), response);
            assertTrue(response.contains("X-Wide: b??Injected: 2\r\n"), response);
            assertFalse(response.contains("\nInjected"), response);
        }
    }

    @Test
    public void aHeadLargerThanTheBufferItIsBuiltIn(@TempDir final Path dir) throws Exception {
        final var value = "v".repeat(300);
        try (var server = new TestServer(dir, "", exchange -> {
                 for (int i = 0;i < 40;i++) {
                     exchange.responseHeaders().set("X-Header-" + i, value + i);
                 }
                 exchange.send(new ByteBuffer[]{ByteBuffer.wrap("done".getBytes(StandardCharsets.US_ASCII))});
             })) {
            // twice on the same server: the second head is built in the buffer the first one enlarged
            for (int k = 0;k < 2;k++) {
                final var response = exchange(server);
                for (int i = 0;i < 40;i++) {
                    assertTrue(response.contains("X-Header-" + i + ": " + value + i + "\r\n"), "header " + i);
                }
                assertEquals("done", response.substring(response.indexOf("\r\n\r\n") + 4));
            }
        }
    }

    /** Sends a request and returns the head of the response. */
    private static String head(final TestServer server, final String request) throws IOException {
        try (var socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            final var in = socket.getInputStream();
            final var head = new StringBuilder();
            while (head.indexOf("\r\n\r\n") < 0) {
                final int b = in.read();
                if (b < 0) {
                    break;
                }
                head.append((char) b);
            }
            return head.toString();
        }
    }

    @Test
    public void theConnectionHeaderIsSentOnlyWhenItSaysSomething(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", exchange -> exchange.send(new ByteBuffer[]{ByteBuffer.wrap("done".getBytes(StandardCharsets.US_ASCII))}))) {
            // HTTP/1.1 keeps the connection open by default: nothing to say
            final var kept = head(server, "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n");
            assertTrue(kept.startsWith("HTTP/1.1 200"), kept);
            assertFalse(kept.toLowerCase().contains("connection:"), kept);

            assertTrue(head(server, "GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n").contains("Connection: close\r\n"));

            // HTTP/1.0 closes by default: a client that asked to keep the connection is told that it is kept
            assertTrue(head(server, "GET / HTTP/1.0\r\nConnection: keep-alive\r\n\r\n").contains("Connection: keep-alive\r\n"));
        }
    }
}
