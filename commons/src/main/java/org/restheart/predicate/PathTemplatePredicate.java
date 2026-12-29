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
 * Taken from Undertow 2.4.4.Final, io.undertow.predicate.PathTemplatePredicate.
 * Changes:
 * - moved to the package org.restheart.predicate
 * - resolve takes an org.restheart.exchange.Request in place of an HttpServerExchange
 * - UndertowLogger.PREDICATE_LOGGER replaced by SLF4J
 * - the predicate context is kept in the attached parameter "predicate-context" of the request, through Predicate.context(Request), in place of the attachment PREDICATE_CONTEXT of the Undertow exchange
 */
package org.restheart.predicate;

import org.restheart.exchange.Request;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.restheart.attribute.ExchangeAttribute;
import org.restheart.attribute.ExchangeAttributes;
import org.restheart.path.PathTemplate;

/**
 * @author Stuart Douglas
 */
public class PathTemplatePredicate implements Predicate {

    private final ExchangeAttribute attribute;
    private final String template;
    private final PathTemplate value;
    private static final Logger LOGGER = LoggerFactory.getLogger(PathTemplatePredicate.class);
    private static final boolean traceEnabled;

    static {
        traceEnabled = LOGGER.isTraceEnabled();
    }

    public PathTemplatePredicate(final String template, final ExchangeAttribute attribute) {
        this.attribute = attribute;
        this.template = template;
        this.value = PathTemplate.create(template);
    }

    @Override
    public boolean resolve(final Request<?> exchange) {
        final Map<String, String> params = new HashMap<>();
        String path = attribute.readAttribute(exchange);
        if (path == null) {
            return false;
        }
        boolean result = this.value.matches(path, params);
        if (traceEnabled) {
            LOGGER.trace("Path template [{}] {} input [{}] for {}.", template, (result ? "MATCHES" : "DOES NOT MATCH" ), path, exchange);
        }
        if (result) {
            Map<String, Object> context = Predicate.context(exchange);
            if (traceEnabled) {
                params.entrySet().forEach(param -> LOGGER.trace("Storing template match [{}={}] for {}.", param.getKey(), param.getValue(), exchange));
            }
            context.putAll(params);
        }
        return result;
    }

    public String toString() {
        if (attribute == ExchangeAttributes.relativePath()) {
            return "path-template( '" + template + "' )";
        } else {
            return "path-template( value='" + template + "', match='" + attribute.toString() + "' )";
        }
    }

    public static class Builder implements PredicateBuilder {

        @Override
        public String name() {
            return "path-template";
        }

        @Override
        public Map<String, Class<?>> parameters() {
            final Map<String, Class<?>> params = new HashMap<>();
            params.put("value", org.restheart.predicate.Argument.class);
            params.put("match", ExchangeAttribute.class);
            return params;
        }

        @Override
        public Set<String> requiredParameters() {
            final Set<String> params = new HashSet<>();
            params.add("value");
            return params;
        }

        @Override
        public String defaultParameter() {
            return "value";
        }

        @Override
        public Predicate build(final Map<String, Object> arguments) {
            // the arguments may have variables: see Argument
            return org.restheart.predicate.Argument.predicate(arguments, config -> {
                ExchangeAttribute match = (ExchangeAttribute) config.get("match");
                if (match == null) {
                    match = ExchangeAttributes.relativePath();
                }
                String value = (String) config.get("value");
                return new PathTemplatePredicate(value, match);
            });
        }
    }

}
