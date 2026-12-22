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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.undertow.util.URLUtils;

/** A form is read as Undertow's parser reads it, whose decoding is the reference here. */
class UrlEncodedFormTest {
    private static UrlEncodedForm form(final String body, final String contentType) {
        return UrlEncodedForm.parse(body.getBytes(StandardCharsets.UTF_8), contentType);
    }

    @Test
    void fieldsInOrderWithTheirValues() {
        var form = form("grant_type=password&username=a%40b.it&password=p%26w%3D+1&scope=x&scope=y", UrlEncodedForm.CONTENT_TYPE);

        assertEquals(List.of("grant_type", "username", "password", "scope"), List.copyOf(form.fields().keySet()));
        assertEquals("a@b.it", form.first("username"));
        assertEquals("p&w= 1", form.first("password"));
        assertEquals(List.of("x", "y"), form.fields().get("scope"));
        assertNull(form.first("client_id"));
    }

    @Test
    void theShapesOfAField() {
        assertEquals("", form("a", null).first("a"));
        assertEquals("", form("a=", null).first("a"));
        assertEquals("b=c", form("a=b=c", null).first("a"));
        assertEquals("1", form("&a=1&", null).first("a"));
        assertEquals(0, form("", null).fields().size());
    }

    @Test
    void aFieldThatCannotBeDecodedIsDropped() {
        for (var bad : List.of("a=%", "a=%4", "a=%zz", "%zz=1")) {
            var form = form(bad + "&b=2", null);
            assertEquals(1, form.fields().size(), bad);
            assertEquals("2", form.first("b"), bad);
        }
    }

    @Test
    void valuesAreDecodedAsUndertowDecodesThem() {
        for (var charset : List.of("ISO-8859-1", "UTF-8")) {
            for (var value : List.of("plain", "a+b", "%C3%A8", "%E8", "x%2Fy%5Cz", "100%25", "a%20b+c%2Bd", "%41%42")) {
                assertEquals(URLUtils.decode(value, charset, true, new StringBuilder()),
                        form("k=" + value, UrlEncodedForm.CONTENT_TYPE + "; charset=" + charset).first("k"), charset + " " + value);
            }
        }

        // no charset: ISO-8859-1, as in Undertow
        assertEquals("\u00e8", form("k=%E8", UrlEncodedForm.CONTENT_TYPE).first("k"));
    }

    @Test
    void theNumberOfFieldsIsLimited() {
        assertEquals(1, form("a=1&".repeat(UrlEncodedForm.MAX_FIELDS), null).fields().size());
        assertThrows(IllegalArgumentException.class, () -> form("a=1&".repeat(UrlEncodedForm.MAX_FIELDS + 1), null));
    }
}
