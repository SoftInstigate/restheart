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

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.restheart.http.HttpExchange;
import org.restheart.http.WebSocketConnection;

/** The frames of a WebSocket, RFC 6455, from the point of view of the server. */
final class WebSocketStream extends LongLived implements WebSocketConnection {
    private static final int CONTINUATION = 0, TEXT = 1, BINARY = 2, CLOSE = 8, PING = 9, PONG = 10;
    static final int NORMAL = 1000, PROTOCOL_ERROR = 1002, NOT_UTF8 = 1007, TOO_BIG = 1009;

    /** What the client sends. RESTHeart only pushes data, so what arrives is checked and dropped. */
    interface Receiver {
        void message(boolean text, byte[] message);
    }

    private static final class Refused extends IOException {
        private final int code;

        Refused(final int code, final String why) {
            super(why);
            this.code = code;
        }
    }

    private final InputStream in;
    private final OutputStream out;
    private final int maxMessage;
    /** not private and not final: a test replaces it, to send back what the client sends */
    Receiver receiver;
    private boolean closeSent;

    WebSocketStream(final HttpExchange exchange, final InputStream in, final OutputStream out, final Runnable closer, final int maxMessage, final Receiver receiver) {
        super(exchange, closer);
        this.in = in;
        this.out = out;
        this.maxMessage = maxMessage;
        this.receiver = receiver;
    }

    @Override
    public void send(final String text) {
        final var bytes = text.getBytes(StandardCharsets.UTF_8);
        write(() -> frame(TEXT, bytes));
    }

    void send(final byte[] binary) {
        write(() -> frame(BINARY, binary));
    }

    @Override
    void ping() throws IOException {
        frame(PING, new byte[0]);
    }

    @Override
    public void close() {
        sendClose(NORMAL);
        closed();
    }

    private void sendClose(final int code) {
        write(() -> {
            if (!closeSent) {
                closeSent = true;
                frame(CLOSE, code == 0 ? new byte[0] : new byte[] {(byte) (code >> 8), (byte) code});
            }
        });
    }

    private void frame(final int opcode, final byte[] data) throws IOException {
        final int n = data.length;
        final var frame = ByteBuffer.allocate(n + 10);
        frame.put((byte) (0x80 | opcode));
        if (n < 126) {
            frame.put((byte) n);
        } else if (n < 65536) {
            frame.put((byte) 126).putShort((short) n);
        } else {
            frame.put((byte) 127).putLong(n);
        }
        frame.put(data);
        out.write(frame.array(), 0, frame.position());
        out.flush();
    }

    /** Reads what the client sends until one of the two closes. */
    void receive() {
        try {
            frames();
        } catch (final Refused e) {
            sendClose(e.code);
        } catch (final IOException e) {
            // the client is gone, or this side closed the connection
        } finally {
            closed();
        }
    }

    private void frames() throws IOException {
        byte[] message = null; // the fragments received so far
        boolean text = false;

        while (isOpen()) {
            final int first = in.read();
            if (first < 0) {
                return;
            }
            final int second = need(1)[0];
            final boolean fin = (first & 0x80) != 0;
            final int opcode = first & 0x0f;
            if ((first & 0x70) != 0) {
                throw new Refused(PROTOCOL_ERROR, "reserved bits without an extension");
            }
            if ((second & 0x80) == 0) {
                throw new Refused(PROTOCOL_ERROR, "a frame of the client is not masked");
            }
            long length = second & 0x7f;
            if (opcode >= CLOSE && (!fin || length > 125)) {
                throw new Refused(PROTOCOL_ERROR, "a control frame is fragmented or too long");
            }
            if (length == 126) {
                length = ByteBuffer.wrap(need(2)).getShort() & 0xffff;
            } else if (length == 127) {
                length = ByteBuffer.wrap(need(8)).getLong();
            }
            if (length < 0 || length + (message == null ? 0 : message.length) > maxMessage && opcode < CLOSE) {
                throw new Refused(TOO_BIG, "a message of more than " + maxMessage + " bytes");
            }
            final var mask = need(4);
            final var data = need((int) length);
            for (int i = 0; i < data.length; i++) {
                data[i] ^= mask[i & 3];
            }

            switch (opcode) {
                case TEXT, BINARY, CONTINUATION -> {
                    if ((opcode == CONTINUATION) != (message != null)) {
                        throw new Refused(PROTOCOL_ERROR, "a fragment out of order");
                    }
                    if (message == null) {
                        text = opcode == TEXT;
                        message = data;
                    } else {
                        final int size = message.length;
                        message = Arrays.copyOf(message, size + data.length);
                        System.arraycopy(data, 0, message, size, data.length);
                    }
                    if (fin) {
                        if (text) {
                            checkUtf8(message, 0, message.length);
                        }
                        receiver.message(text, message);
                        message = null;
                    }
                }
                case CLOSE -> {
                    checkClose(data);
                    sendClose(data.length == 0 ? 0 : (data[0] & 0xff) << 8 | data[1] & 0xff);
                    return;
                }
                case PING -> write(() -> frame(PONG, data));
                case PONG -> {
                }
                default -> throw new Refused(PROTOCOL_ERROR, "unknown opcode " + opcode);
            }
        }
    }

    private static void checkClose(final byte[] data) throws Refused {
        if (data.length == 0) {
            return;
        }
        final int code = data.length == 1 ? 0 : (data[0] & 0xff) << 8 | data[1] & 0xff;
        if (code < 1000 || code >= 5000 || code >= 1004 && code <= 1006 || code > 1014 && code < 3000) {
            throw new Refused(PROTOCOL_ERROR, "close code " + code);
        }
        checkUtf8(data, 2, data.length - 2);
    }

    private static void checkUtf8(final byte[] data, final int offset, final int length) throws Refused {
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data, offset, length));
        } catch (final CharacterCodingException e) {
            throw new Refused(NOT_UTF8, "a text that is not UTF-8");
        }
    }

    private byte[] need(final int length) throws IOException {
        final var ret = in.readNBytes(length);
        if (ret.length < length) {
            throw new EOFException();
        }
        return ret;
    }
}
