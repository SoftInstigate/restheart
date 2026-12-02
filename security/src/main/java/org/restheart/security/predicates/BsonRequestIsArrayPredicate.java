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

import java.util.Collections;
import java.util.Map;
import java.util.Set;

import org.restheart.exchange.Request;
import org.restheart.security.AclBody;
import org.restheart.security.EvaluationScope;

import io.undertow.predicate.Predicate;
import io.undertow.predicate.PredicateBuilder;
import io.undertow.server.HttpServerExchange;

/**
 * {@code bson-request-is-array()}: {@code true} when the request body is an array, a bulk write
 * (#847). It reads the whole body, also while a bulk POST is evaluated element by element, so a
 * permission can grant or refuse bulk writes explicitly:
 *
 * <pre>
 * path('/orders') and method(POST) and not bson-request-is-array()
 * </pre>
 */
public class BsonRequestIsArrayPredicate implements Predicate {
    @Override
    public boolean resolve(HttpServerExchange exchange) {
        var content = AclBody.whole(Request.of(exchange));
        return content != null && content.isArray();
    }

    public static class Builder implements PredicateBuilder, EvaluationScope {
        /** Reads the request this listing cannot have yet, so it never discriminates in a catalog. */
        @Override
        public Scope scope() {
            return Scope.CALL;
        }

        @Override
        public String name() {
            return "bson-request-is-array";
        }

        @Override
        public Map<String, Class<?>> parameters() {
            return Collections.emptyMap();
        }

        @Override
        public Set<String> requiredParameters() {
            return Collections.emptySet();
        }

        @Override
        public String defaultParameter() {
            return null;
        }

        @Override
        public Predicate build(Map<String, Object> config) {
            return new BsonRequestIsArrayPredicate();
        }
    }
}
