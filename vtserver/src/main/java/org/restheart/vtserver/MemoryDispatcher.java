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

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import org.restheart.http.Headers;
import org.restheart.http.HttpExchange;
import org.restheart.http.SimpleHeaders;
import org.restheart.utils.InProcessDispatcher;
import org.restheart.utils.ThreadsUtils;

/** Requests of RESTHeart to itself: they run the same pipeline, on a virtual thread, with no bytes of HTTP. */
final class MemoryDispatcher extends InProcessDispatcher {
    private final VtServer server;

    MemoryDispatcher(final VtServer server) {
        this.server = server;
    }

    @Override
    public Response dispatch(final String method, final String target, final Headers headers, final byte[] body, final Consumer<HttpExchange> onExchange)
            throws IOException, TimeoutException {
        final var copy = new SimpleHeaders();
        headers.forEach(copy::add);
        if (!copy.contains("Host")) {
            copy.set("Host", "localhost");
        }
        copy.remove("Connection");
        copy.remove("Transfer-Encoding");
        copy.remove("Expect");
        copy.remove("Upgrade");
        if (body == null || body.length == 0) {
            copy.remove("Content-Length");
        } else {
            copy.set("Content-Length", body.length);
        }

        final MemoryExchange exchange;
        try {
            exchange = new MemoryExchange(server.settings(), method, target, copy, body);
        } catch (final IllegalArgumentException e) {
            return new Response(400, new SimpleHeaders(), new byte[0]);
        }
        exchange.attachments().put(IN_PROCESS, Boolean.TRUE);
        if (onExchange != null) {
            onExchange.accept(exchange);
        }

        // on its own thread, so that the caller can stop waiting
        final var task = new FutureTask<Void>(() -> {
            server.handle(exchange);
            return null;
        });
        ThreadsUtils.virtualThreadsExecutor().execute(task);
        server.mayWait();
        try {
            task.get(timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while waiting for the in-process response", e);
        } catch (final ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        }
        return new Response(exchange.status(), exchange.responseHeaders(), exchange.response());
    }
}
