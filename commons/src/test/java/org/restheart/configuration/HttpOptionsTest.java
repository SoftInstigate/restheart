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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

/** The options common to every server, with their names and with those of version 9. */
public class HttpOptionsTest {
    @Test
    public void defaults() {
        var options = HttpOptions.build(Map.of(), true);

        assertTrue(options.allowUnescapedCharsInUrl());
        assertEquals(-1, options.maxBodySize());
        assertEquals(200, options.maxHeaders());
        // a client that is late is not waited for ever
        assertEquals(60_000, options.idleTimeout());
        assertEquals(30_000, options.requestParseTimeout());
        assertEquals(900_000, options.noRequestTimeout());
    }

    @Test
    public void theTimeoutsCanBeSwitchedOff() {
        var options = HttpOptions.build(Map.of(
                "http-options", Map.of("idle-timeout", -1, "request-parse-timeout", -1, "no-request-timeout", -1)), true);

        assertEquals(-1, options.idleTimeout());
        assertEquals(-1, options.requestParseTimeout());
        assertEquals(-1, options.noRequestTimeout());
    }

    @Test
    public void theNamesOfVersion9WinOverTheDefaultsOfTheNewOnes() {
        var options = HttpOptions.build(Map.of(
                "http-options", Map.of("max-body-size", -1, "max-headers", 100),
                "connection-options", Map.of("MAX_ENTITY_SIZE", 1048576, "URL_CHARSET", "UTF-8"),
                "core", Map.of("allow-unescaped-characters-in-url", false)), true);

        assertEquals(1048576, options.maxBodySize());
        assertEquals(100, options.maxHeaders());
        assertFalse(options.allowUnescapedCharsInUrl());
    }

    @Test
    public void aLimitThatIsNotANumberStopsTheStartup() {
        assertThrows(ConfigurationException.class, () -> HttpOptions.build(Map.of("http-options", Map.of("max-body-size", "10MB")), true));
    }
}
