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
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;

import org.restheart.handlers.PipelinedHandler;
import org.restheart.http.HttpExchange;

/** The files of a directory. */
final class StaticFiles extends PipelinedHandler {
    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("html", "text/html"), Map.entry("htm", "text/html"), Map.entry("css", "text/css"), Map.entry("txt", "text/plain"),
            Map.entry("csv", "text/csv"), Map.entry("md", "text/markdown"), Map.entry("js", "application/javascript"), Map.entry("mjs", "application/javascript"),
            Map.entry("json", "application/json"), Map.entry("map", "application/json"), Map.entry("xml", "application/xml"), Map.entry("wasm", "application/wasm"),
            Map.entry("pdf", "application/pdf"), Map.entry("zip", "application/zip"), Map.entry("svg", "image/svg+xml"), Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"), Map.entry("gif", "image/gif"), Map.entry("webp", "image/webp"),
            Map.entry("avif", "image/avif"), Map.entry("ico", "image/x-icon"), Map.entry("woff", "font/woff"), Map.entry("woff2", "font/woff2"),
            Map.entry("ttf", "font/ttf"), Map.entry("otf", "font/otf"), Map.entry("mp4", "video/mp4"), Map.entry("webm", "video/webm"), Map.entry("mp3", "audio/mpeg"));

    private final Path directory;
    private final String welcomeFile;

    StaticFiles(final Path directory, final String welcomeFile) {
        this.directory = directory.toAbsolutePath().normalize();
        this.welcomeFile = welcomeFile;
    }

    @Override
    public void handleRequest(final HttpExchange exchange) throws Exception {
        final boolean head = "HEAD".equals(exchange.method());
        if (!head && !"GET".equals(exchange.method())) {
            end(exchange, 405);
            return;
        }

        var file = resolve(exchange.relativePath());
        if (file != null && Files.isDirectory(file)) {
            if (!exchange.path().endsWith("/")) {
                exchange.responseHeaders().set("Location", exchange.uri() + "/" + (exchange.queryString().isEmpty() ? "" : "?" + exchange.queryString()));
                end(exchange, 302);
                return;
            }
            file = file.resolve(welcomeFile);
            if (!Files.isRegularFile(file)) {
                end(exchange, 403);
                return;
            }
        }
        if (file == null || !Files.isRegularFile(file)) {
            end(exchange, 404);
            return;
        }

        final long size = Files.size(file);
        final var modified = Files.getLastModifiedTime(file).toInstant().truncatedTo(ChronoUnit.SECONDS);
        final var headers = exchange.responseHeaders();
        headers.set("Last-Modified", DateTimeFormatter.RFC_1123_DATE_TIME.format(modified.atOffset(ZoneOffset.UTC)));
        headers.set("Accept-Ranges", "bytes");
        final var since = date(exchange.requestHeaders().first("If-Modified-Since"));
        if (since != null && !modified.isAfter(since)) {
            end(exchange, 304);
            return;
        }

        final var name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        headers.set("Content-Type", TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1), "application/octet-stream"));

        final var range = exchange.requestHeaders().contains("If-Range") ? null : range(exchange.requestHeaders().first("Range"), size);
        long from = 0;
        long length = size;
        if (range != null) {
            if (range[0] > range[1]) {
                headers.set("Content-Range", "bytes */" + size);
                end(exchange, 416);
                return;
            }
            from = range[0];
            length = range[1] - range[0] + 1;
            exchange.status(206);
            headers.set("Content-Range", "bytes " + range[0] + "-" + range[1] + "/" + size);
        }
        headers.set("Content-Length", length);
        if (head || length == 0) {
            exchange.end();
            return;
        }
        try (var in = FileChannel.open(file); var out = exchange.responseStream()) {
            in.position(from);
            final var bytes = Channels.newInputStream(in);
            final var buffer = new byte[64 * 1024];
            while (length > 0) {
                final int n = bytes.read(buffer, 0, (int) Math.min(buffer.length, length));
                if (n < 0) {
                    throw new IOException("The file has become shorter: " + file);
                }
                out.write(buffer, 0, n);
                length -= n;
            }
        }
    }

    private static void end(final HttpExchange exchange, final int status) {
        exchange.status(status);
        exchange.end();
    }

    /** @return the file, or null if it does not exist or is outside of the directory, also through a link */
    private Path resolve(final String path) {
        try {
            final var file = directory.resolve(path.replaceFirst("^/+", "")).normalize();
            return file.startsWith(directory) && Files.exists(file) && file.toRealPath().startsWith(directory.toRealPath()) ? file : null;
        } catch (final InvalidPathException | IOException e) {
            return null;
        }
    }

    private static Instant date(final String value) {
        try {
            return value == null ? null : Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(value));
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    /** @return the first and the last byte, in the wrong order if the range is not satisfiable; null to send the whole file */
    private static long[] range(final String value, final long size) {
        if (value == null || !value.startsWith("bytes=") || value.indexOf(',') >= 0) {
            return null;
        }
        final var range = value.substring(6).strip();
        final int dash = range.indexOf('-');
        try {
            if (dash == 0) {
                final long last = Long.parseLong(range.substring(1));
                return last == 0 ? new long[] {1, 0} : new long[] {Math.max(0, size - last), size - 1};
            }
            final long from = Long.parseLong(range.substring(0, dash));
            final long to = dash == range.length() - 1 ? size - 1 : Math.min(size - 1, Long.parseLong(range.substring(dash + 1)));
            return new long[] {from, to};
        } catch (final RuntimeException e) {
            return null;
        }
    }
}
