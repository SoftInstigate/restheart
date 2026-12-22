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
 * An open WebSocket on which the server sends, see {@link HttpExchange#acceptWebSocket}. What the
 * client sends is read and discarded, but for the pings, which are answered, and the close; a message
 * of more than 4 KB closes the connection. The methods can be called from any thread and do not wait
 * for the client.
 */
public interface WebSocketConnection extends AutoCloseable {
    /** @return the request that opened the WebSocket: its parameters, its headers, its attachments */
    HttpExchange exchange();

    /** @param text a text message; if it cannot be sent, the connection is closed */
    void send(String text);

    /**
     * Sends a ping at a regular interval, so that a proxy does not close an idle connection and a
     * client that disappeared is noticed.
     *
     * @param interval how often
     */
    void keepAlive(Duration interval);

    /**
     * @param action what to run once the connection is closed, by either side; at once, if it is
     *               closed already
     */
    void onClose(Runnable action);

    /** @return whether messages can still be sent */
    boolean isOpen();

    /** Sends the close message and closes the connection. */
    @Override
    void close();
}
