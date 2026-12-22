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

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.restheart.configuration.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xnio.Option;
import org.xnio.OptionMap;

import io.undertow.Undertow.Builder;
import io.undertow.UndertowOptions;

/** The section {@code connection-options} of the configuration, as options of Undertow. */
final class ConnectionOptions {
    private static final Logger LOGGER = LoggerFactory.getLogger(Configuration.class);

    private ConnectionOptions() {
    }

    /**
     * Set of Undertow server options that can be configured.
     * 
     * <p>These options control various aspects of the Undertow server behavior
     * including HTTP/2 settings, buffer sizes, timeouts, and protocol handling.</p>
     */
    @SuppressWarnings("rawtypes")
    private static final Set<Option> UNDERTOW_OPTIONS;

    /**
     * Set of Undertow server options that accept Long values.
     * 
     * <p>These options typically represent sizes or counts that may exceed
     * Integer.MAX_VALUE, such as maximum entity sizes.</p>
     */
    private static final Set<Option<Long>> LONG_UNDERTOW_OPTIONS;

    // deprecated for removal in Undertow, still accepted in configuration
    @SuppressWarnings("removal")
    private static Option<Integer> maxCachedHeaderSize() {
        return UndertowOptions.MAX_CACHED_HEADER_SIZE;
    }

    static {
        UNDERTOW_OPTIONS = new HashSet<>();
        UNDERTOW_OPTIONS.add(UndertowOptions.ALLOW_EQUALS_IN_COOKIE_VALUE);
        UNDERTOW_OPTIONS.add(UndertowOptions.ALLOW_UNKNOWN_PROTOCOLS);
        UNDERTOW_OPTIONS.add(UndertowOptions.ALLOW_UNESCAPED_CHARACTERS_IN_URL);
        UNDERTOW_OPTIONS.add(UndertowOptions.ALWAYS_SET_KEEP_ALIVE);
        UNDERTOW_OPTIONS.add(UndertowOptions.BUFFER_PIPELINED_DATA);
        UNDERTOW_OPTIONS.add(UndertowOptions.DECODE_URL);
        UNDERTOW_OPTIONS.add(UndertowOptions.ENABLE_HTTP2);
        UNDERTOW_OPTIONS.add(UndertowOptions.ENABLE_RFC6265_COOKIE_VALIDATION);
        UNDERTOW_OPTIONS.add(UndertowOptions.ENABLE_STATISTICS);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_HUFFMAN_CACHE_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_ENABLE_PUSH);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_HEADER_TABLE_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_INITIAL_WINDOW_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_MAX_CONCURRENT_STREAMS);
        UNDERTOW_OPTIONS.add(UndertowOptions.HTTP2_SETTINGS_MAX_FRAME_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.IDLE_TIMEOUT);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_AJP_PACKET_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_BUFFERED_REQUEST_SIZE);
        UNDERTOW_OPTIONS.add(maxCachedHeaderSize());
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_CONCURRENT_REQUESTS_PER_CONNECTION);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_COOKIES);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_HEADERS);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_HEADER_SIZE);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_PARAMETERS);
        UNDERTOW_OPTIONS.add(UndertowOptions.MAX_QUEUED_READ_BUFFERS);
        UNDERTOW_OPTIONS.add(UndertowOptions.NO_REQUEST_TIMEOUT);
        UNDERTOW_OPTIONS.add(UndertowOptions.RECORD_REQUEST_START_TIME);
        UNDERTOW_OPTIONS.add(UndertowOptions.REQUEST_PARSE_TIMEOUT);
        UNDERTOW_OPTIONS.add(UndertowOptions.REQUIRE_HOST_HTTP11);
        UNDERTOW_OPTIONS.add(UndertowOptions.SHUTDOWN_TIMEOUT);
        UNDERTOW_OPTIONS.add(UndertowOptions.SSL_USER_CIPHER_SUITES_ORDER);
        UNDERTOW_OPTIONS.add(UndertowOptions.URL_CHARSET);

        LONG_UNDERTOW_OPTIONS = new HashSet<>();
        LONG_UNDERTOW_OPTIONS.add(UndertowOptions.MAX_ENTITY_SIZE);
        LONG_UNDERTOW_OPTIONS.add(UndertowOptions.MULTIPART_MAX_ENTITY_SIZE);
    }

    /**
     * Configures Undertow server options from the configuration.
     *
     * <p>This method applies the options of {@link #of(Configuration)} to the
     * Undertow server builder.</p>
     *
     * <h3>Configuration Example</h3>
     * <pre>{@code
     * connection-options:
     *   ENABLE_HTTP2: true
     *   MAX_HEADER_SIZE: 8192
     *   MAX_ENTITY_SIZE: 10485760
     *   IDLE_TIMEOUT: 60000
     * }</pre>
     *
     * @param builder the Undertow server builder to configure
     * @param configuration the configuration containing connection options
     */
    static void apply(Builder builder, Configuration configuration) {
        var options = of(configuration);

        for (var option : options) {
            setServerOption(builder, option, options);
        }
    }

    /**
     * The Undertow options of the {@code connection-options} configuration section.
     *
     * <p>Standard and long-valued options are read separately. The Date header is explicitly
     * disabled as it's managed by a custom DateHeaderInjector for better virtual thread
     * compatibility.</p>
     *
     * <p>The listeners get these options, and so does every connection that does not come from
     * a listener, such as the in-process dispatcher's: a request has the same limits, like
     * {@code MAX_ENTITY_SIZE}, whichever way it enters the server.</p>
     *
     * @param configuration the configuration containing connection options
     * @return the options
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static OptionMap of(Configuration configuration) {
        Map<String, Object> options = configuration.getConnectionOptions();
        var builder = OptionMap.builder();

        UNDERTOW_OPTIONS.stream().forEach(option -> {
            if (options.containsKey(option.getName())) {
                Object value = options.get(option.getName());

                if (value != null) {
                    builder.set((Option) option, value);
                    LOGGER.trace("Connection option {}={}", option.getName(), value);
                }
            }
        });

        LONG_UNDERTOW_OPTIONS.stream().forEach(option -> {
            if (options.containsKey(option.getName())) {
                Object value = options.get(option.getName());

                if (value instanceof Number n) {
                    builder.set(option, n.longValue());
                    LOGGER.trace("Connection option {}={}", option.getName(), n.longValue());
                }
            }
        });

        // In Undertow, the `Date` header is added via {@code ThreadLocal<SimpleDateFormat>}.
        // * However, this approach is not optimal for virtual threads
        // we disable it and add the header with DateHeaderInjector
        builder.set(UndertowOptions.ALWAYS_SET_DATE, false);

        return builder.getMap();
    }

    private static <T> void setServerOption(Builder builder, Option<T> option, OptionMap options) {
        builder.setServerOption(option, options.get(option));
    }
}
