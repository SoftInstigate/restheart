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
        this(dir, options, null, null, handler);
    }

    /**
     * @param keystore a keystore with the certificate of the server, to listen with TLS on a second port; null for none
     * @param password the password of the keystore and of the certificate
     */
    TestServer(final Path dir, final String options, final Path keystore, final String password, final Handler handler) throws Exception {
        final var https = keystore == null
                ? "  enabled: false"
                : """
                    enabled: true
                    host: 127.0.0.1
                    port: 0
                    keystore-path: %s
                    keystore-password: %s
                    certificate-password: %s\
                  """.formatted(keystore, password, password);
        final var file = Files.writeString(dir.resolve("conf.yml"), """
                http-listener:
                  enabled: true
                  host: 127.0.0.1
                  port: 0
                https-listener:
                %s
                core:
                  workers-scheduler-parallelism: 2
                %s
                """.formatted(https, options));
        server.start(new PipelinedHandler() {
            @Override
            public void handleRequest(final HttpExchange exchange) throws Exception {
                handler.handle(exchange);
            }
        }, Configuration.Builder.build(file, null, true, true));
    }

    /** @return the port of the listener with TLS, which is the first one the server opens */
    int tlsPort() {
        return server.ports().getFirst();
    }

    int port() {
        // the listener without TLS is the last one the server opens
        return server.ports().getLast();
    }

    @Override
    public void close() throws IOException {
        server.stop();
    }
}
