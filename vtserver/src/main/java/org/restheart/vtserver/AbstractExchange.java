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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.restheart.exchange.BufferedContent;
import org.restheart.http.BodyTooLargeException;
import org.restheart.http.Headers;
import org.restheart.http.ExchangeState;
import org.restheart.http.HttpExchange;
import org.restheart.http.MeteredRequestBody;
import org.restheart.http.RequestBody;
import org.restheart.http.RequestBodySource;
import org.restheart.http.SimpleHeaders;
import org.restheart.http.SseConnection;
import org.restheart.http.WebSocketConnection;
import org.restheart.utils.LambdaUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What an exchange does whatever carries it: HTTP/1.1, HTTP/2 or the memory. The thread that runs the
 * pipeline is the virtual thread of the request: it may block.
 */
abstract class AbstractExchange implements HttpExchange {
    private static final Logger LOGGER = LoggerFactory.getLogger(AbstractExchange.class);
    private static final java.util.concurrent.atomic.AtomicLong IDS = new java.util.concurrent.atomic.AtomicLong();
    private static final int CHUNK = 16 * 1024;
    /** no more than this is allocated for a body on the word of its Content-Length */
    private static final int TRUSTED_LENGTH = 1024 * 1024;

    protected final Settings settings;
    private final String method;
    private final String target;
    private final String path;
    private final Headers requestHeaders;
    private final Headers responseHeaders = new SimpleHeaders();
    private final ExchangeState state = new ExchangeState();
    private final Map<String, Object> attachments = new HashMap<>();
    private final List<Runnable> onComplete = new ArrayList<>(2);
    private String relativePath;
    private String resolvedPath = "";
    private String queryString;
    private Map<String, Deque<String>> parameters;
    private int status = 200;
    private long id;
    private MemorySegment content;
    private boolean streamed;
    private long received;
    private boolean started;
    private boolean complete;
    private Encoding encoding;
    private OutputStream responseStream;
    /** what takes over the connection when the pipeline has ended: a stream of events or a WebSocket */
    private Upgrade upgrade;

    /** Something that keeps the connection after the pipeline has ended. */
    interface Upgrade {
        void run() throws IOException;
    }

    /** @throws IllegalArgumentException if the target is malformed */
    AbstractExchange(final Settings settings, final String method, final String target, final Headers requestHeaders) {
        this.settings = settings;
        this.method = method;
        this.requestHeaders = requestHeaders;
        final int q = target.indexOf('?');
        this.target = q < 0 ? target : target.substring(0, q);
        this.queryString = q < 0 ? "" : target.substring(q + 1);
        if (!settings.allowUnescaped() && Urls.hasUnescaped(target)) {
            throw new IllegalArgumentException("Characters that must be encoded in " + target);
        }

        var p = this.target;
        // absolute form: http://host/path
        final int scheme = p.startsWith("/") ? -1 : p.indexOf("://");
        if (scheme > 0) {
            final int slash = p.indexOf('/', scheme + 3);
            p = slash < 0 ? "/" : p.substring(slash);
        }
        // the parameters of a path segment, such as ;jsessionid=1, are not part of the path
        if (p.indexOf(';') >= 0) {
            p = p.replaceAll(";[^/]*", "");
        }
        this.path = Urls.decodePath(p, settings.urlCharset());
        this.relativePath = path;
    }

    // what depends on the carrier

    /** Sends the whole response. {@code body} is empty for a response without one. */
    abstract void respond(ByteBuffer[] body, long length) throws IOException;

    /** Sends the head, and returns the stream of the body, whose close ends the response. */
    abstract OutputStream respondStreaming() throws IOException;

    /** Reads a piece of the body of the request: -1 at its end. */
    abstract int readBody(byte[] dst, int offset, int length) throws IOException;

    /** @return a copy of the rest of the body, when it is in the buffer of the connection already; null otherwise */
    MemorySegment bufferedBody() throws IOException {
        return null;
    }

    abstract boolean hasBody();

    /** The connection is no longer usable. */
    abstract void broken();

    abstract void openSse(Consumer<SseConnection> onConnect) throws IOException;

    abstract void openWebSocket(Consumer<WebSocketConnection> onConnect) throws IOException;

    // the request

    @Override
    public String method() {
        return method;
    }

    @Override
    public String path() {
        return path;
    }

    @Override
    public String relativePath() {
        return relativePath;
    }

    @Override
    public void relativePath(final String relativePath) {
        this.relativePath = relativePath;
    }

    @Override
    public String resolvedPath() {
        return resolvedPath;
    }

    @Override
    public void resolvedPath(final String resolvedPath) {
        this.resolvedPath = resolvedPath;
    }

    @Override
    public String queryString() {
        return queryString;
    }

    @Override
    public void queryString(final String queryString) {
        queryParameters(); // those of the query string received
        this.queryString = queryString;
    }

    @Override
    public String decodedQueryString() {
        return Urls.decodeQuery(queryString, settings.urlCharset());
    }

    @Override
    public Map<String, Deque<String>> queryParameters() {
        if (parameters == null) {
            parameters = Urls.parameters(queryString, settings.urlCharset(), settings.maxParameters());
        }
        return parameters;
    }

    @Override
    public String uri() {
        return target;
    }

    @Override
    public String url() {
        return target.startsWith("/") ? scheme() + "://" + hostAndPort() + target : target;
    }

    @Override
    public String scheme() {
        return isConnectionSecure() ? "https" : "http";
    }

    @Override
    public String hostAndPort() {
        final var host = requestHeaders.first("Host");
        if (host != null && !host.isEmpty()) {
            return host;
        }
        final var local = localAddress();
        final var name = local.getHostString();
        return local.getPort() == (isConnectionSecure() ? 443 : 80) ? name : name + ":" + local.getPort();
    }

    @Override
    public String hostName() {
        final var host = hostAndPort();
        if (host.startsWith("[")) {
            final int end = host.indexOf(']');
            return end < 0 ? host : host.substring(1, end);
        }
        final int colon = host.indexOf(':');
        return colon < 0 ? host : host.substring(0, colon);
    }

    @Override
    public boolean isSecure() {
        return isConnectionSecure();
    }

    @Override
    public java.net.InetSocketAddress remoteAddress() {
        return peerAddress();
    }

    @Override
    public Headers requestHeaders() {
        return requestHeaders;
    }

    @Override
    public String requestCookie(final String name) {
        return Urls.cookies(requestHeaders.all("Cookie"), settings.maxCookies()).get(name);
    }

    @Override
    public RequestBody requestBody() {
        return new MeteredRequestBody(this, new Body());
    }

    private final class Body implements RequestBodySource {
        @Override
        public boolean isPresent() {
            final var replaced = BufferedContent.get(AbstractExchange.this);
            return replaced == null ? hasBody() : replaced.length > 0;
        }

        @Override
        public long length() {
            final var replaced = BufferedContent.get(AbstractExchange.this);
            return replaced == null ? requestContentLength() : replaced.length;
        }

        @Override
        public MemorySegment content() throws IOException {
            final var replaced = BufferedContent.get(AbstractExchange.this);
            return replaced == null ? readContent() : MemorySegment.ofArray(replaced);
        }

        @Override
        public InputStream stream() throws IOException {
            final var replaced = BufferedContent.get(AbstractExchange.this);
            if (replaced != null) {
                return new ByteArrayInputStream(replaced);
            }
            if (content != null) {
                return new ByteArrayInputStream(content.toArray(ValueLayout.JAVA_BYTE));
            }
            streamed = true;
            checkDeclaredLength();
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    final var one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                }

                @Override
                public int read(final byte[] dst, final int offset, final int length) throws IOException {
                    return length == 0 ? 0 : receive(dst, offset, length);
                }
            };
        }
    }

    /** what was read of a body that turned out too large to keep in memory */
    private ByteBuffer ahead;

    private long maxBody() {
        if (settings.maxBodySize() > 0) {
            return settings.maxBodySize();
        }
        final var type = requestHeaders.first("Content-Type");
        return settings.maxMultipartSize() > 0 && type != null && type.startsWith("multipart/form-data") ? settings.maxMultipartSize() : Long.MAX_VALUE;
    }

    private void checkDeclaredLength() throws IOException {
        if (requestContentLength() > maxBody()) {
            throw new BodyTooLargeException(maxBody(), null);
        }
    }

    /** Reads a body of up to {@code limit} bytes and sets it as {@link BufferedContent}; a larger one stays to be read, whole. */
    void bufferBody(final int limit) throws IOException {
        final long declared = requestContentLength();
        if (!hasBody() || content != null || streamed || declared > limit || declared > maxBody() || BufferedContent.get(this) != null) {
            return;
        }
        final int most = (int) Math.min(limit, maxBody());
        var bytes = new byte[declared >= 0 ? (int) declared : Math.min(CHUNK, most + 1)];
        int size = 0;
        int n;
        while (size != declared && (n = readBody(bytes, size, bytes.length - size)) >= 0) {
            size += n;
            if (size > most) {
                ahead = ByteBuffer.wrap(bytes, 0, size);
                return;
            }
            if (size == bytes.length && size != declared) {
                bytes = Arrays.copyOf(bytes, (int) Math.min(size * 2L, most + 1L));
            }
        }
        BufferedContent.set(this, size == bytes.length ? bytes : Arrays.copyOf(bytes, size));
    }

    private int receive(final byte[] dst, final int offset, final int length) throws IOException {
        final int n;
        if (ahead != null && ahead.hasRemaining()) {
            n = Math.min(length, ahead.remaining());
            ahead.get(dst, offset, n);
        } else {
            ahead = null;
            n = readBody(dst, offset, length);
        }
        if (n > 0) {
            received += n;
            if (received > maxBody()) {
                throw new BodyTooLargeException(maxBody(), null);
            }
        }
        return n;
    }

    private MemorySegment readContent() throws IOException {
        if (content != null) {
            return content;
        }
        if (streamed) {
            throw new IllegalStateException("The body of the request has been read as a stream already");
        }
        if (!hasBody()) {
            return content = MemorySegment.ofArray(new byte[0]);
        }
        checkDeclaredLength();
        final var buffered = ahead == null ? bufferedBody() : null;
        if (buffered != null) {
            if (buffered.byteSize() > maxBody()) {
                throw new BodyTooLargeException(maxBody(), null);
            }
            return content = buffered;
        }

        final long declared = requestContentLength();
        if (declared > Integer.MAX_VALUE - 8) {
            throw new BodyTooLargeException(Integer.MAX_VALUE - 8, null);
        }
        var bytes = new byte[declared < 0 ? CHUNK : (int) Math.min(declared, TRUSTED_LENGTH)];
        int size = 0;
        while (true) {
            if (size == bytes.length) {
                if (size == declared) {
                    break;
                }
                if (size > (Integer.MAX_VALUE - 8) / 2) {
                    throw new BodyTooLargeException(Integer.MAX_VALUE - 8, null);
                }
                bytes = Arrays.copyOf(bytes, declared < 0 ? size * 2 : (int) Math.min(declared, size * 2L));
            }
            final int n = receive(bytes, size, bytes.length - size);
            if (n < 0) {
                break;
            }
            size += n;
        }
        return content = MemorySegment.ofArray(size == bytes.length ? bytes : Arrays.copyOf(bytes, size));
    }

    // the response

    @Override
    public int status() {
        return status;
    }

    @Override
    public void status(final int status) {
        if (started) {
            throw new IllegalStateException("The response has started already");
        }
        this.status = status;
    }

    @Override
    public Headers responseHeaders() {
        return responseHeaders;
    }

    @Override
    public boolean isResponseStarted() {
        return started;
    }

    /** Compresses the response, unless RESTHeart or a plugin has done it already. */
    void compress(final Encoding encoding) {
        this.encoding = encoding;
    }

    /** @return true if a response with this status has no body, whatever its headers say */
    boolean bodiless() {
        return status == 204 || status == 304 || status < 200;
    }

    /** Whether to compress the body. When the client asked for it as it is, the headers say that it is. */
    private boolean compressible() {
        if (encoding == null || bodiless() || responseHeaders.contains("Content-Encoding")) {
            return false;
        }
        if (encoding == Encoding.IDENTITY) {
            responseHeaders.set("Content-Encoding", encoding.token);
            return false;
        }
        return true;
    }

    private void start() {
        if (started) {
            throw new IllegalStateException("The response has started already");
        }
        started = true;
    }

    @Override
    public void send(final ByteBuffer[] body) {
        start();
        try {
            var buffers = body;
            long length = 0;
            for (final var b : body) {
                length += b.remaining();
            }
            if (length > 0 && compressible()) {
                final var compressed = new Bytes((int) Math.min(length / 2 + 64, 1 << 20));
                try (var out = encoding.wrap(compressed)) {
                    for (final var b : body) {
                        final var array = b.hasArray() ? b.array() : new byte[b.remaining()];
                        final int offset = b.hasArray() ? b.arrayOffset() + b.position() : 0;
                        final int size = b.remaining();
                        if (!b.hasArray()) {
                            b.duplicate().get(array);
                        }
                        out.write(array, offset, size);
                    }
                }
                buffers = new ByteBuffer[]{compressed.buffer()};
                length = compressed.size();
                responseHeaders.set("Content-Encoding", encoding.token);
                responseHeaders.add("Vary", "Accept-Encoding");
            }
            if (!bodiless()) {
                responseHeaders.set("Content-Length", length);
            }
            respond(buffers, length);
        } catch (final IOException e) {
            LOGGER.debug("Cannot send the response, the client is gone", e);
            broken();
        }
        completed();
    }

    /** A buffer that gives its bytes without copying them. */
    private static final class Bytes extends ByteArrayOutputStream {
        Bytes(final int size) {
            super(size);
        }

        ByteBuffer buffer() {
            return ByteBuffer.wrap(buf, 0, count);
        }
    }

    @Override
    public void end() {
        if (complete) {
            return;
        }
        if (responseStream != null) {
            try {
                responseStream.close();
            } catch (final IOException e) {
                LOGGER.debug("Cannot send the response, the client is gone", e);
                broken();
            }
        } else if (!started) {
            respondEmpty();
        }
        completed();
    }

    /**
     * Sends the response with no body. Its length is zero whatever the headers say: a handler that failed after
     * setting the length of what it was going to send would leave the client waiting for those bytes.
     */
    private void respondEmpty() {
        started = true;
        try {
            if ("HEAD".equals(method())) {
                // the headers of a HEAD are those of the GET: the length is that of the body that is not sent
                if (!bodiless() && !responseHeaders.contains("Content-Length")) {
                    responseHeaders.set("Content-Length", 0);
                }
            } else if (!bodiless()) {
                responseHeaders.set("Content-Length", 0);
                responseHeaders.remove("Content-Encoding");
            }
            respond(new ByteBuffer[0], 0);
        } catch (final IOException e) {
            LOGGER.debug("Cannot send the response, the client is gone", e);
            broken();
        }
    }

    @Override
    public OutputStream responseStream() {
        if (responseStream == null) {
            responseStream = new ResponseStream();
        }
        return responseStream;
    }

    /** The head goes with the first bytes, or at the close: a service can still set headers until then. */
    private final class ResponseStream extends OutputStream {
        private OutputStream out;
        private boolean closed;

        private OutputStream out() throws IOException {
            if (out == null) {
                start();
                if (compressible()) {
                    responseHeaders.set("Content-Encoding", encoding.token);
                    responseHeaders.add("Vary", "Accept-Encoding");
                    responseHeaders.remove("Content-Length");
                    out = encoding.wrap(respondStreaming());
                } else {
                    out = respondStreaming();
                }
            }
            return out;
        }

        @Override
        public void write(final int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(final byte[] bytes, final int offset, final int length) throws IOException {
            if (closed) {
                throw new IOException("The response has been sent already");
            }
            try {
                out().write(bytes, offset, length);
            } catch (final IOException e) {
                broken();
                throw e;
            }
        }

        @Override
        public void flush() throws IOException {
            if (!closed) {
                out().flush();
            }
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                closed = true;
                if (out == null && !started) {
                    // nothing was written: the response has no body. Not end(), which closes this stream and, finding
                    // it closed, would send nothing
                    respondEmpty();
                    completed();
                    return;
                }
                out().close();
                completed();
            }
        }
    }

    /** The exchange has ended: whatever was registered runs, the last first, as on Undertow. */
    final void completed() {
        if (complete) {
            return;
        }
        complete = true;
        for (int i = onComplete.size() - 1;i >= 0;i--) {
            try {
                onComplete.get(i).run();
            } catch (final Throwable t) {
                LOGGER.error("An action at the end of the exchange failed", t);
            }
        }
    }

    @Override
    public boolean isComplete() {
        return complete;
    }

    @Override
    public boolean isResponseComplete() {
        return complete;
    }

    @Override
    public void runBlocking(final BlockingTask task) {
        mayWait();
        try {
            task.run();
        } catch (final Exception e) {
            LambdaUtils.throwsSneakyException(e);
        }
    }

    @Override
    public void onComplete(final Runnable action) {
        if (complete) {
            action.run();
        } else {
            onComplete.add(action);
        }
    }

    @Override
    public void acceptSse(final Consumer<SseConnection> onConnect) {
        start();
        upgrade = () -> openSse(onConnect);
    }

    @Override
    public void acceptWebSocket(final Consumer<WebSocketConnection> onConnect) {
        if (!"websocket".equalsIgnoreCase(requestHeaders.first("Upgrade")) && !"CONNECT".equals(method)) {
            status(404); // as Undertow answers to a request that is not a handshake
            end();
            return;
        }
        start();
        upgrade = () -> openWebSocket(onConnect);
    }

    Upgrade upgrade() {
        return upgrade;
    }

    /** Called before anything that may wait: this thread may be the one that waits for the other connections. */
    void mayWait() {
    }

    @Override
    public String requestId() {
        if (id == 0) {
            id = IDS.incrementAndGet();
        }
        return Long.toString(id, 36);
    }

    @Override
    public ExchangeState state() {
        return state;
    }

    @Override
    public Map<String, Object> attachments() {
        return attachments;
    }
}
