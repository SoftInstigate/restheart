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
package org.restheart.attribute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.restheart.undertow.UndertowHttpExchange;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.JsonProxyRequest;
import org.restheart.exchange.Request;

import io.undertow.predicate.Predicate;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.HttpString;

/**
 * The attributes in this package are a copy of Undertow's, adapted to read a {@link Request}.
 * For the same string and the same request, the copy must give exactly what Undertow 2.4 gives.
 *
 * <p>The exchange is the test double of commons, not a real one. So the test holds together how
 * a string is split into attributes and how each value is formatted; it does not prove what a
 * real server puts in the exchange. Left out for that reason: the cookies and the local address,
 * which the double does not have, and the date, which changes at each call.</p>
 */
class ExchangeAttributesAgreeWithUndertowTest {
    private static final List<String> TOKENS = List.of(
            "%{RELATIVE_PATH}", "%R", "%{REQUEST_PATH}", "%{REQUEST_URL}", "%U",
            "%{QUERY_STRING}", "%q", "%{BARE_QUERY_STRING}",
            "%{q,one}", "%{q,multi}", "%{q,missing}",
            "%{i,header}", "%{i,Header}", "%{i,missing}",
            "%{METHOD}", "%m", "%{PROTOCOL}", "%H", "%{SCHEME}", "%{HOST_AND_PORT}",
            "%{REMOTE_IP}", "%a", "%{REMOTE_USER}", "%u", "%{SECURE}", "%{REQUEST_LINE}", "%r",
            "${userid}", "$userid", "${missing}",
            // literals, escapes and mixed strings
            "plain", "", "100%%", "$$", "/users/${userid}", "%{METHOD} %{REQUEST_PATH}?a=%{q,one}", "x-%{q,missing}-y",
            "%{q,one}%{q,multi}", "a%mb", "%{i,header}/${userid}",
            // unknown variables are kept as text
            "%Z", "%{UNKNOWN}", "%{q}");

    private static HttpServerExchange exchange(String method, String scheme) throws Exception {
        var exchange = new HttpServerExchange(null);
        exchange.setRequestMethod(new HttpString(method));
        exchange.setRequestPath("/coll/doc one");
        // as the authorizers of RESTHeart do before they evaluate a rule
        exchange.setRelativePath("/coll/doc one");
        exchange.setRequestURI("/coll/doc%20one");
        exchange.setQueryString("one=1&multi=x&multi=y");
        exchange.addQueryParam("one", "1");
        exchange.addQueryParam("multi", "x");
        exchange.addQueryParam("multi", "y");
        exchange.setProtocol(io.undertow.util.Protocols.HTTP_1_1);
        exchange.setDestinationAddress(new InetSocketAddress(InetAddress.getByAddress(new byte[]{10, 1, 2, 4}), 8443));
        exchange.setRequestScheme(scheme);
        exchange.getRequestHeaders().put(io.undertow.util.Headers.HOST, "example.org:8443");
        exchange.setSourceAddress(new InetSocketAddress(InetAddress.getByAddress(new byte[]{10, 1, 2, 3}), 4567));
        return exchange;
    }

    private static void assertAgree(HttpServerExchange exchange, Request<?> request) {
        var theirs = io.undertow.attribute.ExchangeAttributes.parser(ExchangeAttributesAgreeWithUndertowTest.class.getClassLoader());
        var ours = ExchangeAttributes.parser();

        for (var token : TOKENS) {
            var expected = theirs.parse(token);
            var actual = ours.parse(token);
            assertEquals(expected.readAttribute(exchange), actual.readAttribute(request), "value of " + token);
            assertEquals(expected.toString(), actual.toString(), "text of " + token);
        }
    }

    @Test
    void attributesReadTheRequestAsInUndertow() throws Exception {
        var exchange = exchange("GET", "https");
        assertAgree(exchange, JsonProxyRequest.of(UndertowHttpExchange.of(exchange)));
    }

    @Test
    void aMethodRestheartDoesNotHandleKeepsItsName() throws Exception {
        var exchange = exchange("PROPFIND", "http");
        var request = JsonProxyRequest.of(UndertowHttpExchange.of(exchange));
        assertAgree(exchange, request);
        assertEquals("PROPFIND", ExchangeAttributes.parser().parse("%{METHOD}").readAttribute(request));
    }

    @Test
    void thePredicateContextIsReadAsInUndertow() throws Exception {
        var exchange = exchange("GET", "http");
        var request = JsonProxyRequest.of(UndertowHttpExchange.of(exchange));

        Map<String, Object> context = new TreeMap<>();
        context.put("userid", "andrea");
        context.put("number", 42);
        // Undertow keeps the context in an attachment of the exchange, the copy in an attached parameter of the request
        exchange.putAttachment(Predicate.PREDICATE_CONTEXT, context);
        request.attachParam(PredicateContextAttribute.PREDICATE_CONTEXT, context);

        assertAgree(exchange, request);
        assertEquals("andrea", ExchangeAttributes.parser().parse("${userid}").readAttribute(request));
        assertEquals("/users/andrea/42", ExchangeAttributes.parser().parse("/users/${userid}/${number}").readAttribute(request));
    }

    @Test
    void mismatchedBracesAreRefusedAsInUndertow() {
        var theirs = io.undertow.attribute.ExchangeAttributes.parser(getClass().getClassLoader());
        var ours = ExchangeAttributes.parser();

        for (var broken : List.of("%{q,one", "${userid", "%", "$", "%{a{b}")) {
            assertThrows(RuntimeException.class, () -> theirs.parse(broken), "Undertow refuses " + broken);
            assertThrows(IllegalArgumentException.class, () -> ours.parse(broken), "the copy refuses " + broken);
        }
    }

    @Test
    void theDateHasTheCommonLogFormat() throws Exception {
        var exchange = exchange("GET", "http");
        var date = ExchangeAttributes.parser().parse("%{DATE_TIME}").readAttribute(JsonProxyRequest.of(UndertowHttpExchange.of(exchange)));
        assertTrue(date.matches("\\[\\d{2}/[A-Z][a-z]{2}/\\d{4}:\\d{2}:\\d{2}:\\d{2} [+-]\\d{4}\\]"), date);
        assertEquals("%{DATE_TIME}", ExchangeAttributes.parser().parse("%t").toString());
    }
}
