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
package org.restheart.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.restheart.http.InMemoryExchange;

import io.undertow.util.QueryParameterUtils;

/** The query string rebuilt from the parameters is the one built with Undertow's utility. */
class QueryStringAgreesWithUndertowTest {
    @Test
    void theRebuiltQueryStringIsUndertows() throws Exception {
        for (var query : List.of("", "b=2&a=1", "a=x&a=y", "flag", "empty=", "filter=%7B%22a%22%3A%22b%20c%26%2B%22%7D", "n=citt%C3%A0")) {
            var exchange = new InMemoryExchange("GET", "/coll?" + query, null);

            var encoded = new TreeMap<String, Deque<String>>();
            exchange.queryParameters().forEach((name, values) -> encoded.put(name, new ArrayDeque<>(values.stream()
                    .map(v -> URLEncoder.encode(v, StandardCharsets.UTF_8)).toList())));

            new QueryStringRebuilder().handleRequest(exchange);

            assertEquals(QueryParameterUtils.buildQueryString(encoded), exchange.queryString(), "query " + query);
            assertEquals(query, QueryStringRebuilder.originalQueryString(exchange));
        }
    }
}
