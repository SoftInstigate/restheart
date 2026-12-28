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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.restheart.configuration.Configuration;
import org.restheart.configuration.ProxiedResource;

import io.undertow.UndertowOptions;

/** The settings only Undertow has, where version 10 puts them and where version 9 did. */
class UndertowSettingsTest {
    private static Configuration configuration(final String yaml) throws Exception {
        final var file = Files.createTempFile("restheart", ".yml");
        try {
            Files.writeString(file, yaml);
            return Configuration.Builder.build(file, null, true, true);
        } finally {
            Files.delete(file);
        }
    }

    @Test
    void defaults() throws Exception {
        final var conf = configuration("core:\n  name: test\n");

        assertEquals(new UndertowSettings(true, 0, true, 16364, true, 1024 * 1024, 64 * 1024), UndertowSettings.of(conf));
        assertEquals(new UndertowSettings.Proxy(10, 0, 5, -1, 10),
                UndertowSettings.Proxy.of(conf, new ProxiedResource("test", "/", List.of(), true)));
        assertTrue(UndertowSettings.warnings(conf).isEmpty());
        assertTrue(ConnectionOptions.warnings(conf).isEmpty());
        assertFalse(ConnectionOptions.of(conf).get(UndertowOptions.ALWAYS_SET_DATE));
    }

    @Test
    void theSectionOfTheServer() throws Exception {
        final var conf = configuration("""
                http-options:
                  max-body-size: 5000000000
                  http2: false
                undertowServer:
                  io-threads: 3
                  blocking-content-prebuffer-limit: 0
                  options:
                    MAX_QUEUED_READ_BUFFERS: 7
                proxies:
                  - location: /a
                    connections-per-thread: 20
                  - location: /b
                    connections-ttl: 30
                """);

        assertEquals(3, UndertowSettings.of(conf).ioThreads());
        assertEquals(0, UndertowSettings.of(conf).blockingContentPrebufferLimit());

        final var options = ConnectionOptions.of(conf);
        assertEquals(5_000_000_000L, options.get(UndertowOptions.MAX_ENTITY_SIZE));
        assertFalse(options.get(UndertowOptions.ENABLE_HTTP2));
        assertEquals(7, options.get(UndertowOptions.MAX_QUEUED_READ_BUFFERS));
        assertNull(options.get(UndertowOptions.URL_CHARSET));

        assertEquals(new UndertowSettings.Proxy(10, 0, 5, 30, 10),
                UndertowSettings.Proxy.of(conf, new ProxiedResource("b", "/b", List.of(), true)));
    }

    @Test
    void theNamesOfVersion9StillWorkAndAreReported() throws Exception {
        final var conf = configuration("""
                core:
                  io-threads: 4
                undertowServer:
                  io-threads: 0
                connection-options:
                  MAX_ENTITY_SIZE: 1024
                  MAX_QUEUED_READ_BUFFERS: 7
                """);

        assertEquals(4, UndertowSettings.of(conf).ioThreads());
        assertEquals(1024L, ConnectionOptions.of(conf).get(UndertowOptions.MAX_ENTITY_SIZE));
        assertEquals(7, ConnectionOptions.of(conf).get(UndertowOptions.MAX_QUEUED_READ_BUFFERS));
        assertEquals(1, UndertowSettings.warnings(conf).size());
        assertEquals(1, ConnectionOptions.warnings(conf).size(), "MAX_ENTITY_SIZE is common, HttpOptions reports it");
    }

    @Test
    void http2IsASettingOfThisServer_andIsStillReadWhereItWasBefore() throws Exception {
        assertTrue(UndertowSettings.of(configuration("core:\n  name: test\n")).http2());
        assertTrue(ConnectionOptions.of(configuration("core:\n  name: test\n")).get(UndertowOptions.ENABLE_HTTP2));

        final var here = configuration("undertowServer:\n  http2: false\n");
        assertFalse(UndertowSettings.of(here).http2());
        assertFalse(ConnectionOptions.of(here).get(UndertowOptions.ENABLE_HTTP2));
        assertTrue(UndertowSettings.warnings(here).isEmpty());

        // where it was in the first builds of version 10, and where it was in version 9: read, with a warning
        for (final var before : List.of("http-options:\n  http2: false\n", "connection-options:\n  ENABLE_HTTP2: false\n")) {
            final var conf = configuration(before + "undertowServer:\n  http2: true\n");
            assertFalse(UndertowSettings.of(conf).http2(), before);
            assertFalse(ConnectionOptions.of(conf).get(UndertowOptions.ENABLE_HTTP2), before);
            assertEquals(1, UndertowSettings.warnings(conf).size(), before);
            assertTrue(UndertowSettings.warnings(conf).get(0).contains("undertowServer/http2"), before);
        }
    }
}
