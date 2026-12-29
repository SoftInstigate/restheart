/*-
 * ========================LICENSE_START=================================
 * restheart-core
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
package org.restheart.test.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.Base64;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import kong.unirest.Unirest;

/**
 * A client that connects to a change stream right after the last client of that stream was cut off gets the
 * events, time after time.
 *
 * <p>The worker of a stream ends when its last session closes, and a session that arrived in that moment was
 * left without events. That happens in a window of a few milliseconds, which this test does not hit every
 * time: the rule itself is tested in {@code ChangeStreamWorkerEndTest}, and this one checks the whole path.</p>
 */
public class ChangeStreamReconnectIT extends AbstactIT {
    private static final String DB = "test-change-stream-reconnect";
    private static final String COLL = "coll";
    private static final String AUTH = "Basic " + Base64.getEncoder().encodeToString("admin:secret".getBytes());
    private static final int ROUNDS = 20;

    private static String base() {
        return HTTP_HOST.toURI() + "/" + DB + "/" + COLL;
    }

    /** A WebSocket on the stream, with the events it receives. */
    private static final class Session implements WebSocket.Listener {
        private final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
        private final StringBuilder text = new StringBuilder();
        private final WebSocket socket;

        Session(final HttpClient client) throws Exception {
            socket = client.newWebSocketBuilder().header("Authorization", AUTH)
                    .buildAsync(URI.create(base().replace("http://", "ws://") + "/_streams/all"), this).get(10, TimeUnit.SECONDS);
        }

        @Override
        public CompletionStage<?> onText(final WebSocket webSocket, final CharSequence data, final boolean last) {
            text.append(data);
            if (last) {
                events.add(text.toString());
                text.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        /** Leaves as a client that loses its network does: the connection is cut, with no goodbye. */
        void drop() {
            socket.abort();
        }
    }

    private static int insert(final int n) {
        return Unirest.post(base()).header("Authorization", AUTH).header("Content-Type", "application/json").body("{\"n\": " + n + "}").asString().getStatus();
    }

    @Test
    public void theSessionThatArrivesWhenTheLastOneLeaves_getsTheEvents() throws Exception {
        assertTrue(Unirest.put(HTTP_HOST.toURI() + "/" + DB).header("Authorization", AUTH).asString().getStatus() < 300);
        assertTrue(Unirest.put(base()).header("Authorization", AUTH).header("Content-Type", "application/json")
                .body("{\"streams\": [{\"uri\": \"all\", \"stages\": []}]}").asString().getStatus() < 300);

        try (var client = HttpClient.newHttpClient()) {
            var previous = new Session(client);
            for (int round = 0; round < ROUNDS; round++) {
                // the only session of the stream is cut off, and another arrives in the same moment
                previous.drop();
                final var session = new Session(client);

                // the change stream of a new worker needs a moment to be open on MongoDB
                Thread.sleep(300);
                assertEquals(201, insert(round));

                final var event = session.events.poll(10, TimeUnit.SECONDS);
                assertTrue(event != null, "round " + round + ": the session that took the place of the last one received nothing");
                assertTrue(event.contains("\"n\": " + round) || event.contains("\"n\":" + round), "round " + round + ": " + event);
                previous = session;
            }
            previous.drop();
        }
    }
}
