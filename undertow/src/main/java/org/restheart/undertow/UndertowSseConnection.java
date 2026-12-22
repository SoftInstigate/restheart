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
package org.restheart.undertow;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import org.restheart.http.HttpExchange;
import org.restheart.http.SseConnection;
import org.xnio.IoUtils;

import io.undertow.server.handlers.sse.ServerSentEventConnection;

/** The events sent by Undertow. */
final class UndertowSseConnection implements SseConnection {
    private final HttpExchange exchange;
    private final ServerSentEventConnection connection;

    UndertowSseConnection(final HttpExchange exchange, final ServerSentEventConnection connection) {
        this.exchange = exchange;
        this.connection = connection;
    }

    @Override
    public HttpExchange exchange() {
        return exchange;
    }

    @Override
    public void send(final String data, final String event, final String id) {
        connection.send(data, event, id, null);
    }

    @Override
    public void keepAlive(final Duration interval) {
        connection.setKeepAliveTime(interval.toMillis());
    }

    @Override
    public void onClose(final Runnable action) {
        final var done = new AtomicBoolean();
        final Runnable once = () -> {
            if (done.compareAndSet(false, true)) {
                action.run();
            }
        };

        connection.addCloseTask(c -> once.run());
        // Undertow never runs a task added after the close
        if (!connection.isOpen()) {
            once.run();
        }
    }

    @Override
    public boolean isOpen() {
        return connection.isOpen();
    }

    @Override
    public void shutdown() {
        connection.shutdown();
    }

    @Override
    public void close() {
        IoUtils.safeClose(connection);
    }
}
