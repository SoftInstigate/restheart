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

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bson.BsonArray;
import org.bson.BsonValue;
import org.bson.BsonDocument;
import org.bson.BsonNull;
import org.bson.BsonString;
import org.bson.Document;
import org.restheart.mongodb.RHMongoClients;
import org.restheart.utils.BsonUtils;
import org.restheart.utils.LambdaUtils;
import org.restheart.utils.ThreadsUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mongodb.MongoException;
import com.mongodb.MongoInterruptedException;
import com.mongodb.client.ChangeStreamIterable;
import com.mongodb.client.model.changestream.ChangeStreamDocument;
import com.mongodb.client.model.changestream.FullDocument;

import io.undertow.server.handlers.sse.ServerSentEventConnection;
import io.undertow.util.AttachmentKey;
import io.undertow.websockets.core.WebSocketCallback;
import io.undertow.websockets.core.WebSocketChannel;
import io.undertow.websockets.core.WebSockets;

/**
 * ChangeStreamWorker initiates and monitors the MongoDB change stream
 * and dispatches virtual threads to send change events to clients.
 *
 * <p>Each worker holds a single MongoDB change stream cursor shared across all
 * connected sessions (both WebSocket and SSE) that have the same
 * {@link ChangeStreamWorkerKey}. The worker self-terminates when all sessions
 * of both types have disconnected.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
 */
public class ChangeStreamWorker implements Runnable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChangeStreamWorker.class);

    public static final AttachmentKey<Map<String, BsonValue>> BOUND_VARS_KEY = AttachmentKey.create(Map.class);

    private final ChangeStreamWorkerKey key;
    private final List<BsonDocument> resolvedStages;
    private final String dbName;
    private final String collName;
    private final NotifyWhenEvaluator notifyWhenEvaluator;

    /**
     * Where the stream (re)opens: the initial token (from {@code Last-Event-ID}) until the first
     * event, then the token of the last event dispatched. When the stream fails and is reopened,
     * it continues right after that event: nothing written in between is lost or sent again.
     */
    private volatile BsonDocument resumeFrom;

    /**
     * 286 ChangeStreamHistoryLost; 280 ChangeStreamFatalError, which older servers return when the
     * resume token is no longer in the oplog.
     */
    private static final Set<Integer> HISTORY_LOST_CODES = Set.of(286, 280);

    private static final long REOPEN_DELAY_MS = 1_000;

    private final Set<WebSocketSession> websocketSessions = Collections.synchronizedSet(new HashSet<>());
    private final Set<ServerSentEventConnection> sseSessions = Collections.synchronizedSet(new HashSet<>());

    private Thread handlingVirtualThread = null;

    /**
     * true once the worker has ended or has been told to: from then on it takes no session. Guarded by this,
     * as the sessions that join and the end of the worker are: a session that arrives while the worker ends
     * either joins before, and keeps it alive, or is refused, and gets another worker. Without this a session
     * could join a worker that was ending, and receive nothing for ever.
     */
    private boolean ended = false;

    /**
     * Creates a worker without a resume token (stream starts from now).
     */
    public ChangeStreamWorker(ChangeStreamWorkerKey key, List<BsonDocument> resolvedStages, String dbName, String collName) {
        this(key, resolvedStages, dbName, collName, null, null);
    }

    /**
     * Creates a worker with an optional SSE resume token.
     *
     * @param resumeToken if non-null, the change stream resumes from the event
     *                    identified by this token (sourced from {@code Last-Event-ID})
     */
    public ChangeStreamWorker(ChangeStreamWorkerKey key, List<BsonDocument> resolvedStages, String dbName, String collName, BsonDocument resumeToken) {
        this(key, resolvedStages, dbName, collName, resumeToken, null);
    }

    /**
     * Creates a worker with an optional SSE resume token and a per-client dispatch predicate.
     *
     * @param resumeToken         if non-null, the change stream resumes from the event
     *                            identified by this token (sourced from {@code Last-Event-ID})
     * @param notifyWhenEvaluator if non-null, evaluated per session before dispatching;
     *                            null means broadcast to all sessions
     */
    public ChangeStreamWorker(ChangeStreamWorkerKey key, List<BsonDocument> resolvedStages,
                              String dbName, String collName, BsonDocument resumeToken, NotifyWhenEvaluator notifyWhenEvaluator) {
        super();
        this.key = key;
        this.resolvedStages = resolvedStages;
        this.dbName = dbName;
        this.collName = collName;
        this.resumeFrom = resumeToken;
        this.notifyWhenEvaluator = notifyWhenEvaluator;
    }

    public ChangeStreamWorkerKey getKey() {
        return this.key;
    }

    public String getDbName() {
        return this.dbName;
    }

    public String getCollName() {
        return this.collName;
    }

    public Thread handlingVirtualThread() {
        return this.handlingVirtualThread;
    }

    @Override
    public void run() {
        synchronized (this) {
            if (ended) {
                // told to end before it started
                ChangeStreamWorkers.getInstance().remove(this);
                return;
            }
            this.handlingVirtualThread = Thread.currentThread();
        }

        LOGGER.debug("Change stream worker started {}", Thread.currentThread().getName());

        try {
            changeStreamEventsLoop();
        } catch (Exception t) {
            if (t instanceof NoMoreSessionsException) {
                LOGGER.debug("Closing Change Stream Worker {} since it has no active sessions", key);
            } else {
                LOGGER.error("Change Stream Worker {} died due to exception", key, t);
            }
        } finally {
            synchronized (this) {
                ended = true;
                ChangeStreamWorkers.getInstance().remove(this);
            }
            // a stream that ended by itself, as when its collection is dropped, or by an error: who listens has to know
            closeAllWebSocketSessions();
            closeAllSseSessions();
            LOGGER.debug("Change stream worker ended");
        }
    }

    /**
     * Executes the change stream events loop.
     *
     * <p>The driver resumes the stream by itself on resumable errors. On the other MongoDB errors
     * the stream is reopened after 1 second, after the last event dispatched (see
     * {@link #resumeFrom}). If the oplog no longer has that event, the events since then are lost:
     * the stream reopens from now, and a warning says so.
     */
    private void changeStreamEventsLoop() {
        while (true) {
            try {
                _changeStreamEventsLoop();
                return; // the stream ended, e.g. invalidated by a drop of the collection
            } catch (MongoInterruptedException mie) {
                close();
                return;
            } catch (MongoException me) {
                if (resumeFrom != null && HISTORY_LOST_CODES.contains(me.getCode())) {
                    LOGGER.warn("Change Stream Worker {} cannot resume after the last event sent, no longer in the oplog: "
                            + "the events since then are lost, reopening from now", key);
                    resumeFrom = null;
                } else {
                    LOGGER.error("MongoDB error on Change Stream Worker {}, reopening the change stream in {} ms",
                            key, REOPEN_DELAY_MS, me);
                }

                if (endsWithNoSessions()) {
                    return;
                }

                try {
                    Thread.sleep(REOPEN_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void _changeStreamEventsLoop() {
        LOGGER.debug("Change Stream Worker {} started listening for change events", this.key);
        final var changeStream = startChangeStream();

        changeStream.forEach(changeEvent -> {
            if (endsWithNoSessions()) {
                // no sessions left — self-terminate
                LambdaUtils.throwsSneakyException(new NoMoreSessionsException());
            }

            final var doc = getDocument(changeEvent);
            final var msg = BsonUtils.toJson(doc, key.getJsonMode());
            final var eventId = changeEvent.getResumeToken() != null
                    ? changeEvent.getResumeToken().toJson()
                    : null;

            // fan out to WebSocket sessions
            this.websocketSessions.stream().forEach(session -> ThreadsUtils.virtualThreadsExecutor().execute(() -> {
                try {
                    if (notifyWhenEvaluator == null || notifyWhenEvaluator.matches(doc, session.getBoundVars())) {
                        this.send(session, msg);
                        LOGGER.trace("Change event sent to WebSocket session {}", session.getId());
                    }
                } catch (Throwable t) {
                    LOGGER.error("Error sending change event to WebSocket session {}", session.getId(), t);
                }
            }));

            // fan out to SSE sessions
            this.sseSessions.stream().forEach(conn -> ThreadsUtils.virtualThreadsExecutor().execute(() -> {
                try {
                    var boundVars = conn.getAttachment(BOUND_VARS_KEY);
                    if (notifyWhenEvaluator == null || notifyWhenEvaluator.matches(doc, boundVars)) {
                        conn.send(msg, "change", eventId, null);
                        LOGGER.trace("Change event sent to SSE connection");
                    }
                } catch (Throwable t) {
                    LOGGER.error("Error sending change event to SSE connection", t);
                    conn.shutdown();
                    this.sseSessions.remove(conn);
                }
            }));

            // dispatched: if the stream fails from here on, it reopens after this event
            if (changeEvent.getResumeToken() != null) {
                this.resumeFrom = changeEvent.getResumeToken();
            }
        });
    }

    public Set<WebSocketSession> websocketSessions() {
        return this.websocketSessions;
    }

    public Set<ServerSentEventConnection> sseSessions() {
        return this.sseSessions;
    }

    private void send(WebSocketSession session, String message) {
        WebSockets.sendText(message, session.getChannel(), new WebSocketCallback<Void>() {
            @Override
            public void complete(final WebSocketChannel channel, Void context) {
            }

            @Override
            public void onError(final WebSocketChannel channel, Void context, Throwable throwable) {
                try {
                    session.close();
                    var sid = session.getId();
                    websocketSessions().removeIf(s -> s.getId().equals(sid));
                } catch (IOException e) {
                    LOGGER.warn("Error closing WebSocket session {}", session.getId(), e);
                }
            }
        });
    }

    /**
     * @param session a session that wants the events of this stream
     * @return false if the worker has ended or is ending: the session needs another worker
     */
    synchronized boolean join(WebSocketSession session) {
        if (ended) {
            return false;
        }
        websocketSessions.add(session);
        return true;
    }

    /**
     * @param connection a connection that wants the events of this stream
     * @return false if the worker has ended or is ending: the connection needs another worker
     */
    synchronized boolean join(ServerSentEventConnection connection) {
        if (ended) {
            return false;
        }
        sseSessions.add(connection);
        return true;
    }

    /**
     * The worker itself found that it has no sessions, at an event or at an error of the stream, and ends. Seeing
     * that there are none and refusing the next ones is one step: a session that joined between the two would be
     * closed with the worker, right after it was accepted.
     *
     * @return true if the worker has no sessions: it has ended, and takes none from now on
     */
    synchronized boolean endsWithNoSessions() {
        if (!websocketSessions.isEmpty() || !sseSessions.isEmpty()) {
            return false;
        }
        if (!ended) {
            ended = true;
            ChangeStreamWorkers.getInstance().remove(this);
        }
        return true;
    }

    /** Ends the worker if it has no session left. */
    synchronized void terminateIfIdle() {
        if (!ended && websocketSessions.isEmpty() && sseSessions.isEmpty()) {
            // from here no session can join, and the next one finds no worker and starts its own
            ended = true;
            ChangeStreamWorkers.getInstance().remove(this);
            if (handlingVirtualThread != null) {
                LOGGER.debug("Terminating worker {}, its last session closed", handlingVirtualThread.getName());
                handlingVirtualThread.interrupt();
            }
        }
    }

    /**
     * Removes the worker from the registry, closes all sessions, and interrupts
     * the handling virtual thread. Called on graceful shutdown or when the stream
     * definition is invalidated.
     */
    void close() {
        synchronized (this) {
            ended = true;
            ChangeStreamWorkers.getInstance().remove(this);
        }
        closeAllWebSocketSessions();
        closeAllSseSessions();

        if (this.handlingVirtualThread != null && !this.handlingVirtualThread.isInterrupted()) {
            this.handlingVirtualThread.interrupt();
        }
    }

    void closeAllWebSocketSessions() {
        new HashSet<>(websocketSessions)
                .forEach(wsk -> {
                    try {
                        wsk.close();
                        websocketSessions.remove(wsk);
                    } catch (IOException ioe) {
                        LOGGER.warn("Error closing WebSocket session {}", wsk, ioe);
                    }
                });
    }

    void closeAllSseSessions() {
        new HashSet<>(sseSessions)
                .forEach(conn -> {
                    conn.shutdown();
                    sseSessions.remove(conn);
                });
    }

    private static class NoMoreSessionsException extends Exception {
    }

    private ChangeStreamIterable<Document> startChangeStream() {
        try {
            var cs = RHMongoClients.mclient()
                    .getDatabase(dbName)
                    .getCollection(collName)
                    .watch(resolvedStages)
                    .fullDocument(FullDocument.UPDATE_LOOKUP);

            var from = resumeFrom;
            if (from != null) {
                cs = cs.startAfter(from);
                LOGGER.debug("Change Stream Worker {} resuming from token {}", key, from);
            }

            return cs;
        } catch (Throwable e) {
            LOGGER.warn("Error trying to start the stream: {}", e.getMessage(), e);
            throw e;
        }
    }

    private BsonDocument getDocument(ChangeStreamDocument<?> notification) {
        var doc = new BsonDocument();

        if (notification == null) {
            return doc;
        }

        if (notification.getFullDocument() != null) {
            try {
                doc.put("fullDocument", BsonUtils.documentToBson((Document) notification.getFullDocument()));
            } catch (ClassCastException cce) {
                LOGGER.warn("change event fullDocument is not json {}", notification.getFullDocument());
                doc.put("fullDocument", BsonNull.VALUE);
            }
        }

        if (notification.getDocumentKey() != null) {
            doc.put("documentKey", notification.getDocumentKey());
        }

        if (notification.getUpdateDescription() != null) {
            var updateDescription = new BsonDocument();

            var updatedFields = notification.getUpdateDescription().getUpdatedFields();

            if (updatedFields != null) {
                updateDescription.put("updatedFields", updatedFields);
            } else {
                updateDescription.put("updatedFields", BsonNull.VALUE);
            }

            var removedFields = notification.getUpdateDescription().getRemovedFields();

            if (removedFields == null) {
                updateDescription.put("updatedFields", new BsonArray());
            } else {
                var _removedFields = new BsonArray();
                removedFields.forEach(rf -> _removedFields.add(new BsonString(rf)));
                updateDescription.put("removedFields", _removedFields);
            }

            doc.put("updateDescription", updateDescription);
        }

        if (notification.getOperationType() != null) {
            doc.put("operationType", new BsonString(notification.getOperationType().getValue()));
        }

        return doc;
    }
}
