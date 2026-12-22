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
import java.nio.file.Files;
import java.nio.file.Path;

import org.restheart.configuration.Configuration;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.http.HttpExchange;

/** A vtServer with one handler, on a free port. */
final class TestServer implements AutoCloseable {
    interface Handler {
        void handle(HttpExchange exchange) throws Exception;
    }

    private final VtServer server = new VtServer();

    TestServer(final Path dir, final String options, final Handler handler) throws Exception {
        final var file = Files.writeString(dir.resolve("conf.yml"), """
                http-listener:
                  enabled: true
                  host: 127.0.0.1
                  port: 0
                https-listener:
                  enabled: false
                core:
                  workers-scheduler-parallelism: 2
                %s
                """.formatted(options));
        server.start(new PipelinedHandler() {
            @Override
            public void handleRequest(final HttpExchange exchange) throws Exception {
                handler.handle(exchange);
            }
        }, Configuration.Builder.build(file, null, true, true));
    }

    int port() {
        return server.ports().getFirst();
    }

    @Override
    public void close() throws IOException {
        server.stop();
    }
}
