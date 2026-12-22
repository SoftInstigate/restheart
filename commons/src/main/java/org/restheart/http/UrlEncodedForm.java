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
package org.restheart.http;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The fields of an {@code application/x-www-form-urlencoded} body.
 *
 * <p>It reads a body as Undertow's {@code FormEncodedDataParser} does: a field with no {@code =} has
 * an empty value, a name or a value that cannot be decoded drops its field, and the charset is
 * the one of the {@code Content-Type}, ISO-8859-1 when it names none.</p>
 */
public final class UrlEncodedForm {
    /** The content type of these bodies */
    public static final String CONTENT_TYPE = "application/x-www-form-urlencoded";

    /** How many fields a body may have, as in Undertow's {@code MAX_PARAMETERS} */
    public static final int MAX_FIELDS = 1000;

    /** Where a handler that consumed the body leaves its form, in {@link HttpExchange#attachments()} */
    public static final String ATTACHMENT = "restheart.url-encoded-form";

    private final Map<String, List<String>> fields;

    private UrlEncodedForm(final Map<String, List<String>> fields) {
        this.fields = fields;
    }

    /**
     * @param body the body of the request
     * @param contentType its {@code Content-Type}, which may name the charset; may be null
     * @return the form
     * @throws IllegalArgumentException if the body has more than {@link #MAX_FIELDS} fields, or the
     *         charset is not known
     */
    public static UrlEncodedForm parse(final byte[] body, final String contentType) {
        return parse(body, contentType, StandardCharsets.ISO_8859_1);
    }

    /**
     * @param body           the body of the request
     * @param contentType    its content type, which can name a charset, or null
     * @param defaultCharset the charset when the content type names none
     * @return the form
     * @throws IllegalArgumentException if the charset is unknown or there are too many fields
     */
    public static UrlEncodedForm parse(final byte[] body, final String contentType, final Charset defaultCharset) {
        final var charset = charset(contentType, defaultCharset);
        final var fields = new LinkedHashMap<String, List<String>>();
        int count = 0;
        int start = 0;

        for (int i = 0; i <= body.length; i++) {
            if (i < body.length && body[i] != '&') {
                continue;
            }

            // the last field, when the body is over, exists only if there is something in it
            if (i < body.length || i > start) {
                int eq = start;
                while (eq < i && body[eq] != '=') {
                    eq++;
                }

                final var name = decode(body, start, eq, charset);
                final var value = eq < i ? decode(body, eq + 1, i, charset) : "";

                if (name != null && value != null) {
                    if (++count > MAX_FIELDS) {
                        throw new IllegalArgumentException("the form has more than " + MAX_FIELDS + " fields");
                    }

                    fields.computeIfAbsent(name, k -> new ArrayList<>(1)).add(value);
                }
            }

            start = i + 1;
        }

        return new UrlEncodedForm(fields);
    }

    /**
     * @param name the name of a field
     * @return its first value, or null if the form does not have it
     */
    public String first(final String name) {
        final var values = fields.get(name);
        return values == null ? null : values.getFirst();
    }

    /** @return the fields with their values, in the order of the body */
    public Map<String, List<String>> fields() {
        return Collections.unmodifiableMap(fields);
    }

    private static Charset charset(final String contentType, final Charset defaultCharset) {
        if (contentType != null) {
            for (var param : contentType.split(";")) {
                final int eq = param.indexOf('=');

                if (eq > 0 && param.substring(0, eq).strip().equalsIgnoreCase("charset")) {
                    final var name = param.substring(eq + 1).strip().replace("\"", "");

                    try {
                        return Charset.forName(name);
                    } catch (IllegalCharsetNameException | UnsupportedCharsetException e) {
                        throw new IllegalArgumentException("unknown charset in the content type of the form: " + name, e);
                    }
                }
            }
        }

        return defaultCharset;
    }

    /** @return the decoded text, or null if a percent escape is not valid */
    private static String decode(final byte[] body, final int from, final int to, final Charset charset) {
        final var out = new ByteArrayOutputStream(to - from);

        for (int i = from; i < to; i++) {
            final byte b = body[i];

            if (b == '+') {
                out.write(' ');
            } else if (b == '%') {
                final int hi = i + 2 < to ? Character.digit(body[i + 1], 16) : -1;
                final int lo = i + 2 < to ? Character.digit(body[i + 2], 16) : -1;

                if (hi < 0 || lo < 0) {
                    return null;
                }

                out.write(hi << 4 | lo);
                i += 2;
            } else {
                out.write(b);
            }
        }

        return out.toString(charset);
    }
}
