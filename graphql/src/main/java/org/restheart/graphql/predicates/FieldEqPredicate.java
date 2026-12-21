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
package org.restheart.graphql.predicates;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.apache.commons.jxpath.JXPathContext;
import org.bson.BsonValue;
import org.restheart.security.EvaluationScope;
import org.restheart.utils.BsonUtils;

import org.restheart.predicate.Predicate;
import org.restheart.predicate.PredicateBuilder;

/**
 * a predicate that resolve to true if the request contains the specified keys
 */
public class FieldEqPredicate implements PredicateOverJxPathCtx {
    private final String key;
    private final BsonValue value;

    public FieldEqPredicate(String key, String value) {
        if (key == null || value == null) {
            throw new IllegalArgumentException("field-eq predicate must specify the field and the value");
        }

        this.key = key;
        this.value = BsonUtils.parse(value);
    }

    @Override
    public boolean resolve(JXPathContext ctx) {
        var _v = BsonUtils.get(ctx, key);

        if (_v.isPresent()) {
            return this.value.equals(_v.get());
        } else {
            return false;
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
            return "field-eq";
        }

        @Override
        public Map<String, Class<?>> parameters() {
            var params = new HashMap<String, Class<?>>();
            params.put("field", String.class);
            params.put("value", String.class);
            return params;
        }

        @Override
        public Set<String> requiredParameters() {
            var params = new HashSet<String>();
            params.add("field");
            params.add("value");
            return params;
        }

        @Override
        public String defaultParameter() {
            return "field";
        }

        @Override
        public Predicate build(Map<String, Object> config) {
            return new FieldEqPredicate((String) config.get("field"), (String) config.get("value"));
        }
    }
}
