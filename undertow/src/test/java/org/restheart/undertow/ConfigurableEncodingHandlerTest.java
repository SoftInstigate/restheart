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
