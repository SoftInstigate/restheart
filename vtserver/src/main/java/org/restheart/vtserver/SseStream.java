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

    /**
     * @return the text with a space for each line break: in the id or in the name of an event a line break would
     *         start another field, or another event, that who chose the text would have written
     */
    static String oneLine(final String text) {
        return text.indexOf('\n') < 0 && text.indexOf('\r') < 0 ? text : text.replace('\r', ' ').replace('\n', ' ');
    }

    /** @return the event as it goes on the stream, with the empty line that ends it */
    static String text(final String data, final String event, final String id) {
        final var text = new StringBuilder((data == null ? 0 : data.length()) + 64);
        if (id != null) {
            text.append("id:").append(oneLine(id)).append('\n');
        }
        if (event != null) {
            text.append("event:").append(oneLine(event)).append('\n');
        }
        if (data != null) {
            // an event of more lines has a field for each of them; a line ends with \n, \r\n or \r
            final var lines = data.indexOf('\r') < 0 ? data : data.replace("\r\n", "\n").replace('\r', '\n');
            text.append("data:").append(lines.indexOf('\n') < 0 ? lines : lines.replace("\n", "\ndata:")).append('\n');
        }
        return text.append('\n').toString();
    }

    @Override
    public void send(final String data, final String event, final String id) {
        final var bytes = text(data, event, id).getBytes(StandardCharsets.UTF_8);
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
