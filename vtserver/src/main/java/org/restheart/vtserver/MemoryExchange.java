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

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.foreign.MemorySegment;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

import org.restheart.http.Headers;
import org.restheart.http.SseConnection;
import org.restheart.http.WebSocketConnection;

/** A request that RESTHeart makes to itself: it goes to the pipeline as it is, with no bytes of HTTP. */
final class MemoryExchange extends AbstractExchange {
    private static final InetSocketAddress HERE = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private final byte[] body;
    private final ByteArrayOutputStream response = new ByteArrayOutputStream();
    private int read;

    MemoryExchange(final Settings settings, final String method, final String target, final Headers headers, final byte[] body) {
        super(settings, method, target, headers);
        this.body = body == null ? new byte[0] : body;
    }

    byte[] response() {
        return response.toByteArray();
    }

    @Override
    void respond(final ByteBuffer[] body, final long length) {
        if (!bodiless() && !"HEAD".equals(method())) {
            for (final var b : body) {
                final var bytes = new byte[b.remaining()];
                b.get(bytes);
                response.writeBytes(bytes);
            }
        }
    }

    @Override
    OutputStream respondStreaming() {
        return response;
    }

    @Override
    int readBody(final byte[] dst, final int offset, final int length) {
        final int n = Math.min(length, body.length - read);
        if (n <= 0) {
            return -1;
        }
        System.arraycopy(body, read, dst, offset, n);
        read += n;
        return n;
    }

    @Override
    MemorySegment bufferedBody() {
        read = body.length;
        return MemorySegment.ofArray(body);
    }

    @Override
    boolean hasBody() {
        return body.length > 0;
    }

    @Override
    void broken() {
        // memory does not break
    }

    @Override
    void openSse(final Consumer<SseConnection> onConnect) {
        throw new UnsupportedOperationException("a request in memory has no connection to keep open");
    }

    @Override
    void openWebSocket(final Consumer<WebSocketConnection> onConnect) {
        throw new UnsupportedOperationException("a request in memory has no connection to keep open");
    }

    @Override
    public String protocol() {
        return "HTTP/1.1";
    }

    @Override
    public boolean isConnectionSecure() {
        return false;
    }

    @Override
    public InetSocketAddress peerAddress() {
        return HERE;
    }

    @Override
    public InetSocketAddress localAddress() {
        return HERE;
    }

    @Override
    public long requestContentLength() {
        return body.length;
    }
}
