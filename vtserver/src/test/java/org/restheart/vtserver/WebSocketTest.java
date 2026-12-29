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

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class WebSocketTest {
    private static final int TEXT = 1, CLOSE = 8, PING = 9, PONG = 10;

    private static final String LIMIT = """
            vtServer:
              web-socket-max-message-size: 1000
            """;

    @Test
    public void aMessageWithinTheLimitIsAccepted_aLargerOneClosesTheConnection(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, LIMIT, exchange -> exchange.acceptWebSocket(connection -> {
             }));var socket = open(server)) {
            final var in = new DataInputStream(socket.getInputStream());

            send(socket, TEXT, new byte[1000]);
            send(socket, PING, "still open".getBytes(StandardCharsets.US_ASCII));
            assertEquals(PONG, in.readUnsignedByte() & 0x0f);
            assertArrayEquals("still open".getBytes(StandardCharsets.US_ASCII), in.readNBytes(in.readUnsignedByte()));

            send(socket, TEXT, new byte[1001]);
            assertEquals(CLOSE, in.readUnsignedByte() & 0x0f);
            assertEquals(2, in.readUnsignedByte());
            assertEquals(WebSocketStream.TOO_BIG, in.readUnsignedShort());
        }
    }

    @Test
    public void withoutTheOptionTheLimitIsOneMebibyte(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", exchange -> exchange.acceptWebSocket(connection -> {
             }));var socket = open(server)) {
            final var in = new DataInputStream(socket.getInputStream());

            send(socket, TEXT, new byte[1024 * 1024]);
            send(socket, PING, new byte[0]);
            assertEquals(PONG, in.readUnsignedByte() & 0x0f);
            assertEquals(0, in.readUnsignedByte());

            send(socket, TEXT, new byte[1024 * 1024 + 1]);
            assertEquals(CLOSE, in.readUnsignedByte() & 0x0f);
            assertEquals(2, in.readUnsignedByte());
            assertEquals(WebSocketStream.TOO_BIG, in.readUnsignedShort());
        }
    }

    /** Opens a connection and completes the handshake. */
    private static Socket open(final TestServer server) throws IOException {
        final var socket = new Socket("127.0.0.1", server.port());
        socket.setSoTimeout(10_000);
        socket.getOutputStream().write(("GET / HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        final var head = new ByteArrayOutputStream();
        for (int end = 0;end != 0x0d0a0d0a;) {
            final int b = socket.getInputStream().read();
            assertTrue(b >= 0, "the server closed during the handshake: " + head);
            head.write(b);
            end = end << 8 | b;
        }
        assertTrue(head.toString(StandardCharsets.US_ASCII).startsWith("HTTP/1.1 101"), head.toString(StandardCharsets.US_ASCII));
        return socket;
    }

    /** Sends a frame as a client does: whole, and masked. */
    private static void send(final Socket socket, final int opcode, final byte[] data) throws IOException {
        final var frame = new ByteArrayOutputStream();
        frame.write(0x80 | opcode);
        if (data.length < 126) {
            frame.write(0x80 | data.length);
        } else if (data.length < 65536) {
            frame.write(0x80 | 126);
            frame.write(data.length >> 8);
            frame.write(data.length);
        } else {
            frame.write(0x80 | 127);
            for (int shift = 56;shift >= 0;shift -= 8) {
                frame.write((int) ((long) data.length >> shift));
            }
        }
        frame.write(new byte[4]); // a mask of zeros leaves the data as it is
        frame.write(data);
        socket.getOutputStream().write(frame.toByteArray());
    }
}
