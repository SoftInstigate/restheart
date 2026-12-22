/*-
 * ========================LICENSE_START=================================
 * restheart-security
 * %%
 * Copyright (C) 2018 - 2026 SoftInstigate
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
package org.restheart.security.predicates;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.restheart.http.InMemoryExchange;
import org.junit.jupiter.api.Test;
import org.restheart.security.utils.MongoUtils;

import org.restheart.predicate.PredicateParser;

public class QParamsPredicatesTest {
    @Test
    public void testQparamsSize() {
        var predicateT = PredicateParser.parse("qparams-size(2)", MongoUtils.class.getClassLoader());
        var predicateF = PredicateParser.parse("qparams-size(3)", MongoUtils.class.getClassLoader());

        var exchange = exchangeWithQParams("foo", "bar");

        assertTrue(predicateT.resolve(req(exchange)), "check positive predicate");
        assertFalse(predicateF.resolve(req(exchange)), "check negative predicate");

        var predicate0 = PredicateParser.parse("qparams-size(0)", MongoUtils.class.getClassLoader());

        var exchangeNQP = exchangeWithQParams();
        assertTrue(predicate0.resolve(req(exchangeNQP)), "check positive predicate");
        assertFalse(predicate0.resolve(req(exchange)), "check positive predicate");
    }

    @Test
    public void testQparamsContain() {
        var predicateT1 = PredicateParser.parse("qparams-contain(foo, bar)", MongoUtils.class.getClassLoader());
        var predicateT2 = PredicateParser.parse("qparams-contain(foo)", MongoUtils.class.getClassLoader());
        var predicateF1 = PredicateParser.parse("qparams-contain(other)", MongoUtils.class.getClassLoader());
        var predicateF2 = PredicateParser.parse("qparams-contain(foo, other)", MongoUtils.class.getClassLoader());

        var exchange = exchangeWithQParams("foo", "bar");

        assertTrue(predicateT1.resolve(req(exchange)), "check positive predicate");
        assertTrue(predicateT2.resolve(req(exchange)), "check positive predicate");
        assertFalse(predicateF1.resolve(req(exchange)), "check negative predicate");
        assertFalse(predicateF2.resolve(req(exchange)), "check negative predicate");
    }

    @Test
    public void testQparamsWhitelist() {
        var predicate = PredicateParser.parse("qparams-whitelist(foo, bar)", MongoUtils.class.getClassLoader());
        var predicateNOQP = PredicateParser.parse("qparams-whitelist()", MongoUtils.class.getClassLoader());

        var exchangeT1 = exchangeWithQParams("foo", "bar");
        var exchangeT2 = exchangeWithQParams();
        var exchangeF1 = exchangeWithQParams("other");
        var exchangeF2 = exchangeWithQParams("foo", "other");

        assertTrue(predicate.resolve(req(exchangeT1)), "check positive predicate");
        assertTrue(predicate.resolve(req(exchangeT2)), "check positive predicate");
        assertFalse(predicate.resolve(req(exchangeF1)), "check negative predicate");
        assertFalse(predicate.resolve(req(exchangeF2)), "check negative predicate");

        assertFalse(predicateNOQP.resolve(req(exchangeF1)), "check negative predicate");
    }

    @Test
    public void testQparamsBlacklist() {
        var predicate = PredicateParser.parse("qparams-blacklist(foo, bar)", MongoUtils.class.getClassLoader());

        var exchangeT1 = exchangeWithQParams("other", "another-other");
        var exchangeT2 = exchangeWithQParams();
        var exchangeF1 = exchangeWithQParams("other", "foo");
        var exchangeF2 = exchangeWithQParams("foo");

        assertTrue(predicate.resolve(req(exchangeT1)), "check positive predicate");
        assertTrue(predicate.resolve(req(exchangeT2)), "check positive predicate");
        assertFalse(predicate.resolve(req(exchangeF1)), "check negative predicate");
        assertFalse(predicate.resolve(req(exchangeF2)), "check negative predicate");
    }

    private InMemoryExchange exchangeWithQParams(String... qparams) {
        var queryString = String.join("&", java.util.Arrays.stream(qparams).map(p -> p + "=foo").toList());
        return new InMemoryExchange("GET", "/softinstigate/coll?" + queryString, null);
    }

    /** The request of an exchange: the one a test bound to it, otherwise a new one. */
    private static org.restheart.exchange.Request<?> req(InMemoryExchange exchange) {
        try {
            return org.restheart.exchange.ServiceRequest.of(exchange);
        } catch (IllegalStateException | NullPointerException notBound) {
            return org.restheart.exchange.ByteArrayRequest.init(exchange);
        }
    }
}
