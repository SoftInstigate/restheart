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
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.concurrent.locks.ReentrantLock;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLException;

/** TLS on a connection, with the engine of the JDK and blocking calls. */
final class TlsTransport implements Transport {
    private final Plain socket;
    private final SSLEngine engine;
    /** read from the network and not decrypted yet, between position and limit */
    private final ByteBuffer netIn;
    private final ByteBuffer netOut;
    /** decrypted and not read yet, between position and limit */
    private ByteBuffer appIn;
    // a read may have to write, to answer to a change of keys
    private final ReentrantLock writing = new ReentrantLock();

    TlsTransport(final SocketChannel channel, final Readiness readiness, final SSLContext context, final String... protocols) throws IOException {
        this.socket = new Plain(channel, readiness);
        this.engine = context.createSSLEngine();
        engine.setUseClientMode(false);
        final var parameters = engine.getSSLParameters();
        parameters.setApplicationProtocols(protocols);
        parameters.setUseCipherSuitesOrder(true);
        engine.setSSLParameters(parameters);
        final var session = engine.getSession();
        this.netIn = ByteBuffer.allocateDirect(session.getPacketBufferSize()).limit(0);
        this.netOut = ByteBuffer.allocateDirect(session.getPacketBufferSize());
        this.appIn = ByteBuffer.allocate(session.getApplicationBufferSize()).limit(0);
    }

    void handshake() throws IOException {
        engine.beginHandshake();
        while (true) {
            switch (engine.getHandshakeStatus()) {
                case FINISHED, NOT_HANDSHAKING -> {
                    return;
                }
                case NEED_TASK -> tasks();
                case NEED_WRAP -> wrap(ByteBuffer.allocate(0));
                case NEED_UNWRAP, NEED_UNWRAP_AGAIN -> {
                    if (!unwrap()) {
                        throw new EOFException("The client closed the connection during the TLS handshake");
                    }
                }
            }
        }
    }

    private void tasks() {
        for (var task = engine.getDelegatedTask();task != null;task = engine.getDelegatedTask()) {
            task.run();
        }
    }

    /** Decrypts one record into appIn, that is empty. @return false at the end of the connection */
    private boolean unwrap() throws IOException {
        while (true) {
            appIn.clear();
            final var result = engine.unwrap(netIn, appIn);
            appIn.flip();
            switch (result.getStatus()) {
                case OK -> {
                    return true;
                }
                case CLOSED -> {
                    return false;
                }
                case BUFFER_OVERFLOW -> appIn = ByteBuffer.allocate(Math.max(appIn.capacity() * 2, engine.getSession().getApplicationBufferSize())).limit(0);
                case BUFFER_UNDERFLOW -> {
                    netIn.compact();
                    final int n;
                    try {
                        n = socket.read(netIn);
                    } finally {
                        netIn.flip();
                    }
                    if (n < 0) {
                        return false;
                    }
                }
            }
        }
    }

    private void wrap(final ByteBuffer src) throws IOException {
        do {
            netOut.clear();
            final var result = engine.wrap(src, netOut);
            netOut.flip();
            if (netOut.hasRemaining()) {
                socket.write(netOut);
            }
            if (result.getStatus() == javax.net.ssl.SSLEngineResult.Status.CLOSED && src.hasRemaining()) {
                throw new SSLException("The TLS session is closed");
            }
            if (result.getHandshakeStatus() == HandshakeStatus.NEED_TASK) {
                tasks();
            }
        } while (src.hasRemaining());
    }

    @Override
    public int read(final ByteBuffer dst) throws IOException {
        while (!appIn.hasRemaining()) {
            if (!unwrap()) {
                return -1;
            }
            final var status = engine.getHandshakeStatus();
            if (status == HandshakeStatus.NEED_TASK) {
                tasks();
            }
            if (engine.getHandshakeStatus() == HandshakeStatus.NEED_WRAP) {
                writing.lock();
                try {
                    wrap(ByteBuffer.allocate(0));
                } finally {
                    writing.unlock();
                }
            }
        }
        final int n = Math.min(dst.remaining(), appIn.remaining());
        dst.put(dst.position(), appIn, appIn.position(), n);
        dst.position(dst.position() + n);
        appIn.position(appIn.position() + n);
        return n;
    }

    @Override
    public void write(final ByteBuffer... src) throws IOException {
        writing.lock();
        try {
            for (final var b : src) {
                if (b.hasRemaining()) {
                    wrap(b);
                }
            }
        } finally {
            writing.unlock();
        }
    }

    @Override
    public boolean hasInput() {
        // what is not decrypted may be a piece of a record: then the thread waits for the rest
        return appIn.hasRemaining() || netIn.hasRemaining();
    }

    @Override
    public void onReadable(final Runnable task) {
        socket.onReadable(task);
    }

    @Override
    public void mayWait() {
        socket.mayWait();
    }

    @Override
    public boolean isSecure() {
        return true;
    }

    @Override
    public String protocol() {
        final var ret = engine.getApplicationProtocol();
        return ret == null || ret.isEmpty() ? null : ret;
    }

    @Override
    public InetSocketAddress peer() {
        return socket.peer();
    }

    @Override
    public InetSocketAddress local() {
        return socket.local();
    }

    @Override
    public void deadline(final Deadline deadline) {
        socket.deadline(deadline);
    }

    @Override
    public void close() {
        // the alert that says the end is not a cut, if the socket takes it now: a client that reads nothing must not
        // hold who closes, which may be the thread that watches the deadlines of every connection
        if (writing.tryLock()) {
            try {
                engine.closeOutbound();
                netOut.clear();
                engine.wrap(ByteBuffer.allocate(0), netOut);
                netOut.flip();
                socket.writeNow(netOut);
            } catch (final IOException e) {
                // the client is gone
            } finally {
                writing.unlock();
            }
        }
        socket.close();
    }
}
