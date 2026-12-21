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
 * Taken from Undertow 2.4.4.Final, io.undertow.predicate.Predicate.
 * Changes:
 * - moved to the package org.restheart.predicate
 * - resolve takes an org.restheart.exchange.Request in place of an HttpServerExchange
 * - PREDICATE_CONTEXT is the name of an attached parameter of the request, a String, in place of an AttachmentKey of the Undertow exchange
 * - context(Request) added: it returns the predicate context of a request and creates it when missing
 */
package org.restheart.predicate;

import org.restheart.exchange.Request;

import java.util.Map;
import java.util.TreeMap;

import org.restheart.attribute.PredicateContextAttribute;

/**
 * A predicate.
 *
 * This is mainly used by handlers as a way to decide if a request should have certain
 * processing applied, based on the given conditions.
 *
 * @author Stuart Douglas
 */
public interface Predicate {

    /**
     * Attachment key that can be used to store additional predicate context that allows the predicates to store
     * additional information. For example a predicate that matches on a regular expression can place additional
     * information about match groups into the predicate context.
     *
     * Predicates must not rely on this attachment being present, it will only be present if the predicate is being
     * used in a situation where this information may be required by later handlers.
     *
     */
    /**
     * The name of the attached parameter of the request that holds the predicate context: the
     * values the predicates of a rule collect while they are evaluated, such as the parameters of
     * a path template, the groups of a regular expression and the rest of a prefix match.
     */
    String PREDICATE_CONTEXT = PredicateContextAttribute.PREDICATE_CONTEXT;

    /**
     * Returns the predicate context of a request, creating it if the request has none.
     *
     * @param request the request
     * @return the predicate context, never null
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> context(final Request<?> request) {
        final Map<String, Object> params = request.attachedParams();
        Map<String, Object> context = params == null ? null : (Map<String, Object>) params.get(PREDICATE_CONTEXT);
        if (context == null) {
            context = new TreeMap<>();
            // a request that cannot hold attached parameters gets a context that lasts one evaluation
            if (params != null) {
                params.put(PREDICATE_CONTEXT, context);
            }
        }
        return context;
    }

    boolean resolve(Request<?> value);

}
