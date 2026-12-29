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

import org.restheart.exchange.Request;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

import org.restheart.security.EvaluationScope;

import org.restheart.predicate.Predicate;
import org.restheart.predicate.PredicateBuilder;

/**
 * a predicate that resolve to true if the request contains a number of 'size' query parameters
 */
public class QParamsSizePredicate implements Predicate {
    private final int size;

    public QParamsSizePredicate(int size) {
        this.size = size;
    }

    @Override
    public boolean resolve(Request<?> request) {
        var qparamsInExchange = request.qparams();

        return (qparamsInExchange == null && this.size == 0) ||
                (qparamsInExchange != null && qparamsInExchange.keySet().size() == this.size);
    }

    public static class Builder implements PredicateBuilder, EvaluationScope {
        /** Reads the request this listing cannot have yet, so it never discriminates in a catalog. */
        @Override
        public Scope scope() {
            return Scope.CALL;
        }

        @Override
        public String name() {
            return "qparams-size";
        }

        @Override
        public Map<String, Class<?>> parameters() {
            return Collections.<String, Class<?>>singletonMap("size", org.restheart.predicate.Argument.class);
        }

        @Override
        public Set<String> requiredParameters() {
            return Collections.singleton("size");
        }

        @Override
        public String defaultParameter() {
            return "size";
        }

        @Override
        public Predicate build(final Map<String, Object> arguments) {
            // the arguments may have variables: see Argument
            return org.restheart.predicate.Argument.predicate(arguments, config -> {
                return new QParamsSizePredicate(Integer.valueOf((String) config.get("size")));
            });
        }
    }
}
