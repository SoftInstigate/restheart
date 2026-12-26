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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;

/** The bytes of a connection, plain or inside TLS, read and written with blocking calls. */
interface Transport extends AutoCloseable {
    /**
     * @param dst where the bytes go
     * @return how many were read, at least one, or -1 at the end
     */
    int read(ByteBuffer dst) throws IOException;

    /** Writes all the bytes of the buffers. Two threads may not write at the same time. */
    void write(ByteBuffer... src) throws IOException;

    boolean isSecure();

    /** @return true if a read gives something without waiting for the socket */
    boolean hasInput();

    /** Runs the task when bytes arrive, or the connection closes. */
    void onReadable(Runnable task);

    /** To be called before anything that may wait: see {@link Readiness#handOver()}. */
    void mayWait();

    /** @return the protocol chosen with ALPN, or null */
    default String protocol() {
        return null;
    }

    InetSocketAddress peer();

    InetSocketAddress local();

    /** Closes the connection, whatever thread is reading or writing. */
    @Override
    void close();

    final class Plain implements Transport {
        private final SocketChannel channel;
        private final InetSocketAddress peer;
        private final InetSocketAddress local;
        private final Readiness.Entry readiness;

        Plain(final SocketChannel channel, final Readiness readiness) throws IOException {
            this.channel = channel;
            this.peer = (InetSocketAddress) channel.getRemoteAddress();
            this.local = (InetSocketAddress) channel.getLocalAddress();
            channel.configureBlocking(false);
            this.readiness = readiness.add(channel);
        }

        @Override
        public int read(final ByteBuffer dst) throws IOException {
            int n;
            while ((n = channel.read(dst)) == 0 && dst.hasRemaining()) {
                readiness.awaitReadable();
            }
            return n;
        }

        @Override
        public boolean hasInput() {
            return false;
        }

        @Override
        public void onReadable(final Runnable task) {
            readiness.onReadable(task);
        }

        @Override
        public void mayWait() {
            readiness.mayWait();
        }

        @Override
        public void write(final ByteBuffer... src) throws IOException {
            if (src.length == 1) {
                while (src[0].hasRemaining()) {
                    if (channel.write(src[0]) == 0) {
                        readiness.awaitWritable();
                    }
                }
                return;
            }
            int first = 0;
            while (true) {
                while (first < src.length && !src[first].hasRemaining()) {
                    first++;
                }
                if (first == src.length) {
                    return;
                }
                if (channel.write(src, first, src.length - first) == 0) {
                    readiness.awaitWritable();
                }
            }
        }

        @Override
        public boolean isSecure() {
            return false;
        }

        @Override
        public InetSocketAddress peer() {
            return peer;
        }

        @Override
        public InetSocketAddress local() {
            return local;
        }

        @Override
        public void close() {
            try {
                channel.close();
            } catch (final IOException e) {
                // there is nothing else to do with it
            }
            readiness.closed();
        }
    }
}
