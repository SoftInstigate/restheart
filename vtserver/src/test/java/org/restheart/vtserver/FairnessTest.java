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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * With all its cores busy, the server answers every connection in turn. It is easy to lose this: with other
 * settings of the virtual threads some connections wait for seconds, while the others are served at full speed.
 */
public class FairnessTest {
    private static final int CONNECTIONS = 64;
    private static final long WARM_UP = 2;
    private static final long SECONDS = 4;
    private static final byte[] REQUEST = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

    @Test
    public void noConnectionIsLeftWaiting(@TempDir final Path dir) throws Exception {
        final var server = new TestServer(dir, "", exchange -> {
            final long end = System.nanoTime() + 50_000; // the work of a service
            while (System.nanoTime() < end) {
                Thread.onSpinWait();
            }
            exchange.end();
        });

        final long worst;
        try (var clients = Executors.newFixedThreadPool(CONNECTIONS)) {
            final int port = server.port();
            final List<Callable<Long>> all = new ArrayList<>();
            for (int i = 0; i < CONNECTIONS; i++) {
                all.add(() -> longestWait(port));
            }
            long max = 0;
            for (final var wait : clients.invokeAll(all, WARM_UP + SECONDS + 20, TimeUnit.SECONDS)) {
                max = Math.max(max, wait.get());
            }
            worst = max;
        } finally {
            server.close();
        }
        // 64 requests of 50 microseconds on 2 threads: a turn takes about 2 milliseconds
        System.out.println("longest wait: " + worst + " ms");
        assertTrue(worst < 500, "a connection waited " + worst + " ms for its response");
    }

    private static long longestWait(final int port) throws IOException {
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(20_000);
            final var in = new DataInputStream(socket.getInputStream());
            final var first = new byte[response(in, socket)];
            final var response = new byte[first.length];
            final long warm = System.nanoTime() + TimeUnit.SECONDS.toNanos(WARM_UP);
            final long end = warm + TimeUnit.SECONDS.toNanos(SECONDS);
            long max = 0;
            while (System.nanoTime() < end) {
                final long from = System.nanoTime();
                socket.getOutputStream().write(REQUEST);
                in.readFully(response);
                if (from > warm) {
                    max = Math.max(max, System.nanoTime() - from);
                }
                assertTrue(new String(response, StandardCharsets.US_ASCII).startsWith("HTTP/1.1 200"), "not a response: " + Arrays.toString(response));
            }
            return TimeUnit.NANOSECONDS.toMillis(max);
        }
    }

    /** Sends the first request. @return how long the response is: they are all the same */
    private static int response(final DataInputStream in, final Socket socket) throws IOException {
        socket.getOutputStream().write(REQUEST);
        int length = 0;
        for (int end = 0; end != 0x0d0a0d0a; length++) {
            end = end << 8 | in.readUnsignedByte();
        }
        return length;
    }
}
