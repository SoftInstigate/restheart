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

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Registry to keep track of ChangeStreamWorkers
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class ChangeStreamWorkers {
    private final Map<ChangeStreamWorkerKey, ChangeStreamWorker> CHANGE_STREAM_WORKERS = new ConcurrentHashMap<>();

    public static ChangeStreamWorkers getInstance() {
        return SingletonHolder.INSTANCE;
    }

    public Optional<ChangeStreamWorker> get(ChangeStreamWorkerKey key) {
        var csw = CHANGE_STREAM_WORKERS.get(key);

        if (csw == null) {
            return Optional.empty();
        } else {
            return Optional.of(csw);
        }
    }

    public boolean put(ChangeStreamWorker csw) {
        return CHANGE_STREAM_WORKERS.putIfAbsent(csw.getKey(), csw) == null;
    }

    public boolean remove(ChangeStreamWorkerKey key) {
        return CHANGE_STREAM_WORKERS.remove(key) == null;
    }

    /**
     * Removes a worker, if it is the one registered for its stream. A worker that ends must not remove the
     * one that has taken its place in the meantime.
     *
     * @param worker the worker
     * @return true if it was registered, and no longer is
     */
    boolean remove(ChangeStreamWorker worker) {
        return CHANGE_STREAM_WORKERS.remove(worker.getKey(), worker);
    }

    /**
     * @param key the stream
     * @param worker makes the worker of the stream, if there is none
     * @return the worker registered for the stream, started if it was made now
     */
    ChangeStreamWorker getOrStart(ChangeStreamWorkerKey key, java.util.function.Supplier<ChangeStreamWorker> worker) {
        final var made = new ChangeStreamWorker[1];
        final var ret = CHANGE_STREAM_WORKERS.computeIfAbsent(key, k -> made[0] = worker.get());
        if (made[0] != null) {
            org.restheart.utils.ThreadsUtils.virtualThreadsExecutor().execute(made[0]);
        }
        return ret;
    }

    public Set<ChangeStreamWorker> getWorkersOnDb(String db) {
        if (db == null) {
            return new HashSet<>();
        } else {
            return CHANGE_STREAM_WORKERS.values().stream()
                    .filter(csw -> db.equals(csw.getDbName()))
                    .collect(Collectors.toSet());
        }
    }

    public Set<ChangeStreamWorker> getWorkersOnCollection(String db, String coll) {
        if (db == null) {
            return new HashSet<>();
        } else {
            return CHANGE_STREAM_WORKERS.values().stream()
                    .filter(csw -> db.equals(csw.getDbName()) && coll.equals(csw.getCollName()))
                    .collect(Collectors.toSet());
        }
    }

    public Optional<ChangeStreamWorker> workerOfSession(WebSocketSession session) {
        return CHANGE_STREAM_WORKERS.values().stream()
                .filter(csw -> csw.websocketSessions().contains(session))
                .findFirst();
    }

    private static class SingletonHolder {
        private static final ChangeStreamWorkers INSTANCE = new ChangeStreamWorkers();
    }
}
