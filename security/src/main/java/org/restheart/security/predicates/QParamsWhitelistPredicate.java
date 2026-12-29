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

import com.google.common.collect.Sets;

import org.restheart.predicate.Predicate;
import org.restheart.predicate.PredicateBuilder;

/**
 * a predicate that resolve to true if all query parameters in the request are
 * in the specified whitelist
 */
public class QParamsWhitelistPredicate implements Predicate {
    private final Set<String> whitelist;

    public QParamsWhitelistPredicate(String[] whitelist) {
        this.whitelist = whitelist == null ? Sets.newHashSet() : Sets.newHashSet(whitelist);
    }

    @Override
    public boolean resolve(Request<?> request) {
        var qparamsInExchange = request.qparams();

        if (whitelist.isEmpty()) {
            return qparamsInExchange.isEmpty();
        } else {
            return qparamsInExchange == null
                    || qparamsInExchange.keySet().stream().allMatch(this.whitelist::contains);
        }
    }

    public static class Builder implements PredicateBuilder, EvaluationScope {
        /** Reads the request this listing cannot have yet, so it never discriminates in a catalog. */
        @Override
        public Scope scope() {
            return Scope.CALL;
        }

        @Override
        public String name() {
            return "qparams-whitelist";
        }

        @Override
        public Map<String, Class<?>> parameters() {
            return Collections.<String, Class<?>>singletonMap("whitelist", org.restheart.predicate.Argument[].class);
        }

        @Override
        public Set<String> requiredParameters() {
            return Collections.emptySet();
        }

        @Override
        public String defaultParameter() {
            return "whitelist";
        }

        @Override
        public Predicate build(final Map<String, Object> arguments) {
            // the arguments may have variables: see Argument
            return org.restheart.predicate.Argument.predicate(arguments, config -> {
                return new QParamsWhitelistPredicate((String[]) config.get("whitelist"));
            });
        }
    }
}
