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
package org.restheart.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import org.junit.jupiter.api.Test;

public class SimpleHeadersTest {
    @Test
    public void forEachGivesEachValueOfEachHeader() {
        final var headers = new SimpleHeaders();
        headers.add("Set-Cookie", "a=1").add("content-type", "text/plain").add("set-cookie", "b=2").set("X-Empty", "x");
        headers.setAll("X-None", List.of());

        final var seen = new ArrayList<String>();
        headers.forEach((name, value) -> seen.add(name + ": " + value));

        // in the order the headers were added, each name in the case it was first given with
        assertEquals(List.of("Set-Cookie: a=1", "Set-Cookie: b=2", "content-type: text/plain", "X-Empty: x"), seen);
    }

    @Test
    public void theNamesAreFoundWithoutRegardToCase() {
        final var headers = new SimpleHeaders();
        headers.add("Content-Type", "text/plain").add("Set-Cookie", "a=1").add("SET-COOKIE", "b=2");

        assertEquals("text/plain", headers.first("content-type"));
        assertEquals("a=1", headers.first("set-cookie"));
        assertEquals("b=2", headers.last("Set-Cookie"));
        assertEquals(2, headers.count("set-cookie"));
        assertEquals(2, headers.size());
        assertEquals(List.of("Content-Type", "Set-Cookie"), List.copyOf(headers.names()));
        assertNull(headers.first("Content-Length"));
        assertNull(headers.all("Content-Length"));
        assertFalse(headers.contains("Content-Length"));
    }

    @Test
    public void setReplacesTheValues_andRemoveGivesThemBack() {
        final var headers = new SimpleHeaders();
        headers.add("A", "1").add("a", "2").add("B", "3").set("a", "4").set("Content-Length", 12);

        assertEquals(List.of("4"), headers.all("A"));
        assertEquals("12", headers.first("content-length"));
        assertEquals(List.of("4"), List.copyOf(headers.remove("A")));
        assertNull(headers.remove("A"));
        assertEquals(List.of("B", "Content-Length"), List.copyOf(headers.names()));
        assertEquals("{B=[3], Content-Length=[12]}", headers.toString());

        headers.setAll("B", List.of());
        assertFalse(headers.contains("B"));
        assertNull(headers.first("B"));
        assertEquals(0, headers.count("B"));
        assertEquals(2, headers.size());

        assertEquals(0, headers.clear().size());
        assertNull(headers.first("B"));
    }

    @Test
    public void theListOfTheValuesIsLive() {
        final var headers = new SimpleHeaders();
        headers.set("Vary", "Origin");

        headers.all("vary").add("Accept-Encoding");
        assertEquals(2, headers.count("Vary"));
        assertEquals("Accept-Encoding", headers.last("Vary"));

        headers.all("Vary").clear();
        assertFalse(headers.contains("Vary"));
    }

    @Test
    public void manyHeadersAreKept() {
        final var headers = new SimpleHeaders();
        for (int i = 0; i < 100; i++) {
            headers.add("X-" + i, "v" + i);
        }
        assertEquals(100, headers.size());
        assertEquals("v99", headers.first("x-99"));
        assertEquals("v0", headers.first("X-0"));
    }

    @Test
    public void forEachRefusesAnActionThatAddsHeaders() {
        final var headers = new SimpleHeaders();
        headers.add("A", "1").add("B", "2");

        assertThrows(ConcurrentModificationException.class, () -> headers.forEach((name, value) -> headers.add("C" + name, value)));
    }
}
