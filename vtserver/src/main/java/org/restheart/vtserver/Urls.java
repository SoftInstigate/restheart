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

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/** The target of a request, decoded as Undertow does: the configurations and the ACLs count on it. */
final class Urls {
    private Urls() {
    }

    /**
     * Decodes a path. An encoded slash stays encoded: decoded, it would be a separator the client did not send.
     *
     * @throws IllegalArgumentException if a percent is not followed by two hexadecimal digits
     */
    static String decodePath(final String path, final Charset charset) {
        return path.indexOf('%') < 0 ? path : decode(path, charset, true);
    }

    static String decodeQuery(final String query, final Charset charset) {
        return query.indexOf('%') < 0 && query.indexOf('+') < 0 ? query : decode(query, charset, false);
    }

    private static String decode(final String s, final Charset charset, final boolean path) {
        final var out = new StringBuilder(s.length());
        final var bytes = new ByteArrayOutputStream();
        for (int i = 0; i < s.length();) {
            final char c = s.charAt(i);
            if (c != '%') {
                out.append(c == '+' && !path ? ' ' : c);
                i++;
                continue;
            }
            bytes.reset();
            while (i < s.length() && s.charAt(i) == '%') {
                final int high = i + 2 < s.length() ? hex(s.charAt(i + 1)) : -1;
                final int low = i + 2 < s.length() ? hex(s.charAt(i + 2)) : -1;
                final int b = high << 4 | low;
                if (high < 0 || low < 0) {
                    throw new IllegalArgumentException("Malformed percent encoding in " + s);
                }
                if (path && (b == '/' || b == '\\')) {
                    break;
                }
                bytes.write(b);
                i += 3;
            }
            if (bytes.size() > 0) {
                out.append(bytes.toString(charset));
            } else {
                out.append(s, i, i + 3);
                i += 3;
            }
        }
        return out.toString();
    }

    private static int hex(final char c) {
        return c > 'f' ? -1 : Character.digit(c, 16);
    }

    /** @throws IllegalArgumentException if they are more than {@code max} */
    static Map<String, Deque<String>> parameters(final String query, final Charset charset, final int max) {
        // alphabetical in Undertow, which uses a TreeMap: the order shows in the rebuilt query string
        final var ret = new java.util.TreeMap<String, Deque<String>>();
        int count = 0;
        for (int from = 0; from < query.length();) {
            int to = query.indexOf('&', from);
            if (to < 0) {
                to = query.length();
            }
            if (to > from) {
                if (++count > max) {
                    throw new IllegalArgumentException("More than " + max + " query parameters");
                }
                final int eq = query.indexOf('=', from);
                final boolean valued = eq >= 0 && eq < to;
                final var name = decodeQuery(query.substring(from, valued ? eq : to), charset);
                final var value = valued ? decodeQuery(query.substring(eq + 1, to), charset) : "";
                ret.computeIfAbsent(name, k -> new ArrayDeque<>(1)).add(value);
            }
            from = to + 1;
        }
        return ret;
    }

    /** @return true if the target has characters a URL must encode */
    static boolean hasUnescaped(final String target) {
        for (int i = 0; i < target.length(); i++) {
            final char c = target.charAt(i);
            if (c <= 32 || c >= 127 || "\"#<>\\^`{|}".indexOf(c) >= 0) {
                return true;
            }
        }
        return false;
    }

    static Map<String, String> cookies(final Iterable<String> headers, final int max) {
        final var ret = new LinkedHashMap<String, String>();
        if (headers != null) {
            for (final var header : headers) {
                for (final var part : header.split(";")) {
                    final int eq = part.indexOf('=');
                    if (eq > 0 && ret.size() < max) {
                        var value = part.substring(eq + 1).strip();
                        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                            value = value.substring(1, value.length() - 1);
                        }
                        ret.putIfAbsent(part.substring(0, eq).strip(), value);
                    }
                }
            }
        }
        return ret;
    }
}
