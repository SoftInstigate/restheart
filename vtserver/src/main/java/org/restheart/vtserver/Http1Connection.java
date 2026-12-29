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
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.restheart.http.SseConnection;
import org.restheart.http.WebSocketConnection;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * An HTTP/1.1 connection. One virtual thread reads a request, runs the pipeline, writes the response and
 * starts again: nothing is handed to another thread.
 *
 * <p>The connection has one buffer for what it reads and one for the head of what it writes, its own as
 * long as it lives. A request larger than the buffer makes it grow; a body goes to its own array.</p>
 */
final class Http1Connection {
    private static final Logger LOGGER = LoggerFactory.getLogger(Http1Connection.class);

    // the layout of the result of rh_h1_head, see rh_http1.c
    private static final int METHOD_AT = 0, URL_AT = 2, VERSION = 4, KEEP_ALIVE = 5, CHUNKED = 6, HEADERS = 7, LENGTH = 8, FIRST_HEADER = 10;
    private static final int TOO_MANY_HEADERS = -1000;
    /**
     * what is left of a body that was not read, or was refused, is read up to here, so that the client gets to read the
     * response; with more than this the connection is closed, or a client could have the server read without end
     */
    private static final int MAX_DISCARDED = 1024 * 1024;

    /** how many requests of a client that does not wait for the responses are served before the other connections */
    private static final int MAX_IN_A_ROW = 32;

    private static final byte[] CONTINUE = "HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LAST_CHUNK = "0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

    private final VtServer server;
    private final Settings settings;
    private final Transport transport;
    private final Deadline deadline;
    // the garbage collector frees it: other threads may be writing an event when the connection ends
    private final Arena arena = Arena.ofAuto();
    private final MemorySegment parser;
    private final MemorySegment spans;
    private final MemorySegment result;
    private final int spansCapacity;
    /** what has been read and not used yet is between position and limit */
    private ByteBuffer in;
    private MemorySegment inMemory;
    private ByteBuffer out;
    /** the head of the response in progress: built here, on the heap, and copied to out in one piece */
    private byte[] head = new byte[512];
    private int headLength;
    /** not a new one at each response */
    private final BiConsumer<String, String> line = this::line;

    Http1Connection(final VtServer server, final Transport transport, final Deadline deadline) throws Throwable {
        this.server = server;
        this.settings = server.settings();
        this.transport = transport;
        this.deadline = deadline;
        this.spansCapacity = FIRST_HEADER + 4 * settings.maxHeaders();
        this.parser = arena.allocate((int) Native.Handles.H1_SIZE.invokeExact(Native.H1_SIZE), 16);
        this.spans = arena.allocate(ValueLayout.JAVA_INT, spansCapacity);
        this.result = arena.allocate(ValueLayout.JAVA_LONG, 2);
        in(arena.allocate(settings.bufferSize(), 8));
        in.limit(0);
        this.out = arena.allocate(settings.bufferSize(), 8).asByteBuffer();
    }

    private void in(final MemorySegment memory) {
        inMemory = memory;
        in = memory.asByteBuffer();
    }

    /** Serves the requests that have arrived. @return true if the connection stays open, waiting for another one */
    boolean serve() throws Throwable {
        for (int served = 0;;served++) {
            if (served == MAX_IN_A_ROW) {
                transport.mayWait(); // the other connections have waited enough
            }
            final var exchange = next();
            if (exchange == null) {
                return false;
            }
            server.handle(exchange);
            if (!exchange.discardBody()) {
                return false;
            }
            if (!in.hasRemaining() && !transport.hasInput()) {
                deadline.in(settings.noRequestTimeout());
                return true;
            }
        }
    }

    /** Reads after the bytes in the buffer. @return false at the end of the connection */
    private boolean fill() throws IOException {
        if (in.position() == in.limit()) {
            in.clear().limit(0);
        }
        if (in.limit() == in.capacity()) {
            throw new IllegalStateException("the buffer is full");
        }
        final int from = in.position();
        final int to = in.limit();
        in.limit(in.capacity()).position(to);
        int n;
        try {
            n = transport.read(in);
        } finally {
            in.limit(in.position()).position(from);
        }
        return n >= 0;
    }

    // while the pipeline runs, a client is late only if something is awaited from it

    private int input(final ByteBuffer dst) throws IOException {
        deadline.in(settings.idleTimeout());
        try {
            return transport.read(dst);
        } finally {
            deadline.none();
        }
    }

    private boolean fillInTime() throws IOException {
        deadline.in(settings.idleTimeout());
        try {
            return fill();
        } finally {
            deadline.none();
        }
    }

    /** The time is that of a client that takes nothing: it starts again each time some bytes go, see {@link Deadline#moved()}. */
    private void output(final ByteBuffer... src) throws IOException {
        deadline.in(settings.idleTimeout());
        try {
            transport.write(src);
        } finally {
            deadline.none();
        }
    }

    /** Moves the bytes not used yet to the start of the buffer, or to the start of a larger one. */
    private void compact(final boolean grow) {
        final int left = in.remaining();
        if (grow) {
            final var larger = arena.allocate(inMemory.byteSize() * 2, 8);
            MemorySegment.copy(inMemory, in.position(), larger, 0, left);
            in(larger);
        } else if (in.position() > 0) {
            MemorySegment.copy(inMemory, in.position(), inMemory, 0, left);
        }
        in.position(0).limit(left);
    }

    /** @return the next request, or null if there is none: the client closed, or its request was refused */
    private Http1Exchange next() throws Throwable {
        Native.Handles.H1_RESET.invokeExact(Native.H1_RESET, parser, spans);
        deadline.in(settings.noRequestTimeout());
        if (!in.hasRemaining() && !fill()) {
            return null;
        }
        compact(false);
        deadline.in(settings.parseTimeout());

        int parsed = 0;
        long end;
        while (true) {
            end = (long) Native.Handles.H1_HEAD.invokeExact(Native.H1_HEAD, parser, inMemory, (long) parsed, (long) in.limit(), spans, spansCapacity);
            if (end != 0) {
                break;
            }
            parsed = in.limit();
            if (parsed >= settings.maxHeaderSize()) {
                refuse(431, "Request Header Fields Too Large");
                return null;
            }
            if (parsed == in.capacity()) {
                compact(true);
            }
            if (!fill()) {
                return null;
            }
        }
        deadline.none();

        if (end < 0) {
            LOGGER.debug("Malformed request from {}: {}", transport.peer(), end);
            refuse(end == TOO_MANY_HEADERS ? 431 : 400, end == TOO_MANY_HEADERS ? "Request Header Fields Too Large" : "Bad Request");
            return null;
        }

        if (end > settings.maxHeaderSize()) {
            refuse(431, "Request Header Fields Too Large");
            return null;
        }

        // the head outlives the buffer, which the body and the next request will use
        final var head = new byte[(int) end];
        MemorySegment.copy(inMemory, ValueLayout.JAVA_BYTE, 0, head, 0, head.length);
        in.position((int) end);
        final var headers = new int[4 * spans.getAtIndex(ValueLayout.JAVA_INT, HEADERS)];
        MemorySegment.copy(spans, ValueLayout.JAVA_INT, 4L * FIRST_HEADER, headers, 0, headers.length);

        final var requestHeaders = new RequestHeaders(head, headers);
        final int version = span(VERSION);
        if (version != 10 && version != 11) {
            refuse(505, "HTTP Version Not Supported");
            return null;
        }
        if (version == 11 && requestHeaders.count("Host") != 1) {
            refuse(400, "Bad Request");
            return null;
        }
        final long length = Integer.toUnsignedLong(span(LENGTH)) | (long) span(LENGTH + 1) << 32;
        if (length < 0 && requestHeaders.contains("Content-Length")) {
            // a length from 2^63 on, that the parser takes: here it is negative, and 2^64-1 is the -1 of no length at all.
            // Read as no body, the bytes of the body would be the next request, one that a proxy in front has never seen
            LOGGER.debug("Content-Length too large from {}", transport.peer());
            refuse(400, "Bad Request");
            return null;
        }
        try {
            return new Http1Exchange(string(head, METHOD_AT, StandardCharsets.ISO_8859_1), string(head, URL_AT, settings.urlCharset()), requestHeaders,
                    version == 11, span(KEEP_ALIVE) != 0, span(CHUNKED) != 0, length);
        } catch (final IllegalArgumentException e) {
            LOGGER.debug("Malformed request from {}", transport.peer(), e);
            refuse(400, "Bad Request");
            return null;
        }
    }

    private int span(final int index) {
        return spans.getAtIndex(ValueLayout.JAVA_INT, index);
    }

    private String string(final byte[] head, final int index, final java.nio.charset.Charset charset) {
        return new String(head, span(index), span(index + 1), charset);
    }

    private void refuse(final int status, final String reason) throws IOException {
        transport.write(ByteBuffer.wrap(("HTTP/1.1 " + status + " " + reason + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII)));
    }

    // the head of a response

    /** The status line of HTTP/1.1 for each status code, as bytes: filled when first used. */
    private static final byte[][] STATUS_LINES = new byte[600][];

    private static byte[] statusLine(final boolean http11, final int status) {
        if (http11 && status >= 0 && status < STATUS_LINES.length) {
            var line = STATUS_LINES[status];
            if (line == null) {
                // two threads may fill the same slot: with the same bytes
                line = statusLineBytes(true, status);
                STATUS_LINES[status] = line;
            }
            return line;
        }
        return statusLineBytes(http11, status);
    }

    private static byte[] statusLineBytes(final boolean http11, final int status) {
        final var reason = HttpStatus.getStatusText(status);
        return ((http11 ? "HTTP/1.1 " : "HTTP/1.0 ") + status + " " + (reason == null ? "" : reason) + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
    }

    private void need(final int length) {
        if (head.length - headLength < length) {
            head = Arrays.copyOf(head, Math.max(head.length * 2, headLength + length));
        }
    }

    private void put(final byte[] bytes) {
        need(bytes.length);
        System.arraycopy(bytes, 0, head, headLength, bytes.length);
        headLength += bytes.length;
    }

    /**
     * Writes the text in ISO-8859-1 with no array allocated for it. A character outside the charset becomes a
     * question mark, as the charset does: its low byte could be a line break.
     *
     * @param value true for the value of a header: a line break in it would start another header, that a client
     *        may have chosen, and becomes a space
     */
    private void put(final String text, final boolean value) {
        final int length = text.length();
        need(length);
        final var to = head;
        int at = headLength;
        for (int i = 0;i < length;i++) {
            final char c = text.charAt(i);
            to[at++] = c > 0xff ? (byte) '?' : value && (c == '\r' || c == '\n') ? (byte) ' ' : (byte) c;
        }
        headLength = at;
    }

    private void line(final String name, final String value) {
        put(name, false);
        need(2);
        head[headLength++] = ':';
        head[headLength++] = ' ';
        put(value, true);
        need(2);
        head[headLength++] = '\r';
        head[headLength++] = '\n';
    }

    /** Copies the head to the buffer that is sent, in one piece, and leaves the buffer ready for the body. */
    private void headToOut() {
        out.clear();
        if (out.capacity() < headLength) {
            out = arena.allocate(2L * (out.capacity() + headLength), 8).asByteBuffer();
        }
        out.put(head, 0, headLength);
    }

    /** One request and its response. */
    final class Http1Exchange extends AbstractExchange {
        private final boolean http11;
        private final boolean chunked;
        private final long length;
        private boolean keepAlive;
        private boolean continueExpected;
        /** the bytes of the body not read yet, if its length is known */
        private long left;
        private boolean bodyEnded;
        /** the bytes of the last chunks decoded and not read yet */
        private int decodedFrom;
        private int decodedTo;

        Http1Exchange(final String method, final String target, final RequestHeaders headers, final boolean http11, final boolean keepAlive, final boolean chunked, final long length) {
            super(Http1Connection.this.settings, method, target, headers);
            this.http11 = http11;
            this.keepAlive = keepAlive;
            this.chunked = chunked;
            this.length = chunked ? -1 : length;
            this.left = Math.max(0, this.length);
            this.bodyEnded = !chunked && left == 0;
            this.continueExpected = http11 && !bodyEnded && "100-continue".equalsIgnoreCase(headers.first("Expect"));
        }

        @Override
        void mayWait() {
            transport.mayWait();
        }

        @Override
        public String protocol() {
            return http11 ? "HTTP/1.1" : "HTTP/1.0";
        }

        @Override
        public boolean isConnectionSecure() {
            return transport.isSecure();
        }

        @Override
        public InetSocketAddress peerAddress() {
            return transport.peer();
        }

        @Override
        public InetSocketAddress localAddress() {
            return transport.local();
        }

        @Override
        public long requestContentLength() {
            return length;
        }

        @Override
        boolean hasBody() {
            return length > 0 || chunked;
        }

        @Override
        void broken() {
            keepAlive = false;
            transport.close();
        }

        // the body of the request

        private void sendContinue() throws IOException {
            if (continueExpected) {
                continueExpected = false;
                if (!isResponseStarted()) {
                    output(ByteBuffer.wrap(CONTINUE));
                }
            }
        }

        @Override
        MemorySegment bufferedBody() throws IOException {
            sendContinue();
            if (chunked || left > in.remaining()) {
                return null;
            }
            // a copy, as for the head: the next request uses the buffer, and who reads the content after the response,
            // as an interceptor that runs then, would read the bytes of that request
            final var ret = new byte[(int) left];
            MemorySegment.copy(inMemory, ValueLayout.JAVA_BYTE, in.position(), ret, 0, ret.length);
            in.position(in.position() + ret.length);
            left = 0;
            bodyEnded = true;
            return MemorySegment.ofArray(ret);
        }

        @Override
        int readBody(final byte[] dst, final int offset, final int length) throws IOException {
            sendContinue();
            if (chunked) {
                return readChunked(dst, offset, length);
            }
            if (left == 0) {
                bodyEnded = true;
                return -1;
            }
            final int wanted = (int) Math.min(length, left);
            int n;
            if (in.hasRemaining()) {
                n = Math.min(wanted, in.remaining());
                in.get(dst, offset, n);
            } else {
                n = input(ByteBuffer.wrap(dst, offset, wanted));
                if (n < 0) {
                    throw truncated();
                }
            }
            left -= n;
            bodyEnded = left == 0;
            return n;
        }

        private int readChunked(final byte[] dst, final int offset, final int length) throws IOException {
            while (decodedFrom == decodedTo) {
                if (bodyEnded) {
                    return -1;
                }
                if (!in.hasRemaining() && !fillInTime()) {
                    throw truncated();
                }
                final int end;
                try {
                    end = (int) Native.Handles.H1_CHUNKS.invokeExact(Native.H1_CHUNKS, parser, inMemory.asSlice(in.position()), (long) in.remaining(), result);
                } catch (final Throwable t) {
                    throw new IllegalStateException(t);
                }
                if (end < 0) {
                    keepAlive = false;
                    throw new IOException("Malformed chunked body");
                }
                decodedFrom = in.position();
                decodedTo = decodedFrom + (int) result.getAtIndex(ValueLayout.JAVA_LONG, 1);
                in.position(decodedFrom + (int) result.getAtIndex(ValueLayout.JAVA_LONG, 0));
                bodyEnded = end == 1;
            }
            final int n = Math.min(length, decodedTo - decodedFrom);
            MemorySegment.copy(inMemory, ValueLayout.JAVA_BYTE, decodedFrom, dst, offset, n);
            decodedFrom += n;
            return n;
        }

        private IOException truncated() {
            keepAlive = false;
            return new EOFException("The client closed the connection in the middle of the body");
        }

        @Override
        public void endWithoutBody() {
            if (!bodyEnded) {
                keepAlive = false;
            }
            end();
        }

        /**
         * After the response: leaves the connection at the start of the next request.
         *
         * @return false if there is not going to be one
         */
        boolean discardBody() throws IOException {
            if (upgrade() != null) {
                return false;
            }
            if (!bodyEnded && !continueExpected) {
                final var rest = new byte[16 * 1024];
                long max = MAX_DISCARDED;
                int n;
                while (max > 0 && (n = readBody(rest, 0, (int) Math.min(rest.length, max))) >= 0) {
                    max -= n;
                }
            }
            return keepAlive && bodyEnded;
        }

        // the response

        private boolean isHead() {
            return "HEAD".equals(method());
        }

        private void head(final boolean closing) {
            headLength = 0;
            put(statusLine(http11, status()));
            responseHeaders().forEach(line);
            if (!responseHeaders().contains("Connection")) {
                if (closing) {
                    line("Connection", "close");
                } else if (!http11) {
                    // HTTP/1.1 keeps the connection open unless told otherwise: only HTTP/1.0 has to be told
                    line("Connection", "keep-alive");
                }
            }
            need(2);
            head[headLength++] = '\r';
            head[headLength++] = '\n';
            headToOut();
        }

        private boolean closes() {
            // the client may not send a body it was not told to: where the next request starts is unknown
            if (continueExpected || "close".equalsIgnoreCase(responseHeaders().first("Connection")) || server.isStopping()) {
                keepAlive = false;
            }
            return !keepAlive;
        }

        @Override
        void respond(final ByteBuffer[] body, final long length) throws IOException {
            head(closes());
            if (isHead() || bodiless() || length == 0) {
                output(out.flip());
            } else if (length <= out.remaining()) {
                for (final var b : body) {
                    out.put(b);
                }
                output(out.flip());
            } else {
                final var all = new ByteBuffer[body.length + 1];
                all[0] = out.flip();
                System.arraycopy(body, 0, all, 1, body.length);
                output(all);
            }
        }

        @Override
        OutputStream respondStreaming() throws IOException {
            final boolean noBody = isHead() || bodiless();
            final var declared = responseHeaders().first("Content-Length");
            final boolean chunks = declared == null && !noBody && http11;
            if (chunks) {
                responseHeaders().set("Transfer-Encoding", "chunked");
            } else if (declared == null && !noBody) {
                keepAlive = false; // HTTP/1.0: the end of the connection is the end of the body
            }
            head(closes());
            return new BodyStream(chunks, noBody);
        }

        /** The body of a response written a piece at a time, buffered after the head. */
        private final class BodyStream extends OutputStream {
            private final boolean chunks;
            private final boolean noBody;
            private boolean headSent;
            private final byte[] pending = new byte[8 * 1024];
            private int size;

            BodyStream(final boolean chunks, final boolean noBody) {
                this.chunks = chunks;
                this.noBody = noBody;
            }

            @Override
            public void write(final int b) throws IOException {
                write(new byte[]{(byte) b}, 0, 1);
            }

            @Override
            public void write(final byte[] bytes, final int offset, final int length) throws IOException {
                if (noBody || length == 0) {
                    return;
                }
                if (length <= pending.length - size) {
                    System.arraycopy(bytes, offset, pending, size, length);
                    size += length;
                    return;
                }
                emit(ByteBuffer.wrap(bytes, offset, length), false);
            }

            private void emit(final ByteBuffer more, final boolean last) throws IOException {
                final int n = size + more.remaining();
                final var parts = new ByteBuffer[]{
                        headSent ? ByteBuffer.allocate(0) : out.flip(),
                        ByteBuffer.wrap(chunks && n > 0 ? (Integer.toHexString(n) + "\r\n").getBytes(StandardCharsets.US_ASCII) : new byte[0]),
                        ByteBuffer.wrap(pending, 0, size),
                        more,
                        ByteBuffer.wrap(!chunks ? new byte[0] : n > 0 ? last ? "\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII) : new byte[]{'\r', '\n'} : last ? LAST_CHUNK : new byte[0])
                };
                headSent = true;
                output(parts);
                size = 0;
            }

            @Override
            public void flush() throws IOException {
                if (size > 0 || !headSent) {
                    emit(ByteBuffer.allocate(0), false);
                }
            }

            @Override
            public void close() throws IOException {
                emit(ByteBuffer.allocate(0), true);
            }
        }

        // what stays open

        @Override
        void openSse(final Consumer<SseConnection> onConnect) throws IOException {
            responseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
            keepAlive = false;
            if (http11) {
                responseHeaders().set("Connection", "keep-alive");
            }
            deadline.none();
            final var stream = new SseStream(this, respondStreaming(), transport::close);
            stream.open();
            try {
                onConnect.accept(stream);
                // the client sends nothing: the read ends when it goes away, or when this side closes
                final var ignored = ByteBuffer.allocate(256);
                while (stream.isOpen() && transport.read(ignored.clear()) >= 0) {
                }
            } catch (final IOException e) {
                LOGGER.trace("A stream of events was closed", e);
            } finally {
                stream.closed();
            }
        }

        @Override
        void openWebSocket(final Consumer<WebSocketConnection> onConnect) throws IOException {
            final var key = requestHeaders().first("Sec-WebSocket-Key");
            if (key == null || !"13".equals(requestHeaders().first("Sec-WebSocket-Version"))) {
                transport.write(ByteBuffer.wrap("HTTP/1.1 426 Upgrade Required\r\nSec-WebSocket-Version: 13\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII)));
                return;
            }
            deadline.none();
            transport.write(ByteBuffer.wrap(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                    + accept(key) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII)));

            server.webSocket(this, new RawInput(), new RawOutput(), transport::close, onConnect);
        }
    }

    private static String accept(final String key) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key.strip() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The bytes of the connection after an upgrade. */
    private final class RawInput extends InputStream {
        @Override
        public int read() throws IOException {
            final var one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(final byte[] dst, final int offset, final int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (!in.hasRemaining() && !fill()) {
                return -1;
            }
            final int n = Math.min(length, in.remaining());
            in.get(dst, offset, n);
            return n;
        }
    }

    private final class RawOutput extends OutputStream {
        @Override
        public void write(final int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(final byte[] bytes, final int offset, final int length) throws IOException {
            transport.write(ByteBuffer.wrap(bytes, offset, length));
        }
    }
}
