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
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import org.restheart.http.Headers;

/** The compression of a response. */
enum Encoding {
    GZIP("gzip") {
        @Override
        OutputStream wrap(final OutputStream out) throws IOException {
            return new GZIPOutputStream(out, 8192, true);
        }
    },
    DEFLATE("deflate") {
        @Override
        OutputStream wrap(final OutputStream out) {
            // raw deflate, as Undertow sends it and every client reads it
            final var deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
            return new DeflaterOutputStream(out, deflater, 8192, true) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        deflater.end();
                    }
                }
            };
        }
    },
    /** the body as it is, and Content-Encoding says so: for a client that asks for it by name, as on Undertow */
    IDENTITY("identity") {
        @Override
        OutputStream wrap(final OutputStream out) {
            return out;
        }
    };

    final String token;

    Encoding(final String token) {
        this.token = token;
    }

    abstract OutputStream wrap(OutputStream out) throws IOException;

    /** @return the encoding the client prefers, gzip when it has no preference, or null if it accepts none */
    static Encoding negotiate(final Headers headers) {
        final var accept = headers.all("Accept-Encoding");
        if (accept == null) {
            return null;
        }
        double gzip = -1;
        double deflate = -1;
        double any = -1;
        double identity = -1;
        for (final var line : accept) {
            for (final var item : line.split(",")) {
                final var parts = item.split(";");
                double q = 1;
                for (int i = 1; i < parts.length; i++) {
                    final var p = parts[i].strip();
                    if (p.startsWith("q=")) {
                        try {
                            q = Double.parseDouble(p.substring(2));
                        } catch (final NumberFormatException e) {
                            q = 0;
                        }
                    }
                }
                switch (parts[0].strip().toLowerCase(java.util.Locale.ROOT)) {
                    case "gzip" -> gzip = q;
                    case "deflate" -> deflate = q;
                    case "identity" -> identity = q;
                    case "*" -> any = q;
                    default -> {
                    }
                }
            }
        }
        gzip = gzip < 0 ? any : gzip;
        deflate = deflate < 0 ? any : deflate;
        if (Math.max(gzip, deflate) <= 0 || identity > Math.max(gzip, deflate)) {
            return identity > 0 ? IDENTITY : null;
        }
        return gzip >= deflate ? GZIP : DEFLATE;
    }
}
