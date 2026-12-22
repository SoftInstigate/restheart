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
package org.restheart.exchange;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.restheart.http.HttpExchange;
import org.restheart.http.WebSocketConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.undertow.websockets.core.AbstractReceiveListener;
import io.undertow.websockets.core.WebSocketCallback;
import io.undertow.websockets.core.WebSocketChannel;
import io.undertow.websockets.core.WebSockets;

/** A WebSocket of Undertow. */
final class UndertowWebSocketConnection implements WebSocketConnection {
    private static final Logger LOGGER = LoggerFactory.getLogger(UndertowWebSocketConnection.class);

    private final HttpExchange exchange;
    private final WebSocketChannel channel;

    private UndertowWebSocketConnection(final HttpExchange exchange, final WebSocketChannel channel) {
        this.exchange = exchange;
        this.channel = channel;
    }

    static void open(final HttpExchange exchange, final WebSocketChannel channel, final Consumer<WebSocketConnection> onConnect) {
        channel.getReceiveSetter().set(new ClientFramesListener());
        onConnect.accept(new UndertowWebSocketConnection(exchange, channel));
        channel.resumeReceives(); // required to get the close messages and the pings of the client
    }

    @Override
    public HttpExchange exchange() {
        return exchange;
    }

    @Override
    public void send(final String text) {
        WebSockets.sendText(text, channel, new WebSocketCallback<Void>() {
            @Override
            public void complete(final WebSocketChannel channel, final Void context) {
            }

            @Override
            public void onError(final WebSocketChannel channel, final Void context, final Throwable error) {
                LOGGER.debug("Cannot send on a WebSocket, closing it", error);
                close();
            }
        });
    }

    @Override
    public void keepAlive(final Duration interval) {
        final var pings = channel.getIoThread().executeAtInterval(() -> {
            if (channel.isOpen()) {
                WebSockets.sendPing(ByteBuffer.allocate(0), channel, null);
            }
        }, interval.toMillis(), TimeUnit.MILLISECONDS);

        onClose(pings::remove);
    }

    @Override
    public void onClose(final Runnable action) {
        final var done = new AtomicBoolean();
        final Runnable once = () -> {
            if (done.compareAndSet(false, true)) {
                action.run();
            }
        };

        channel.addCloseTask(c -> once.run());
        // Undertow never runs a task added after the close
        if (!channel.isOpen()) {
            once.run();
        }
    }

    @Override
    public boolean isOpen() {
        return channel.isOpen();
    }

    @Override
    public void close() {
        try (channel) {
            channel.sendClose();
        } catch (final IOException e) {
            LOGGER.trace("The WebSocket was already closed", e);
        }
    }

    /** Reads and discards what the client sends, without keeping more than a small message in memory. */
    private static class ClientFramesListener extends AbstractReceiveListener {
        private static final long MAX_IGNORED_MESSAGE_BYTES = 4 * 1024;

        @Override
        protected long getMaxTextBufferSize() {
            return MAX_IGNORED_MESSAGE_BYTES;
        }

        @Override
        protected long getMaxBinaryBufferSize() {
            return MAX_IGNORED_MESSAGE_BYTES;
        }
    }
}
