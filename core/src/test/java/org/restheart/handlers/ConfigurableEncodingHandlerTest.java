/*-
 * ========================LICENSE_START=================================
 * restheart-core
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
package org.restheart.handlers;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** With force-gzip-encoding a request must accept gzip or deflate: what its Accept-Encoding headers say. */
class ConfigurableEncodingHandlerTest {
    @Test
    void aRequestWithoutTheHeaderAcceptsNeither() {
        assertFalse(ConfigurableEncodingHandler.acceptsGzipOrDeflate(null));
        assertFalse(ConfigurableEncodingHandler.acceptsGzipOrDeflate(List.of()));
        assertFalse(ConfigurableEncodingHandler.acceptsGzipOrDeflate(List.of("br", "identity")));
    }

    @Test
    void gzipOrDeflateIsFoundWhereverItIsInTheHeader() {
        assertTrue(ConfigurableEncodingHandler.acceptsGzipOrDeflate(List.of("gzip")));
        assertTrue(ConfigurableEncodingHandler.acceptsGzipOrDeflate(List.of("deflate")));
        assertTrue(ConfigurableEncodingHandler.acceptsGzipOrDeflate(List.of("br, gzip")), "after a comma and a space");
        assertTrue(ConfigurableEncodingHandler.acceptsGzipOrDeflate(List.of("br,deflate;q=0.5")), "with a weight");
        assertTrue(ConfigurableEncodingHandler.acceptsGzipOrDeflate(List.of("br", "GZIP")), "in a second header, in capitals");
        assertFalse(ConfigurableEncodingHandler.acceptsGzipOrDeflate(List.of("x-gzip-like")));
    }
}
