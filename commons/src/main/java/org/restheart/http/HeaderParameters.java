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

import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/** The parameters that follow the value of a header, such as the boundary of a multipart content type. */
public final class HeaderParameters {
    private HeaderParameters() {
    }

    /**
     * @param header the value of the header, such as {@code form-data; name="a"}, or null
     * @param name   the name of the parameter, in any case
     * @return the first value of the parameter, without its quotes, or null
     */
    public static String get(final String header, final String name) {
        if (header == null) {
            return null;
        }

        int i = header.indexOf(';');

        while (i >= 0 && i < header.length()) {
            i++;
            final int start = i;

            while (i < header.length() && header.charAt(i) != '=' && header.charAt(i) != ';') {
                i++;
            }

            if (i == header.length() || header.charAt(i) == ';') {
                continue; // no value
            }

            final var key = header.substring(start, i).strip();
            i++;

            while (i < header.length() && header.charAt(i) == ' ') {
                i++;
            }

            final String value;

            if (i < header.length() && header.charAt(i) == '"') {
                final int open = ++i;
                while (i < header.length() && (header.charAt(i) != '"' || header.charAt(i - 1) == '\\')) {
                    i++;
                }
                value = header.substring(open, i).replace("\\\"", "\"");
                i = header.indexOf(';', i);
            } else {
                final int end = header.indexOf(';', i);
                value = header.substring(i, end < 0 ? header.length() : end).strip();
                i = end;
            }

            if (key.equalsIgnoreCase(name)) {
                return value;
            }
        }

        return null;
    }

    /**
     * The name of a file, which a client can also send encoded with its charset:
     * {@code filename*=UTF-8''na%C3%AFve.txt} (RFC 5987). The encoded form wins.
     *
     * @param header the value of a {@code Content-Disposition} header, or null
     * @return the name of the file, or null
     */
    static String fileName(final String header) {
        final var encoded = get(header, "filename*");

        if (encoded != null) {
            final int charsetEnd = encoded.indexOf('\'');
            final int languageEnd = encoded.indexOf('\'', charsetEnd + 1);

            if (charsetEnd > 0 && languageEnd > 0) {
                try {
                    return URLDecoder.decode(encoded.substring(languageEnd + 1).replace("+", "%2B"),
                            Charset.forName(encoded.substring(0, charsetEnd), StandardCharsets.UTF_8));
                } catch (IllegalArgumentException e) {
                    return get(header, "filename"); // not encoded as it says
                }
            }
        }

        return get(header, "filename");
    }
}
