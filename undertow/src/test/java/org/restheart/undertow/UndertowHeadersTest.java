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

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.undertow.util.HeaderMap;

/** A name in the table of the known ones and any other name behave in the same way. */
public class UndertowHeadersTest {
    @ParameterizedTest
    @ValueSource(strings = {"Content-Type", "Access-Control-Allow-Origin", "Auth-Token", "X-Custom"})
    public void theCaseOfANameDoesNotMatter(final String name) {
        for (final var written : List.of(name, name.toLowerCase(), name.toUpperCase())) {
            final var headers = new UndertowHeaders(new HeaderMap());
            assertFalse(headers.contains(name));
            assertNull(headers.first(name));

            headers.add(written, "a").add(name, "b");
            for (final var read : List.of(name, name.toLowerCase(), name.toUpperCase())) {
                assertTrue(headers.contains(read));
                assertEquals("a", headers.first(read));
                assertEquals("b", headers.last(read));
                assertEquals(2, headers.count(read));
                assertEquals(List.of("a", "b"), List.copyOf(headers.all(read)));
            }

            headers.set(name, "c");
            assertEquals(1, headers.size());
            assertEquals("c", headers.first(written));

            assertEquals(List.of("c"), List.copyOf(headers.remove(name)));
            assertFalse(headers.contains(written));
            assertNull(headers.last(name));
            assertNull(headers.all(name));
            assertEquals(0, headers.count(name));
        }
    }
}
