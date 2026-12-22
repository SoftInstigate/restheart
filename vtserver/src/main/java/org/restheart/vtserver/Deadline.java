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

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * When a connection must have done something, or it is closed. Reads have no timeout of their own: one
 * thread looks at every connection twice a second, so setting a deadline is one write in memory.
 */
final class Deadline {
    private static final int EVERY_MILLIS = 500;

    private final Transport transport;
    private volatile long at = Long.MAX_VALUE;

    private Deadline(final Transport transport) {
        this.transport = transport;
    }

    /** @param millis from now; none if not positive */
    void in(final long millis) {
        final long next = millis <= 0 ? Long.MAX_VALUE : System.currentTimeMillis() + millis;
        if (next != at) {
            at = next;
        }
    }

    void none() {
        in(0);
    }

    /** The open connections. */
    static final class Watch {
        private final Set<Deadline> open = ConcurrentHashMap.newKeySet();
        private volatile Thread thread;

        void start() {
            thread = Thread.ofVirtual().name("vtServer deadlines").start(() -> {
                try {
                    while (true) {
                        Thread.sleep(EVERY_MILLIS);
                        final long now = System.currentTimeMillis();
                        for (final var d : open) {
                            if (d.at < now) {
                                d.transport.close();
                            }
                        }
                    }
                } catch (final InterruptedException e) {
                    // the server stopped
                }
            });
        }

        Deadline add(final Transport transport) {
            final var ret = new Deadline(transport);
            open.add(ret);
            return ret;
        }

        void remove(final Deadline deadline) {
            open.remove(deadline);
        }

        void stop() {
            if (thread != null) {
                thread.interrupt();
            }
            open.forEach(d -> d.transport.close());
        }
    }
}
