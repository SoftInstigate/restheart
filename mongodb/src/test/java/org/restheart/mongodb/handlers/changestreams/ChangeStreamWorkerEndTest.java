/*-
 * ========================LICENSE_START=================================
 * restheart-mongodb
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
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
package org.restheart.mongodb.handlers.changestreams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.BsonArray;
import org.bson.json.JsonMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import io.undertow.server.handlers.sse.ServerSentEventConnection;

/**
 * A session that arrives while the worker of its stream ends. The worker ends when its last session closes,
 * and for a moment it was still registered: the session that arrived then joined it and received nothing, or
 * found no worker and was closed with "Cannot find Change Stream Worker".
 *
 * <p>No MongoDB here: the workers of these tests are never started, the tests are on who is registered
 * and on who takes a session.</p>
 */
public class ChangeStreamWorkerEndTest {
    private final ChangeStreamWorkerKey key = new ChangeStreamWorkerKey("http://localhost/db/end/_streams/s", new BsonArray(), JsonMode.RELAXED);
    private final ChangeStreamWorkers registry = ChangeStreamWorkers.getInstance();

    private ChangeStreamWorker worker() {
        return new ChangeStreamWorker(key, List.of(), "db", "end");
    }

    @AfterEach
    void clean() {
        registry.remove(key);
    }

    @Test
    void aWorkerThatEndsTakesNoSession_andIsNoLongerTheOneOfItsStream() {
        final var worker = worker();
        assertTrue(registry.put(worker));

        final var first = mock(ServerSentEventConnection.class);
        assertTrue(worker.join(first));

        // not idle: it stays
        worker.terminateIfIdle();
        assertSame(worker, registry.get(key).orElseThrow());
        assertTrue(worker.join(mock(ServerSentEventConnection.class)), "a worker with sessions takes more");

        worker.sseSessions().clear();
        worker.terminateIfIdle();

        assertFalse(worker.join(mock(ServerSentEventConnection.class)), "a worker that is ending refuses the session");
        assertTrue(worker.sseSessions().isEmpty(), "and does not keep it");
        assertTrue(registry.get(key).isEmpty(), "and the next session finds no worker, so that it starts one");
    }

    @Test
    void aSessionThatIsRefusedGetsANewWorker() {
        final var ending = worker();
        assertTrue(registry.put(ending));
        ending.terminateIfIdle();

        final var made = new AtomicInteger();
        // what the handler does: ask for the worker of the stream until one takes the session
        final var session = mock(ServerSentEventConnection.class);
        ChangeStreamWorker joined = null;
        for (int attempt = 0; attempt < 5 && joined == null; attempt++) {
            final var candidate = registry.get(key).orElseGet(() -> {
                made.incrementAndGet();
                final var fresh = worker();
                registry.put(fresh);
                return fresh;
            });
            if (candidate.join(session)) {
                joined = candidate;
            }
        }

        assertNotSame(ending, joined);
        assertEquals(1, made.get());
        assertTrue(joined.sseSessions().contains(session));
    }

    @Test
    void aWorkerThatEndsDoesNotRemoveTheOneThatTookItsPlace() {
        final var old = worker();
        assertTrue(registry.put(old));
        old.terminateIfIdle();

        final var current = worker();
        assertTrue(registry.put(current));

        // the old one ends for good, as its thread does when it leaves the loop of the events
        old.close();
        assertSame(current, registry.get(key).orElseThrow());

        assertFalse(registry.remove(old));
        assertTrue(registry.remove(current));
    }

    @Test
    void aWorkerThatIsClosedTakesNoSession() {
        final var worker = worker();
        assertTrue(registry.put(worker));
        assertTrue(worker.join(mock(ServerSentEventConnection.class)));

        worker.close();

        assertTrue(worker.sseSessions().isEmpty());
        assertFalse(worker.join(mock(ServerSentEventConnection.class)));
        assertTrue(registry.get(key).isEmpty());
    }

    /**
     * The worker ends by itself when an event, or an error of the stream, finds it without sessions. A session that
     * joins right then is refused, and gets a new worker: accepted, it would be closed with the worker.
     */
    @Test
    void aWorkerThatFindsItselfWithoutSessionsTakesNoneFromThenOn() {
        final var worker = worker();
        assertTrue(registry.put(worker));

        final var session = mock(ServerSentEventConnection.class);
        assertTrue(worker.join(session));
        assertFalse(worker.endsWithNoSessions(), "with a session it goes on");
        assertTrue(worker.join(mock(ServerSentEventConnection.class)));
        assertSame(worker, registry.get(key).orElseThrow());

        worker.sseSessions().clear();
        assertTrue(worker.endsWithNoSessions());

        assertFalse(worker.join(mock(ServerSentEventConnection.class)), "the session that arrives now needs another worker");
        assertTrue(worker.sseSessions().isEmpty());
        assertTrue(registry.get(key).isEmpty(), "and finds none, so that it starts one");
        assertTrue(worker.endsWithNoSessions(), "asked again, the answer is the same");
    }
}
