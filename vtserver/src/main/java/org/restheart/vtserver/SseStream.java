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
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import org.restheart.http.HttpExchange;
import org.restheart.http.SseConnection;

/** Server-Sent Events: a response that stays open, written an event at a time. */
final class SseStream extends LongLived implements SseConnection {
    private static final byte[] PING = ":\n".getBytes(StandardCharsets.US_ASCII);

    private final OutputStream out;

    SseStream(final HttpExchange exchange, final OutputStream out, final Runnable closer) {
        super(exchange, closer);
        this.out = out;
    }

    @Override
    public void send(final String data, final String event, final String id) {
        final var text = new StringBuilder((data == null ? 0 : data.length()) + 64);
        if (id != null) {
            text.append("id:").append(id).append('\n');
        }
        if (event != null) {
            text.append("event:").append(event).append('\n');
        }
        if (data != null) {
            // an event of more lines has a field for each of them
            text.append("data:").append(data.indexOf('\n') < 0 ? data : data.replace("\n", "\ndata:")).append('\n');
        }
        final var bytes = text.append('\n').toString().getBytes(StandardCharsets.UTF_8);
        write(() -> {
            out.write(bytes);
            out.flush();
        });
    }

    /** The client knows the stream is open before the first event. */
    void open() {
        write(out::flush);
    }

    @Override
    void ping() throws IOException {
        out.write(PING);
        out.flush();
    }

    /** What was sent has left already: there is nothing to wait for. */
    @Override
    public void shutdown() {
        close();
    }

    @Override
    public void close() {
        write(out::close);
        closed();
    }
}
