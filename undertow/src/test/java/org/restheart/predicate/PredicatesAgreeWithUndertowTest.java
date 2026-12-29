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
package org.restheart.predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.restheart.undertow.UndertowHttpExchange;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.JsonProxyRequest;
import org.restheart.exchange.Request;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.HttpString;

/**
 * The predicate language is in the configuration of the users, so it cannot change. The classes
 * in this package are a copy of Undertow's, adapted to read a {@link Request}: for the same rule
 * and the same request, the copy must answer exactly what Undertow 2.4 answers, leave the same
 * values in the predicate context, and refuse the same rules.
 *
 * <p>The exchange is the test double of commons, not a real one. The test holds together the
 * language: how a rule is read, how the operators combine, what each predicate decides on the
 * values it is given. It does not prove what a real server puts in the exchange.</p>
 */
class PredicatesAgreeWithUndertowTest {
    /** Rules that a user may write. Whether each one is valid is for Undertow to say: see {@link #check}. */
    private static final List<String> RULES = List.of(
            // constants and operators
            "true", "false", "not true", "not false", "true and false", "true or false", "false or true and false", "(false or true) and false",
            "not false and true", "not (true and false)", "not not true", "true and (false or (true and not false))",
            // path
            "path('/coll/doc one')", "path(/coll)", "path('/coll')", "path({'/coll/doc one', '/other'})", "path('/coll/doc one', '/other')", "path(coll)",
            "path[/coll]", "path('/coll/doc one/')",
            // path-prefix
            "path-prefix('/coll')", "path-prefix(/coll/doc)", "path-prefix('/coll/')", "path-prefix('/other')", "path-prefix({'/x', '/coll'})", "path-prefix(coll)",
            "path-prefix('/')", "path-prefix('/coll/doc one')",
            // path-suffix
            "path-suffix('one')", "path-suffix(' one')", "path-suffix(two)", "path-suffix({'x', 'one'})",
            // path-template
            "path-template('/coll/{doc}')", "path-template('/{db}/{doc}')", "path-template('/x/{y}')", "path-template('/coll/{doc}/{more}')",
            "path-template(value='/coll/{doc}', match='%{REQUEST_PATH}')", "path-template(value='/{a}', match='%{q,one}')",
            // method
            "method(GET)", "method(get)", "method(POST)", "method({POST, GET})", "method(POST, GET)", "method('GET')",
            // equals
            "equals(%{METHOD}, GET)", "equals({%{METHOD}, GET})", "equals(%{q,one}, 1)", "equals(%{q,missing}, 1)", "equals(%{q,one}, '1', 1)",
            "equals(%{q,missing}, %{i,missing})", "equals('%{METHOD} x', 'GET x')", "equals(%{q,multi}, '[x, y]')",
            // contains
            "contains(search=x, value=%{q,multi})", "contains(search={a, y}, value=%{q,multi})", "contains(value=%{i,header}, search=val)",
            "contains(value=%{i,missing}, search=val)", "contains(value=%{RELATIVE_PATH}, search={'nope', 'doc'})",
            // exists
            "exists(%{q,one})", "exists(%{q,missing})", "exists('%{i,header}')", "exists(${nothing})",
            // regex
            "regex(pattern='/coll/(.*)', value=%{RELATIVE_PATH})", "regex(pattern='^/COLL', value=%{RELATIVE_PATH}, case-sensitive=false)",
            "regex(pattern='^/COLL', value=%{RELATIVE_PATH})", "regex(pattern='coll', value=%{RELATIVE_PATH}, full-match=true)",
            "regex(pattern='.*coll.*', value=%{RELATIVE_PATH}, full-match=true)", "regex('/coll/.*')", "regex(pattern='(\\d)', value=%{q,one})",
            // others
            "idempotent", "idempotent()", "secure", "secure()",
            // combinations, and the predicate context read back by a later predicate
            "path-prefix('/coll') and method(GET)", "path-prefix('/coll') and not method(GET)", "path-prefix('/coll') or method(POST)",
            "path-template('/coll/{doc}') and equals(${doc}, 'doc one')", "path-template('/coll/{doc}') and equals(${doc}, other)",
            "regex(pattern='/coll/(.*)', value=%{RELATIVE_PATH}) and equals(${1}, 'doc one')", "path-prefix('/coll') and equals(${remaining}, '/doc one')",
            "method(GET) and (path('/nope') or path-prefix('/coll')) and not exists(%{q,missing})",
            "path-prefix('/coll') and (method(POST) or equals(%{q,one}, 1)) and contains(value=%{q,multi}, search=y)",
            "not path-prefix('/other') and not method(POST) and exists(%{i,header})",
            // layout: spaces, comments, quotes, line breaks
            "  path-prefix( '/coll' )   and   method( GET )  ", "path-prefix(\"/coll\")", "# a comment\ntrue", "true # not a comment", "path('/it\\'s')",
            "path-prefix('/coll') and\n   method(GET)", "path-prefix('/coll')\nand method(GET)", "path-prefix('/coll')\nmethod(GET)",
            // not valid
            "", "path(", "path)", "and", "path('/a') and", "nope()", "nope", "path-prefix('/a' '/b')", "equals(%{METHOD} GET)", "method(GET) method(POST)",
            "path-prefix(/a) -> done", "path(nope=/a)", "regex(value=%{METHOD})", "(true", "true)", "not", "path-prefix('/a') or or method(GET)", "path('/a",
            "contains(search=x)", "{ true }", "true; false");

    private static HttpServerExchange exchange(String method) throws Exception {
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
        exchange.setRequestScheme("https");
        exchange.setSourceAddress(new InetSocketAddress(InetAddress.getByAddress(new byte[]{10, 1, 2, 3}), 4567));
        return exchange;
    }

    /** The predicate context as text, so that two contexts with values of different classes can be compared. */
    private static Map<String, String> text(Map<String, Object> context) {
        var ret = new TreeMap<String, String>();
        if (context != null) {
            context.forEach((k, v) -> {
                if (v instanceof io.undertow.predicate.PathPrefixPredicate.PathPrefixMatchRecord r) {
                    ret.put(k, r.getPrefix() + "|" + r.getRemaining() + "|" + r.isOverWritten());
                } else if (v instanceof PathPrefixPredicate.PathPrefixMatchRecord r) {
                    ret.put(k, r.getPrefix() + "|" + r.getRemaining() + "|" + r.isOverWritten());
                } else {
                    ret.put(k, String.valueOf(v));
                }
            });
        }
        return ret;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> contextOf(Request<?> request) {
        var params = request.attachedParams();
        return params == null ? null : (Map<String, Object>) params.get(Predicate.PREDICATE_CONTEXT);
    }

    /**
     * @return true if Undertow reads the rule, false if it refuses it; in both cases the copy has done the same
     */
    private static boolean check(String rule, String method) throws Exception {
        var loader = PredicatesAgreeWithUndertowTest.class.getClassLoader();

        io.undertow.predicate.Predicate theirs;
        try {
            theirs = io.undertow.predicate.PredicateParser.parse(rule, loader);
        } catch (RuntimeException refused) {
            assertThrows(RuntimeException.class, () -> PredicateParser.parse(rule, loader), "Undertow refuses this rule, the copy reads it: " + rule);
            return false;
        }

        var ours = PredicateParser.parse(rule, loader);

        if (theirs == null) {
            assertEquals(null, ours, "Undertow reads nothing in this rule: " + rule);
            return false;
        }

        assertNotNull(ours, "the copy reads nothing in this rule: " + rule);
        assertEquals(theirs.toString(), ours.toString(), "text of " + rule);

        var exchange = exchange(method);
        var request = JsonProxyRequest.of(UndertowHttpExchange.of(exchange));

        boolean expected;
        try {
            expected = theirs.resolve(exchange);
        } catch (Throwable notOnTheDouble) {
            // secure() reads the connection, which the test double does not have: only its text is compared
            return true;
        }

        assertEquals(expected, ours.resolve(request), "result of " + rule + " on " + method);
        assertEquals(text(exchange.getAttachment(io.undertow.predicate.Predicate.PREDICATE_CONTEXT)), text(contextOf(request)), "predicate context after " + rule);
        return true;
    }

    @Test
    void rulesAreReadAndDecidedAsInUndertow() throws Exception {
        var read = new ArrayList<String>();
        var refused = new ArrayList<String>();

        for (var rule : RULES) {
            for (var method : List.of("GET", "POST", "PROPFIND")) {
                if (check(rule, method)) {
                    if (!read.contains(rule)) {
                        read.add(rule);
                    }
                } else if (!refused.contains(rule)) {
                    refused.add(rule);
                }
            }
        }

        // the list above must really exercise both sides: most rules valid, some refused
        assertTrue(read.size() >= 60, "only " + read.size() + " rules were read: " + read);
        assertTrue(refused.size() >= 8, "only " + refused.size() + " rules were refused: " + refused);
    }

    @Test
    void thePredicatesThatWereNotTakenAreRefused() {
        var loader = getClass().getClassLoader();

        for (var rule : List.of("max-content-size(10)", "min-content-size(10)", "request-larger-than(10)", "request-smaller-than(10)", "auth-required")) {
            // Undertow knows them
            assertNotNull(io.undertow.predicate.PredicateParser.parse(rule, loader), rule);
            // the copy does not: a rule that uses them is not loaded, so it grants nothing
            var e = assertThrows(IllegalArgumentException.class, () -> PredicateParser.parse(rule, loader), rule);
            assertTrue(e.getMessage().contains("no predicate named"), e.getMessage());
        }
    }

    @Test
    void thePredicateContextIsSharedWithTheAttributes() throws Exception {
        var request = JsonProxyRequest.of(UndertowHttpExchange.of(exchange("GET")));
        var loader = getClass().getClassLoader();

        assertTrue(PredicateParser.parse("path-template('/coll/{doc}')", loader).resolve(request));
        assertEquals("doc one", Predicate.context(request).get("doc"));
        // a later rule on the same request reads what an earlier one stored
        assertTrue(PredicateParser.parse("equals(${doc}, 'doc one')", loader).resolve(request));
    }

    @Test
    void theElevenPredicatesAreFound() {
        var loader = getClass().getClassLoader();
        var e = assertThrows(IllegalArgumentException.class, () -> PredicateParser.parse("nope()", loader));

        for (var name : List.of("path", "path-prefix", "path-suffix", "path-template", "method", "equals", "contains", "exists", "regex", "secure", "idempotent")) {
            assertTrue(e.getMessage().contains(name), name + " is missing from: " + e.getMessage());
        }
    }
}
