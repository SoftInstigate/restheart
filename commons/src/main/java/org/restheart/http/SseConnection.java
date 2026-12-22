/*-
 * ========================LICENSE_START=================================
 * restheart-commons
 * %%
 * Copyright (C) 2019 - 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.http;

import java.time.Duration;

/**
 * An open stream of Server-Sent Events, see {@link HttpExchange#acceptSse}. Its methods can be called
 * from any thread and do not wait for the client: the events are queued and sent in order.
 */
public interface SseConnection extends AutoCloseable {
    /** @return the request that opened the stream: its parameters, its headers, its attachments */
    HttpExchange exchange();

    /** @param data the data of an event with neither type nor id */
    default void send(final String data) {
        send(data, null, null);
    }

    /**
     * @param data  the data, on as many lines as needed
     * @param event the type of the event, or null
     * @param id    the id the client sends back in {@code Last-Event-ID} when it reconnects, or null
     */
    void send(String data, String event, String id);

    /**
     * Sends a comment when nothing else was sent for a while, so that a proxy does not close an idle
     * connection and a client that disappeared is noticed.
     *
     * @param interval how often
     */
    void keepAlive(Duration interval);

    /**
     * @param action what to run once the connection is closed, by either side; at once, if it is
     *               closed already
     */
    void onClose(Runnable action);

    /** @return whether events can still be sent */
    boolean isOpen();

    /** Closes the connection after the events already queued are sent. */
    void shutdown();

    /** Closes the connection now. */
    @Override
    void close();
}
