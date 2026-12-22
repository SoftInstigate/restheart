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
import java.nio.channels.CancelledKeyException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.concurrent.locks.LockSupport;

import org.restheart.utils.ThreadsUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Waits for the sockets of the clients, all of them, with one thread. A connection with no request in progress
 * has no thread: a virtual one starts when bytes arrive, and ends after the response. A thread that has to wait
 * for the client in the middle of a request is parked, and woken up from here.
 *
 * <p>The thread that waits is virtual too, so that it shares the threads of the system with the requests: with
 * one cpu there is only one, and going from the selector to a request and back does not involve the kernel.</p>
 */
final class Readiness {
    private static final Logger LOGGER = LoggerFactory.getLogger(Readiness.class);

    private final Selector selector;

    Readiness() throws IOException {
        this.selector = Selector.open();
        ThreadsUtils.virtualThreadsExecutor().execute(this::run);
    }

    /** What waits for one socket: at most one reader, or the task for the next request, and one writer. */
    final class Entry {
        private final SelectionKey key;
        private volatile Thread reader;
        private volatile Thread writer;
        private volatile Runnable next;

        private Entry(final SocketChannel channel) throws ClosedChannelException {
            this.key = channel.register(selector, 0, this);
        }

        void awaitReadable() throws IOException {
            final var me = Thread.currentThread();
            reader = me;
            want(SelectionKey.OP_READ);
            while (reader == me && key.isValid()) {
                park();
            }
            reader = null;
        }

        void awaitWritable() throws IOException {
            final var me = Thread.currentThread();
            writer = me;
            want(SelectionKey.OP_WRITE);
            while (writer == me && key.isValid()) {
                park();
            }
            writer = null;
        }

        private void park() throws ClosedByInterruptException {
            LockSupport.park(this);
            if (Thread.currentThread().isInterrupted()) {
                // as a read that blocks does; parking again would return at once
                throw new ClosedByInterruptException();
            }
        }

        /** Runs the task, once, on a new virtual thread, when bytes arrive or the connection closes. */
        void onReadable(final Runnable task) {
            next = task;
            try {
                want(SelectionKey.OP_READ);
            } catch (final ClosedChannelException e) {
                wakeReader();
            }
        }

        private void want(final int op) throws ClosedChannelException {
            try {
                key.interestOpsOr(op);
            } catch (final CancelledKeyException e) {
                throw new ClosedChannelException();
            }
            selector.wakeup();
        }

        private void ready() {
            final int ops;
            try {
                ops = key.readyOps();
                key.interestOpsAnd(~ops);
            } catch (final CancelledKeyException e) {
                closed();
                return;
            }
            if ((ops & SelectionKey.OP_READ) != 0) {
                wakeReader();
            }
            if ((ops & SelectionKey.OP_WRITE) != 0) {
                wakeWriter();
            }
        }

        private synchronized void wakeReader() {
            final var task = next;
            if (task != null) {
                next = null;
                ThreadsUtils.virtualThreadsExecutor().execute(task);
            }
            final var waiting = reader;
            reader = null;
            LockSupport.unpark(waiting);
        }

        private void wakeWriter() {
            final var waiting = writer;
            writer = null;
            LockSupport.unpark(waiting);
        }

        /** The channel has been closed: who waits has to know. */
        void closed() {
            wakeReader();
            wakeWriter();
        }
    }

    Entry add(final SocketChannel channel) throws ClosedChannelException {
        return new Entry(channel);
    }

    private void run() {
        while (selector.isOpen()) {
            try {
                selector.select(key -> ((Entry) key.attachment()).ready());
            } catch (final ClosedSelectorException e) {
                return;
            } catch (final Exception e) {
                LOGGER.error("Error waiting for the connections", e);
            }
        }
    }

    void stop() {
        try {
            selector.close();
        } catch (final IOException e) {
            LOGGER.debug("Cannot close the selector", e);
        }
    }
}
