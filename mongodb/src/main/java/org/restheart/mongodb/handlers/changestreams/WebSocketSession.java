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

import java.util.Map;
import java.util.UUID;

import org.bson.BsonValue;
import org.restheart.http.WebSocketConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 *
 * @author Omar Trasatti {@literal <omar@softinstigate.com>}
 */

public class WebSocketSession {
    private static final Logger LOGGER = LoggerFactory.getLogger(WebSocketSession.class);

    private final String id = UUID.randomUUID().toString();
    private final WebSocketConnection connection;
    private final Map<String, BsonValue> boundVars;

    public WebSocketSession(WebSocketConnection connection, Map<String, BsonValue> boundVars) {
        this.connection = connection;
        this.boundVars = boundVars != null ? Map.copyOf(boundVars) : Map.of();
    }

    /** The session has joined a worker: when it closes, it leaves it. */
    void joined(ChangeStreamWorker worker) {
        connection.onClose(() -> {
            worker.websocketSessions().remove(this);
            worker.terminateIfIdle();
            LOGGER.debug("WebSocket session closed {}", id);
        });
    }

    /** @param message the text of a change event; if it cannot be sent, the session is closed */
    void send(String message) {
        connection.send(message);
    }

    public void close() {
        connection.close();
    }

    public String getId() {
        return this.id;
    }

    /** @return the variables bound for this session, which {@code notify_when} is evaluated on */
    public Map<String, BsonValue> getBoundVars() {
        return boundVars;
    }
}
