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
package org.restheart.undertow;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.restheart.configuration.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xnio.Option;
import org.xnio.OptionMap;

import io.undertow.Undertow.Builder;
import io.undertow.UndertowOptions;

/**
 * The options of Undertow: the {@link org.restheart.configuration.HttpOptions}, which are common to
 * every server, and those that only Undertow has, {@code undertowServer/options} in the configuration,
 * with the names Undertow gives them.
 */
final class ConnectionOptions {
    private static final Logger LOGGER = LoggerFactory.getLogger(Configuration.class);

    private ConnectionOptions() {
    }

    /** The options only Undertow has that can be set in the configuration. */
    private static final Set<Option<?>> UNDERTOW_OPTIONS;

    // deprecated for removal in Undertow, still accepted in configuration
    @SuppressWarnings("removal")
    private static Option<Integer> maxCachedHeaderSize() {
        return UndertowOptions.MAX_CACHED_HEADER_SIZE;
    }

    static {
        UNDERTOW_OPTIONS = new HashSet<>();
        UNDERTOW_OPTIONS.add(UndertowOptions.ALLOW_EQUALS_IN_COOKIE_VALUE);
        UNDERTOW_OPTIONS.add(UndertowOptions.ALLOW_UNKNOWN_PROTOCOLS);
        UNDERTOW_OPTIONS.add(UndertowOptions.ALWAYS_SET_KEEP_ALIVE);
        UNDERTOW_OPTIONS.add(UndertowOptions.BUFFER_PIPELINED_DATA);
        UNDERTOW_OPTIONS.add(UndertowOptions.DECODE_URL);
        UNDERTOW_OPTIONS.add(UndertowOptions.ENABLE_RFC6265_COOKIE_VALIDATION);
        UNDERTOW_OPTIONS.add(UndertowOptions.ENABLE_STATISTICS);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_HUFFMAN_CACHE_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_ENABLE_PUSH);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_HEADER_TABLE_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_INITIAL_WINDOW_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_MAX_CONCURRENT_STREAMS);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_MAX_FRAME_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_BUFFERED_REQUEST_SIZE);
        UNDERTOW_OPTIONS.add(maxCachedHeaderSize());
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_CONCURRENT_REQUESTS_PER_CONNECTION);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_QUEUED_READ_BUFFERS);
        UNDERTOW_OPTIONS.add(UndertowOptions.RECORD_REQUEST_START_TIME);
        UNDERTOW_OPTIONS.add(UndertowOptions.REQUIRE_HOST_HTTP11);
        UNDERTOW_OPTIONS.add(UndertowOptions.SHUTDOWN_TIMEOUT);
        UNDERTOW_OPTIONS.add(UndertowOptions.SSL_USER_CIPHER_SUITES_ORDER);
        UNDERTOW_OPTIONS.add(UndertowOptions.URL_CHARSET);
    }

    static void apply(final Builder builder, final Configuration configuration) {
        final var options = of(configuration);

        for (final var option : options) {
            setServerOption(builder, option, options);
        }
    }

    /**
     * The listeners get these options, and so does every connection that does not come from a
     * listener, such as the in-process dispatcher's: a request has the same limits whichever way it
     * enters the server.
     *
     * @param configuration the configuration
     * @return the options
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static OptionMap of(final Configuration configuration) {
        final var http = configuration.httpOptions();
        final var builder = OptionMap.builder()
                .set(UndertowOptions.ENABLE_HTTP2, UndertowSettings.of(configuration).http2())
                .set(UndertowOptions.MAX_HEADER_SIZE, http.maxHeaderSize())
                .set(UndertowOptions.MAX_ENTITY_SIZE, http.maxBodySize())
                .set(UndertowOptions.MULTIPART_MAX_ENTITY_SIZE, http.maxMultipartBodySize())
                .set(UndertowOptions.MAX_HEADERS, http.maxHeaders())
                .set(UndertowOptions.MAX_PARAMETERS, http.maxParameters())
                .set(UndertowOptions.MAX_COOKIES, http.maxCookies())
                .set(UndertowOptions.IDLE_TIMEOUT, http.idleTimeout())
                .set(UndertowOptions.REQUEST_PARSE_TIMEOUT, http.requestParseTimeout())
                .set(UndertowOptions.NO_REQUEST_TIMEOUT, http.noRequestTimeout())
                .set(UndertowOptions.ALLOW_UNESCAPED_CHARACTERS_IN_URL, http.allowUnescapedCharsInUrl());

        final var own = own(configuration);
        UNDERTOW_OPTIONS.forEach(option -> {
            final var value = own.get(option.getName());
            if (value != null) {
                builder.set((Option) option, value);
                LOGGER.trace("Undertow option {}={}", option.getName(), value);
            }
        });

        // In Undertow, the `Date` header is added via {@code ThreadLocal<SimpleDateFormat>}.
        // * However, this approach is not optimal for virtual threads
        // we disable it and add the header with DateHeaderInjector
        builder.set(UndertowOptions.ALWAYS_SET_DATE, false);

        return builder.getMap();
    }

    /** The options of undertowServer/options; those in connection-options, where version 9 had them, win. */
    private static Map<String, Object> own(final Configuration configuration) {
        final var ret = new HashMap<String, Object>();
        if (UndertowSettings.section(configuration, UndertowSettings.SECTION).get("options") instanceof Map<?, ?> options) {
            options.forEach((name, value) -> ret.put(String.valueOf(name), value));
        }
        legacy(configuration).forEach(name -> ret.put(name, UndertowSettings.section(configuration, "connection-options").get(name)));
        return ret;
    }

    private static List<String> legacy(final Configuration configuration) {
        final var old = UndertowSettings.section(configuration, "connection-options");
        return UNDERTOW_OPTIONS.stream().map(Option::getName).filter(name -> old.get(name) != null).sorted().toList();
    }

    /** @return the options found where version 9 had them, as a message each */
    static List<String> warnings(final Configuration configuration) {
        return legacy(configuration).stream()
                .map(name -> "The configuration parameter connection-options/" + name
                        + " is deprecated and will be removed in version 11: use " + UndertowSettings.SECTION + "/options/" + name)
                .toList();
    }

    private static <T> void setServerOption(Builder builder, Option<T> option, OptionMap options) {
        builder.setServerOption(option, options.get(option));
    }
}
