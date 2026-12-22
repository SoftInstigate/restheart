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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import org.restheart.http.HttpExchange;
import org.restheart.utils.ThreadsUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** What a stream of events and a WebSocket have in common: who writes, the pings, the end. */
abstract class LongLived {
    private static final Logger LOGGER = LoggerFactory.getLogger(LongLived.class);

    interface Write {
        void run() throws IOException;
    }

    private final HttpExchange exchange;
    private final Runnable closer;
    private final ReentrantLock writing = new ReentrantLock();
    private final List<Runnable> onClose = new ArrayList<>(2);
    private volatile boolean open = true;

    /** @param closer closes what carries this stream */
    LongLived(final HttpExchange exchange, final Runnable closer) {
        this.exchange = exchange;
        this.closer = closer;
    }

    public HttpExchange exchange() {
        return exchange;
    }

    public boolean isOpen() {
        return open;
    }

    /** One write at a time; one that fails closes the stream. Nothing is written after the close. */
    final void write(final Write write) {
        writing.lock();
        try {
            if (open) {
                write.run();
            }
        } catch (final IOException e) {
            LOGGER.debug("The client is gone, closing its stream", e);
            closed();
        } finally {
            writing.unlock();
        }
    }

    abstract void ping() throws IOException;

    public void keepAlive(final Duration interval) {
        ThreadsUtils.virtualThreadsExecutor().execute(() -> {
            try {
                while (open) {
                    Thread.sleep(interval);
                    write(this::ping);
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** Runs {@code action} once, at the close, or now if the stream is closed already. */
    public void onClose(final Runnable action) {
        synchronized (onClose) {
            if (open) {
                onClose.add(action);
                return;
            }
        }
        run(action);
    }

    /** The stream has ended, whoever ended it. */
    final void closed() {
        final List<Runnable> actions;
        synchronized (onClose) {
            if (!open) {
                return;
            }
            open = false;
            actions = List.copyOf(onClose);
        }
        closer.run();
        actions.forEach(LongLived::run);
    }

    private static void run(final Runnable action) {
        try {
            action.run();
        } catch (final Throwable t) {
            LOGGER.error("An action at the close of a stream failed", t);
        }
    }
}
