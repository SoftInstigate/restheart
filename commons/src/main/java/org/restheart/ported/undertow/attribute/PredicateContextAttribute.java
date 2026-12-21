/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2014 Red Hat, Inc., and individual contributors
 * as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

/*
 * Modified by SoftInstigate for RESTHeart.
 * Taken from Undertow 2.4.4.Final, io.undertow.attribute.PredicateContextAttribute.
 * Changes:
 * - moved to the package org.restheart.ported.undertow.attribute
 * - readAttribute takes an org.restheart.exchange.Request in place of an HttpServerExchange
 * - writeAttribute removed: the attributes are read-only
 * - the predicate context is read from the attached parameter "predicate-context" of the request, in place of the attachment Predicate.PREDICATE_CONTEXT of the Undertow exchange
 */
package org.restheart.ported.undertow.attribute;

import org.restheart.exchange.Request;

import java.util.Map;

/**
 * @author Stuart Douglas
 */
public class PredicateContextAttribute implements ExchangeAttribute {

    /**
     * The name of the attached parameter of the request that holds the predicate context: a
     * {@code Map<String, Object>} of the values the predicates of a rule collect, such as the
     * parameters of a path template.
     */
    public static final String PREDICATE_CONTEXT = "predicate-context";

    private final String name;

    public PredicateContextAttribute(final String name) {
        this.name = name;
    }

    @Override
    public String readAttribute(final Request<?> request) {
        Map<String, Object> params = request.attachedParams();
        @SuppressWarnings("unchecked")
        Map<String, Object> context = params == null ? null : (Map<String, Object>) params.get(PREDICATE_CONTEXT);
        if (context != null) {
            Object object = context.get(name);
            return object == null ? null : object.toString();
        }
        return null;
    }

    @Override
    public String toString() {
        return "${" + name + "}";
    }

    public static final class Builder implements ExchangeAttributeBuilder {

        @Override
        public String name() {
            return "Predicate context variable";
        }

        @Override
        public ExchangeAttribute build(final String token) {
            if (token.startsWith("${") && token.endsWith("}") && token.length() > 3) {
                return new PredicateContextAttribute(token.substring(2, token.length() - 1));
            } else if (token.startsWith("$")) {
                return new PredicateContextAttribute(token.substring(1, token.length()));
            }
            return null;
        }

        @Override
        public int priority() {
            return 0;
        }
    }
}
