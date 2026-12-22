/*-
 * ========================LICENSE_START=================================
 * restheart
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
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

package org.restheart.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The settings have moved out of connection-options and core: were an old name still in the default
 * configuration, it would win over the new one a user sets.
 */
public class DefaultConfigurationTest {
    @Test
    public void theOldNamesAreNotThere() {
        for (var standalone : new boolean[] {true, false}) {
            var configuration = Configuration.Builder.build(standalone, true);
            var conf = configuration.toMap();

            assertFalse(conf.containsKey("connection-options"));
            for (var key : List.of("io-threads", "buffers-pooling", "buffer-size", "direct-buffers", "non-blocking-content-limit",
                    "blocking-content-prebuffer-limit", "allow-unescaped-characters-in-url")) {
                assertFalse(((Map<?, ?>) conf.get("core")).containsKey(key), key);
            }

            assertEquals(200, ((Map<?, ?>) conf.get("http-options")).get("max-headers"));
            assertEquals(16364, ((Map<?, ?>) conf.get("undertowServer")).get("buffer-size"));
            assertTrue(configuration.httpOptions().http2());
            assertEquals(-1, configuration.httpOptions().maxBodySize());
        }
    }
}
