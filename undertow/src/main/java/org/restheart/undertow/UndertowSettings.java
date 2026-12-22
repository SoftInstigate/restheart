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

import static org.restheart.configuration.Utils.getOrDefault;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.restheart.configuration.Configuration;
import org.restheart.configuration.ProxiedResource;

/**
 * The settings that only make sense for Undertow: the section {@code undertowServer} of the
 * configuration. Nothing outside this module knows them.
 *
 * <p>Until version 9 they were in {@code core}. In version 10 a setting that is still there works,
 * and wins, since the default configuration no longer has it there; {@link #warnings} names it.</p>
 *
 * @param ioThreads number of IO threads; 0 for as many as the processors
 * @param buffersPooling whether the IO threads reuse their buffers
 * @param bufferSize size of a buffer, in bytes
 * @param directBuffers whether the buffers are outside the heap
 * @param nonBlockingContentLimit maximum request body, in bytes, read in advance for a non-blocking service;
 *        larger bodies are left in the request for the service to read
 * @param blockingContentPrebufferLimit request bodies of blocking services with a Content-Length up to this size,
 *        in bytes, are read on the IO thread before the dispatch to the virtual thread; 0 disables it
 */
record UndertowSettings(int ioThreads, boolean buffersPooling, int bufferSize, boolean directBuffers,
                        int nonBlockingContentLimit, int blockingContentPrebufferLimit) {
    static final String SECTION = "undertowServer";

    private static final List<String> KEYS = List.of("io-threads", "buffers-pooling", "buffer-size", "direct-buffers",
            "non-blocking-content-limit", "blocking-content-prebuffer-limit");

    static UndertowSettings of(final Configuration configuration) {
        final var settings = new HashMap<>(section(configuration, SECTION));
        final var core = section(configuration, "core");
        KEYS.stream().filter(key -> core.get(key) != null).forEach(key -> settings.put(key, core.get(key)));

        return new UndertowSettings(
                getOrDefault(settings, "io-threads", 0, true),
                getOrDefault(settings, "buffers-pooling", true, true),
                getOrDefault(settings, "buffer-size", 16364, true),
                getOrDefault(settings, "direct-buffers", true, true),
                getOrDefault(settings, "non-blocking-content-limit", 1024 * 1024, true),
                getOrDefault(settings, "blocking-content-prebuffer-limit", 64 * 1024, true));
    }

    /** @return the settings found where version 9 had them, as a message each */
    static List<String> warnings(final Configuration configuration) {
        final var core = section(configuration, "core");
        return KEYS.stream().filter(key -> core.get(key) != null)
                .map(key -> "The configuration parameter core/" + key + " is deprecated and will be removed in version 11: use " + SECTION + "/" + key)
                .toList();
    }

    /** @return a section of the configuration, empty if it is not there */
    @SuppressWarnings("unchecked")
    static Map<String, Object> section(final Configuration configuration, final String key) {
        return configuration.toMap().get(key) instanceof Map<?, ?> section ? (Map<String, Object>) section : Map.of();
    }

    /**
     * How Undertow connects to the backend of a proxied resource: the keys of its entry in
     * {@code proxies} that RESTHeart does not read.
     */
    record Proxy(int connectionsPerThread, int maxQueueSize, int softMaxConnectionsPerThread, int connectionsTtl, int problemServerRetry) {
        @SuppressWarnings("unchecked")
        static Proxy of(final Configuration configuration, final ProxiedResource resource) {
            final var proxies = configuration.toMap().get(ProxiedResource.PROXIED_RESOURCES_KEY) instanceof List<?> list ? list : List.of();
            final var conf = proxies.stream()
                    .filter(p -> p instanceof Map<?, ?> proxy && resource.location() != null
                            && resource.location().equals(proxy.get(ProxiedResource.PROXY_LOCATION_KEY)))
                    .map(p -> (Map<String, Object>) p)
                    .findFirst().orElse(Map.of());

            return new Proxy(
                    getOrDefault(conf, "connections-per-thread", 10, true),
                    getOrDefault(conf, "max-queue-size", 0, true),
                    getOrDefault(conf, "soft-max-connections-per-thread", 5, true),
                    getOrDefault(conf, "connections-ttl", -1, true),
                    getOrDefault(conf, "problem-server-retry", 10, true));
        }
    }
}
