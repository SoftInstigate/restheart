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
import java.lang.management.ManagementFactory;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.concurrent.locks.LockSupport;

import jdk.management.VirtualThreadSchedulerMXBean;

import org.restheart.utils.ThreadsUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Waits for the sockets of the clients assigned to it, with one thread, the leader. A connection with no request in
 * progress has no thread. When bytes arrive the leader serves the request itself; a request that may have to wait,
 * for the database or for the client, first gives the lead to a new thread, see {@link #handOver()}, and goes on
 * in its own. So a request that never waits, as those of the non-blocking services, costs no thread.
 *
 * <p>The leader is a virtual thread, so that it shares the threads of the system with the requests: with
 * one cpu there is only one, and going from the selector to a request and back does not involve the kernel.</p>
 */
final class Readiness {
    private static final Logger LOGGER = LoggerFactory.getLogger(Readiness.class);

    /**
     * For how long, in nanoseconds, the leader goes on before the other virtual threads have their turn. With many
     * requests it always finds some, never waits, and would keep its thread of the system: the requests that wait
     * for the database would never go on.
     */
    private static final long TURN = 200_000;

    /**
     * For how long, in nanoseconds, the leader stops at the end of its turn, if others wait for theirs. Not less:
     * with one cpu a shorter pause ends before the scheduler has left the queue of this thread, and changes nothing.
     */
    private static final long PAUSE = 50_000;

    private static final VirtualThreadSchedulerMXBean SCHEDULER = ManagementFactory.getPlatformMXBean(VirtualThreadSchedulerMXBean.class);

    private final Selector selector;
    /** if false each request has its thread from the start */
    private final boolean leaderServes;
    /** the requests that have arrived and wait for the leader; only the leader uses it */
    private final ArrayDeque<Runnable> arrived = new ArrayDeque<>();
    private volatile Thread leader;

    /** @param leaderServes true if the thread that waits for the connections also serves the requests that never wait */
    Readiness(final boolean leaderServes) throws IOException {
        this.selector = Selector.open();
        this.leaderServes = leaderServes;
        ThreadsUtils.virtualThreadsExecutor().execute(this::lead);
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
            handOver(); // only the leader could wake this thread up
            final var me = Thread.currentThread();
            reader = me;
            want(SelectionKey.OP_READ);
            while (reader == me && key.isValid()) {
                park();
            }
            reader = null;
        }

        void awaitWritable() throws IOException {
            handOver();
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

        /** Runs the task, once, when bytes arrive or the connection closes: on the leader, or on a new virtual thread. */
        void onReadable(final Runnable task) {
            next = task;
            try {
                want(SelectionKey.OP_READ);
            } catch (final ClosedChannelException e) {
                wakeReader();
            }
        }

        void mayWait() {
            handOver();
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
                if (leaderServes && Thread.currentThread() == leader) {
                    arrived.add(task);
                } else {
                    ThreadsUtils.virtualThreadsExecutor().execute(task);
                }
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

    /** To be called before anything that may wait: if this thread is the leader, a new one takes its place. */
    void handOver() {
        if (Thread.currentThread() == leader) {
            leader = null;
            ThreadsUtils.virtualThreadsExecutor().execute(this::lead);
        }
    }

    private void lead() {
        final var me = Thread.currentThread();
        leader = me;
        long turn = System.nanoTime();
        while (leader == me && selector.isOpen()) {
            try {
                if (System.nanoTime() - turn >= TURN) {
                    if (SCHEDULER.getQueuedVirtualThreadCount() > 0) {
                        // not Thread.yield(): the scheduler takes the tasks of a queue until it is empty, and this
                        // thread would go back to the same one, never empty, with the others waiting in another
                        LockSupport.parkNanos(PAUSE);
                    }
                    turn = System.nanoTime();
                }
                final var request = arrived.poll();
                if (request != null) {
                    request.run();
                    Thread.interrupted(); // an interrupt meant for the request would keep the selector from waiting
                } else {
                    // the requests run out of here: the selector is locked until this returns
                    selector.select(key -> ((Entry) key.attachment()).ready());
                }
            } catch (final ClosedSelectorException e) {
                return;
            } catch (final Throwable t) {
                LOGGER.error("Error waiting for the connections", t);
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
