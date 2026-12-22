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
package org.restheart.configuration;

import java.util.HashMap;
import java.util.Map;

/**
 * The limits and timeouts of HTTP, which every {@link org.restheart.http.HttpServer} applies: the
 * section {@code http-options} of the configuration. A limit or a timeout of -1 means none.
 *
 * <p>The settings that make sense for one server only are in the section of its plugin, and this
 * API does not know them.</p>
 *
 * <p>Until version 9 these settings were in {@code connection-options}, with the names of Undertow.
 * In version 10 an old name still works: it wins over the new one, since the default configuration
 * no longer has it, and a warning at startup says which name replaces it.</p>
 *
 * @param http2 whether HTTP/2 is enabled
 * @param maxHeaderSize maximum size of the headers of a request, in bytes
 * @param maxBodySize maximum size of the body of a request, in bytes
 * @param maxMultipartBodySize maximum size of a {@code multipart/form-data} body, in bytes, when
 *        there is no {@code maxBodySize}
 * @param maxHeaders maximum number of headers in a request
 * @param maxParameters maximum number of query parameters in a request
 * @param maxCookies maximum number of cookies in a request
 * @param idleTimeout after how long a connection on which nothing moves is closed, in milliseconds
 * @param requestParseTimeout how long the headers of a request may take to arrive, in milliseconds
 * @param noRequestTimeout after how long a connection with no request in progress is closed, in milliseconds
 * @param allowUnescapedCharsInUrl whether a URL may contain characters that should be escaped
 */
public record HttpOptions(boolean http2, int maxHeaderSize, long maxBodySize, long maxMultipartBodySize, int maxHeaders,
                          int maxParameters, int maxCookies, int idleTimeout, int requestParseTimeout, int noRequestTimeout,
                          boolean allowUnescapedCharsInUrl) {
    /** The section of the configuration. */
    public static final String HTTP_OPTIONS_KEY = "http-options";

    /** The section of version 9. */
    private static final String CONNECTION_OPTIONS_KEY = "connection-options";

    /** The names of version 9, in connection-options, and those that replace them. */
    private static final Map<String, String> RENAMED = Map.of(
            "ENABLE_HTTP2", "http2",
            "MAX_HEADER_SIZE", "max-header-size",
            "MAX_ENTITY_SIZE", "max-body-size",
            "MULTIPART_MAX_ENTITY_SIZE", "max-multipart-body-size",
            "MAX_HEADERS", "max-headers",
            "MAX_PARAMETERS", "max-parameters",
            "MAX_COOKIES", "max-cookies",
            "IDLE_TIMEOUT", "idle-timeout",
            "REQUEST_PARSE_TIMEOUT", "request-parse-timeout",
            "NO_REQUEST_TIMEOUT", "no-request-timeout");

    private static final String ALLOW_UNESCAPED_KEY = "allow-unescaped-characters-in-url";

    /**
     * @param conf the whole configuration
     * @param silent true to log no warning
     * @return the options
     */
    static HttpOptions build(final Map<String, Object> conf, final boolean silent) {
        final var options = new HashMap<>(section(conf, HTTP_OPTIONS_KEY));

        section(conf, CONNECTION_OPTIONS_KEY).forEach((name, value) -> {
            if (RENAMED.containsKey(name) && value != null) {
                options.put(RENAMED.get(name), value);
                warn(CONNECTION_OPTIONS_KEY + "/" + name, RENAMED.get(name), silent);
            }
        });

        final var unescaped = section(conf, CoreModule.CORE_KEY).get(ALLOW_UNESCAPED_KEY);
        if (unescaped != null) {
            options.put(ALLOW_UNESCAPED_KEY, unescaped);
            warn(CoreModule.CORE_KEY + "/" + ALLOW_UNESCAPED_KEY, ALLOW_UNESCAPED_KEY, silent);
        }

        return new HttpOptions(
                flag(options, "http2", true),
                (int) number(options, "max-header-size", 1024 * 1024),
                number(options, "max-body-size", -1),
                number(options, "max-multipart-body-size", -1),
                (int) number(options, "max-headers", 200),
                (int) number(options, "max-parameters", 1000),
                (int) number(options, "max-cookies", 200),
                (int) number(options, "idle-timeout", -1),
                (int) number(options, "request-parse-timeout", -1),
                (int) number(options, "no-request-timeout", -1),
                flag(options, ALLOW_UNESCAPED_KEY, true));
    }

    private static void warn(final String old, final String name, final boolean silent) {
        if (!silent) {
            Configuration.LOGGER.warn("The configuration parameter {} is deprecated and will be removed in version 11: use {}/{}", old, HTTP_OPTIONS_KEY, name);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(final Map<String, Object> conf, final String key) {
        return conf.get(key) instanceof Map<?, ?> section ? (Map<String, Object>) section : Map.of();
    }

    private static long number(final Map<String, Object> options, final String key, final long defaultValue) {
        final var value = options.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        throw new ConfigurationException("Wrong configuration parameter " + HTTP_OPTIONS_KEY + "/" + key + ": " + value + " is not a number");
    }

    private static boolean flag(final Map<String, Object> options, final String key, final boolean defaultValue) {
        final var value = options.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        throw new ConfigurationException("Wrong configuration parameter " + HTTP_OPTIONS_KEY + "/" + key + ": " + value + " is not true or false");
    }
}
