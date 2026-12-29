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

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.restheart.handlers.QueryStringRebuilder;

class InMemoryExchangeTest {
    @Test
    void aRequestWithoutCookiesHasNoCookie() {
        final var exchange = new InMemoryExchange("GET", "/", null);
        assertNull(exchange.requestCookie("session"));

        exchange.requestHeaders().add("Cookie", "a=1; session=xyz");
        assertEquals("xyz", exchange.requestCookie("session"));
        assertNull(exchange.requestCookie("other"));
    }

    /** A server that decodes the parameters with a charset of its own gets them encoded with it again, not in UTF-8. */
    @Test
    void theQueryStringIsRebuiltInTheCharsetOfTheServer() throws Exception {
        final var utf8 = new InMemoryExchange("GET", "/coll", null);
        utf8.queryParameters().computeIfAbsent("q", k -> new java.util.ArrayDeque<>()).add("caf\u00e9");
        new QueryStringRebuilder().handleRequest(utf8);
        assertEquals("q=caf%C3%A9", utf8.queryString());

        // the same exchange, on a server that decodes with another charset
        final var inMemory = new InMemoryExchange("GET", "/coll", null);
        final var latin1 = (HttpExchange) java.lang.reflect.Proxy.newProxyInstance(HttpExchange.class.getClassLoader(), new Class<?>[]{HttpExchange.class},
                (proxy, method, args) -> method.getName().equals("urlCharset") ? StandardCharsets.ISO_8859_1 : method.invoke(inMemory, args));
        latin1.queryParameters().computeIfAbsent("q", k -> new java.util.ArrayDeque<>()).add("caf\u00e9");
        new QueryStringRebuilder().handleRequest(latin1);
        assertEquals("q=caf%E9", latin1.queryString());
    }
}
