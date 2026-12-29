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

import java.io.DataInputStream;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Requests, clients and settings that must not get from the server more than the others: a length that does not
 * fit in a number, a body nobody wants, a client slow to take a response, limits set to none.
 */
public class HostileClientsTest {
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

    /** @return the head of the next response, with the empty line that ends it */
    private static String head(final DataInputStream in) throws IOException {
        final var head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
            head.append((char) in.readUnsignedByte());
        }
        return head.toString();
    }

    private static int contentLength(final String head) {
        return Integer.parseInt(head.toLowerCase().split("content-length: ")[1].split("\r\n")[0]);
    }

    /** @return true if the server closes the connection, false if it is still open after two seconds */
    private static boolean closedByTheServer(final Socket socket) throws IOException {
        socket.setSoTimeout(2_000);
        try {
            final var in = socket.getInputStream();
            while (in.read() >= 0) {
                // what was sent before the close
            }
            return true;
        } catch (final java.net.SocketTimeoutException stillOpen) {
            return false;
        } catch (final IOException reset) {
            return true;
        }
    }

    /**
     * A length from 2^63 on becomes negative in a long, and 2^64-1 becomes the -1 of a request with no length. Taken
     * as a request with no body, its body would be served as a second request, that a proxy in front never saw.
     */
    @Test
    public void aContentLengthThatDoesNotFitIsRefused_andItsBodyIsNotServedAsARequest() throws Exception {
        final var served = new AtomicInteger();
        try (var server = new TestServer(dir, "", exchange -> {
            served.incrementAndGet();
            exchange.end();
        })) {
            for (final var length : new String[]{"18446744073709551615", "9223372036854775808", "18446744073709551614"}) {
                try (var client = connect(server)) {
                    client.getOutputStream().write(ascii("POST /public HTTP/1.1\r\nHost: a\r\nContent-Length: " + length + "\r\n\r\n"
                            + "GET /admin HTTP/1.1\r\nHost: a\r\n\r\n"));
                    final var head = head(new DataInputStream(client.getInputStream()));
                    assertTrue(head.startsWith("HTTP/1.1 400"), length + ": " + head);
                    assertTrue(closedByTheServer(client), length);
                }
            }
            assertEquals(0, served.get(), "neither the request nor what follows it reaches a handler");

            // the largest length that fits is a length like the others
            try (var client = connect(server)) {
                client.getOutputStream().write(ascii("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 9223372036854775807\r\n\r\n"));
                assertTrue(head(new DataInputStream(client.getInputStream())).startsWith("HTTP/1.1 200"));
            }
            assertEquals(1, served.get());
        }
    }

    @Test
    public void aResponseStreamClosedWithNothingWrittenIsAnEmptyResponse() throws Exception {
        try (var server = new TestServer(dir, "", exchange -> {
            try (var out = exchange.responseStream()) {
                // a file with no bytes, a backend that answers with an empty body
            }
        });var client = connect(server)) {
            final var in = new DataInputStream(client.getInputStream());
            for (int i = 0;i < 2;i++) {
                client.getOutputStream().write(ascii("GET / HTTP/1.1\r\nHost: a\r\n\r\n"));
                final var head = head(in);
                assertTrue(head.startsWith("HTTP/1.1 200"), head);
                assertEquals(0, contentLength(head));
            }
        }
    }

    @Test
    public void aHandlerThatFailsAfterSettingTheLengthOfItsBody_answers500WithNoBody() throws Exception {
        try (var server = new TestServer(dir, "", exchange -> {
            if ("HEAD".equals(exchange.method())) {
                exchange.responseHeaders().set("Content-Length", 4096);
                exchange.end();
                return;
            }
            exchange.responseHeaders().set("Content-Length", 4096);
            exchange.responseHeaders().set("Content-Encoding", "gzip");
            throw new IOException("the file cannot be opened");
        });var client = connect(server)) {
            final var in = new DataInputStream(client.getInputStream());
            client.getOutputStream().write(ascii("GET /file HTTP/1.1\r\nHost: a\r\n\r\n"));
            var head = head(in);
            assertTrue(head.startsWith("HTTP/1.1 500"), head);
            assertEquals(0, contentLength(head));
            assertFalse(head.toLowerCase().contains("content-encoding"), head);

            // the connection is at the start of the next response: the length of a HEAD is that of the body not sent
            client.getOutputStream().write(ascii("HEAD /file HTTP/1.1\r\nHost: a\r\n\r\n"));
            head = head(in);
            assertTrue(head.startsWith("HTTP/1.1 200"), head);
            assertEquals(4096, contentLength(head));
        }
    }

    @Test
    public void aBodyThatNobodyReadsIsDiscardedUpToALimit_thenTheConnectionIsClosed() throws Exception {
        try (var server = new TestServer(dir, "", exchange -> {
            exchange.status(413);
            exchange.end();
        })) {
            // a small body is discarded, and the connection serves the next request
            try (var client = connect(server)) {
                final var in = new DataInputStream(client.getInputStream());
                for (int i = 0;i < 2;i++) {
                    client.getOutputStream().write(ascii("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 5\r\n\r\nhello"));
                    assertTrue(head(in).startsWith("HTTP/1.1 413"));
                }
            }
            // a body with no end in sight is not read to its end
            try (var client = connect(server)) {
                final var out = client.getOutputStream();
                out.write(ascii("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 50000000000\r\n\r\n"));
                assertTrue(head(new DataInputStream(client.getInputStream())).startsWith("HTTP/1.1 413"));
                final var piece = new byte[64 * 1024];
                try {
                    for (int sent = 0;sent < 3 * 1024 * 1024;sent += piece.length) {
                        out.write(piece);
                    }
                } catch (final IOException closed) {
                    // the server closed while the body was still going
                }
                assertTrue(closedByTheServer(client), "after one megabyte the server stops reading and closes");
            }
        }
    }

    /** The settings say that -1 is no limit: it must not be a limit of less than nothing. */
    @Test
    public void limitsSetToNoneAreNoLimits() throws Exception {
        final var options = """
                http-options:
                  max-headers: -1
                  max-header-size: -1
                  max-parameters: -1
                  max-cookies: -1
                """;
        try (var server = new TestServer(dir, options, exchange -> {
            final var answer = exchange.queryParameters().get("b").getFirst() + exchange.requestCookie("c") + exchange.requestHeaders().first("X-30");
            exchange.send(new ByteBuffer[]{ByteBuffer.wrap(ascii(answer))});
        });var client = connect(server)) {
            final var request = new StringBuilder("GET /?a=1&b=2 HTTP/1.1\r\nHost: a\r\nCookie: c=3\r\n");
            for (int i = 0;i < 40;i++) {
                request.append("X-").append(i).append(": ").append(i).append("\r\n");
            }
            client.getOutputStream().write(ascii(request.append("\r\n").toString()));
            final var in = new DataInputStream(client.getInputStream());
            final var head = head(in);
            assertTrue(head.startsWith("HTTP/1.1 200"), head);
            assertEquals("2330", new String(in.readNBytes(contentLength(head)), StandardCharsets.US_ASCII));
        }
    }

    @Test
    public void withNoLimitOnTheHeaders_aRequestStillCannotHaveMoreThanAThousand() throws Exception {
        try (var server = new TestServer(dir, "http-options:\n  max-headers: -1\n", exchange -> exchange.end());var client = connect(server)) {
            final var request = new StringBuilder("GET / HTTP/1.1\r\nHost: a\r\n");
            for (int i = 0;i < Settings.MAX_HEADERS_WITH_NO_LIMIT;i++) {
                request.append("X-").append(i).append(": ").append(i).append("\r\n");
            }
            client.getOutputStream().write(ascii(request.append("\r\n").toString()));
            assertTrue(head(new DataInputStream(client.getInputStream())).startsWith("HTTP/1.1 431"));
        }
    }

    /** Who reads the content of a request after the response, as an interceptor that runs then, reads that request. */
    @Test
    public void theContentOfARequestIsNotOverwrittenByTheNextOne() throws Exception {
        final var first = new AtomicReference<MemorySegment>();
        try (var server = new TestServer(dir, "", exchange -> {
            final var content = exchange.requestBody().content();
            if (first.compareAndSet(null, content)) {
                exchange.end();
            } else {
                exchange.send(new ByteBuffer[]{ByteBuffer.wrap(first.get().toArray(ValueLayout.JAVA_BYTE))});
            }
        });var client = connect(server)) {
            final var in = new DataInputStream(client.getInputStream());
            client.getOutputStream().write(ascii("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 16\r\n\r\nthe first body.."));
            assertTrue(head(in).startsWith("HTTP/1.1 200"));
            client.getOutputStream().write(ascii("POST / HTTP/1.1\r\nHost: a\r\nContent-Length: 200\r\n\r\n" + "x".repeat(200)));
            final var head = head(in);
            assertEquals("the first body..", new String(in.readNBytes(contentLength(head)), StandardCharsets.US_ASCII));
        }
    }

    /** The idle timeout is the time of a client that takes nothing, not the time a large response may take. */
    @Test
    public void aLargeResponseToASlowClientThatKeepsReadingIsNotCutByTheIdleTimeout() throws Exception {
        final var body = new byte[48 * 1024 * 1024];
        final var options = """
                http-options:
                  idle-timeout: 500
                """;
        try (var server = new TestServer(dir, options, exchange -> exchange.send(new ByteBuffer[]{ByteBuffer.wrap(body)}));var client = new Socket()) {
            client.setReceiveBufferSize(64 * 1024);
            client.setSoTimeout(10_000);
            client.connect(new InetSocketAddress("127.0.0.1", server.port()));
            client.getOutputStream().write(ascii("GET / HTTP/1.1\r\nHost: a\r\n\r\n"));
            final var in = new DataInputStream(client.getInputStream());
            final var head = head(in);
            assertEquals(body.length, contentLength(head));
            // four times the timeout, a megabyte at a time: the bytes never stop for as long as the timeout
            long received = 0;
            final var piece = new byte[1024 * 1024];
            for (int i = 0;i < 20;i++) {
                in.readFully(piece);
                received += piece.length;
                Thread.sleep(100);
            }
            int n;
            while (received < body.length && (n = in.read(piece)) >= 0) {
                received += n;
            }
            assertEquals(body.length, received, "the whole body");
        }
    }

    @Test
    public void aClientThatTakesNothingOfAResponseIsStillClosedInTime() throws Exception {
        final var body = new byte[48 * 1024 * 1024];
        final var options = """
                http-options:
                  idle-timeout: 500
                """;
        try (var server = new TestServer(dir, options, exchange -> exchange.send(new ByteBuffer[]{ByteBuffer.wrap(body)}));var client = new Socket()) {
            client.setReceiveBufferSize(64 * 1024);
            client.connect(new InetSocketAddress("127.0.0.1", server.port()));
            client.getOutputStream().write(ascii("GET / HTTP/1.1\r\nHost: a\r\n\r\n"));
            Thread.sleep(1_500);
            long received = 0;
            final var piece = new byte[1024 * 1024];
            client.setSoTimeout(5_000);
            try {
                for (int n;(n = client.getInputStream().read(piece)) >= 0;) {
                    received += n;
                }
            } catch (final IOException reset) {
                // closed with bytes not taken
            }
            assertTrue(received < body.length, "the server did not wait for it: " + received);
        }
    }

    @Test
    public void theTextOfAnEventCannotStartAnotherFieldOrAnotherEvent() {
        assertEquals("id:1\nevent:update\ndata:hello\n\n", SseStream.text("hello", "update", "1"));
        assertEquals("data:one\ndata:two\n\n", SseStream.text("one\ntwo", null, null));
        // the three ends of a line that a client of events knows
        assertEquals("data:one\ndata:two\ndata:three\ndata:four\n\n", SseStream.text("one\rtwo\r\nthree\nfour", null, null));
        assertEquals("data:x\ndata:\ndata:event:admin\ndata:data:forged\n\n", SseStream.text("x\r\revent:admin\rdata:forged", null, null));
        assertEquals("id:1 data:forged\nevent:a  event:b\ndata:x\n\n", SseStream.text("x", "a\r\nevent:b", "1\ndata:forged"));
    }
}
