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

        assertEquals(List.of("content-type: text/plain", "Set-Cookie: a=1", "Set-Cookie: b=2", "X-Empty: x"), seen);
    }

    @Test
    public void forEachRefusesAnActionThatAddsHeaders() {
        final var headers = new SimpleHeaders();
        headers.add("A", "1").add("B", "2");

        assertThrows(ConcurrentModificationException.class, () -> headers.forEach((name, value) -> headers.add("C" + name, value)));
    }
}
