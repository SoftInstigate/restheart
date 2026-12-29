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

import java.util.Map;
import java.util.Set;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.restheart.exchange.BsonRequest;
import org.restheart.security.AclBody;
import org.restheart.exchange.Request;
import org.restheart.security.EvaluationScope;
import org.restheart.security.AclVarsInterpolator;
import org.restheart.utils.BsonUtils;
import org.restheart.predicate.Predicate;
import org.restheart.predicate.PredicateBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * a predicate that resolve to true if the request content is bson and
 * the property 'key' (can use the dot notation) is an array that is a subset of 'values'
 */
public class BsonRequestArrayIsSubsetPredicate implements Predicate {
    private static final Logger LOGGER = LoggerFactory.getLogger(BsonRequestArrayContainsPredicate.class);

    private final String key;
    private final BsonArray values;

    public BsonRequestArrayIsSubsetPredicate(String key, String[] values) {
        if (key == null || values == null) {
            throw new IllegalArgumentException("bson-request-array-is-subset predicate must specify key and array");
        }

        this.key = key;
        this.values = new BsonArray();

        for (var value : values) {
            try {
                // the quotes of the value come back from the placeholders of the ACL parser
                this.values.add(BsonUtils.parse(AclVarsInterpolator.restoreQuotes(value)));
            } catch (Throwable t) {
                throw new IllegalArgumentException(value + " is not a valid bson value");
            }
        }
    }

    @Override
    public boolean resolve(Request<?> request) {
        var _request = request;

        if (_request == null) {
            LOGGER.warn("bson-request-array-is-subset predicate invkoed on null BsonRequest");
            return false;
        }

        if (_request instanceof BsonRequest bsonRequest) {
            if (AclBody.content(bsonRequest) == null) {
                LOGGER.warn("bson-request-array-is-subset predicate invoked on a BsonRequest with null content");
                return false;
            }

            if (AclBody.content(bsonRequest) instanceof BsonDocument contentDoc) {
                var _values = BsonUtils.get(contentDoc, this.key);

                if (_values.isPresent()) {
                    var values = _values.get();

                    if (values.isArray()) {
                        return this.values.containsAll(values.asArray());
                    } else {
                        return false;
                    }
                } else {
                    return false;
                }
            } else {
                LOGGER.warn("bson-request-array-is-subset predicate invoked on a BsonRequest with content {}, it requires a BsonDocument", AclBody.content(bsonRequest).getClass().getSimpleName());
                return false;
            }

        } else {
            LOGGER.warn("bson-request-array-is-subset predicate not invoked on a BsonRequest");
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
            return "bson-request-array-is-subset";
        }

        @Override
        public Map<String, Class<?>> parameters() {
            var params = Maps.<String, Class<?>>newHashMap();
            params.put("key", org.restheart.predicate.Argument.class);
            params.put("values", org.restheart.predicate.Argument[].class);
            return params;
        }

        @Override
        public Set<String> requiredParameters() {
            return Sets.newHashSet("key", "values");
        }

        @Override
        public String defaultParameter() {
            return "key";
        }

        @Override
        public Predicate build(final Map<String, Object> arguments) {
            // the arguments may have variables: see Argument
            return org.restheart.predicate.Argument.predicate(arguments, config -> {
                return new BsonRequestArrayIsSubsetPredicate((String) config.get("key"), (String[]) config.get("values"));
            });
        }
    }
}
