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

        assertTrue(options.http2());
        assertTrue(options.allowUnescapedCharsInUrl());
        assertEquals(-1, options.maxBodySize());
        assertEquals(200, options.maxHeaders());
    }

    @Test
    public void theNamesOfVersion9WinOverTheDefaultsOfTheNewOnes() {
        var options = HttpOptions.build(Map.of(
                "http-options", Map.of("max-body-size", -1, "max-headers", 100, "http2", true),
                "connection-options", Map.of("MAX_ENTITY_SIZE", 1048576, "ENABLE_HTTP2", false, "URL_CHARSET", "UTF-8"),
                "core", Map.of("allow-unescaped-characters-in-url", false)), true);

        assertEquals(1048576, options.maxBodySize());
        assertEquals(100, options.maxHeaders());
        assertFalse(options.http2());
        assertFalse(options.allowUnescapedCharsInUrl());
    }

    @Test
    public void aLimitThatIsNotANumberStopsTheStartup() {
        assertThrows(ConfigurationException.class, () -> HttpOptions.build(Map.of("http-options", Map.of("max-body-size", "10MB")), true));
    }
}
