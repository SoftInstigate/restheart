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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What can go wrong when a connection passes from the selector to a thread and back. */
public class ConnectionsTest {
    @TempDir
    Path dir;

    private static byte[] ascii(final String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static Socket connect(final TestServer server) throws IOException {
        final var ret = new Socket("127.0.0.1", server.port());
        ret.setTcpNoDelay(true);
        ret.setSoTimeout(10_000);
        return ret;
    }

    /** Reads one response with a Content-Length. @return its body */
    private static byte[] response(final DataInputStream in) throws IOException {
        final var head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
            head.append((char) in.readUnsignedByte());
        }
        assertTrue(head.toString().startsWith("HTTP/1.1 200"), head.toString());
        final var length = head.toString().toLowerCase().split("content-length: ")[1].split("\r\n")[0];
        return in.readNBytes(Integer.parseInt(length));
    }

    private static final TestServer.Handler ECHO = exchange -> exchange.send(new ByteBuffer[] {ByteBuffer.wrap(exchange.requestBody().bytes())});

    @Test
    public void aRequestThatArrivesInPieces() throws Exception {
        try (var server = new TestServer(dir, "", ECHO); var socket = connect(server)) {
            final var in = new DataInputStream(socket.getInputStream());
            for (int request = 0; request < 3; request++) {
                for (final byte b : ascii("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 5\r\n\r\nhello")) {
                    socket.getOutputStream().write(b);
                    Thread.sleep(1);
                }
                assertEquals("hello", new String(response(in), StandardCharsets.US_ASCII));
            }
        }
    }

    @Test
    public void requestsSentWithoutWaitingForTheResponses() throws Exception {
        try (var server = new TestServer(dir, "", ECHO); var socket = connect(server)) {
            final var all = new StringBuilder();
            for (int i = 100; i < 400; i++) {
                all.append("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 3\r\n\r\n").append(i);
            }
            socket.getOutputStream().write(ascii(all.toString()));
            final var in = new DataInputStream(socket.getInputStream());
            for (int i = 100; i < 400; i++) {
                assertEquals(String.valueOf(i), new String(response(in), StandardCharsets.US_ASCII));
            }
        }
    }

    @Test
    public void aClientSlowToReceive() throws Exception {
        final var large = new byte[20 * 1024 * 1024];
        new Random(1).nextBytes(large);
        try (var server = new TestServer(dir, "", exchange -> exchange.send(new ByteBuffer[] {ByteBuffer.wrap(large)})); var socket = connect(server)) {
            for (int request = 0; request < 2; request++) {
                socket.getOutputStream().write(ascii("GET / HTTP/1.1\r\nHost: a\r\n\r\n"));
                Thread.sleep(300); // the server has filled the buffers, and waits
                assertArrayEquals(large, response(new DataInputStream(socket.getInputStream())));
            }
        }
    }

    @Test
    public void aClientThatLeavesInTheMiddleOfABody() throws Exception {
        final var failed = new CountDownLatch(1);
        try (var server = new TestServer(dir, "", exchange -> {
            try {
                exchange.requestBody().bytes();
            } catch (final IOException e) {
                failed.countDown();
                throw e;
            }
        })) {
            try (var socket = connect(server)) {
                socket.getOutputStream().write(ascii("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 100\r\n\r\nhello"));
                Thread.sleep(100);
            }
            assertTrue(failed.await(5, TimeUnit.SECONDS), "the thread of the request still waits");
        }
    }

    @Test
    public void anIdleConnectionIsClosedInTime() throws Exception {
        final var options = """
                http-options:
                  no-request-timeout: 500
                """;
        try (var server = new TestServer(dir, options, ECHO); var silent = connect(server); var served = connect(server)) {
            served.getOutputStream().write(ascii("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 2\r\n\r\nok"));
            assertEquals("ok", new String(response(new DataInputStream(served.getInputStream())), StandardCharsets.US_ASCII));
            assertEquals(-1, served.getInputStream().read(), "after a request");
            assertEquals(-1, silent.getInputStream().read(), "before any request");
        }
    }
}
