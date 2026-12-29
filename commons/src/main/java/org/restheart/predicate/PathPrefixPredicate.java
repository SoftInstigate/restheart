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
 * Taken from Undertow 2.4.4.Final, io.undertow.predicate.PathPrefixPredicate.
 * Changes:
 * - moved to the package org.restheart.predicate
 * - resolve takes an org.restheart.exchange.Request in place of an HttpServerExchange
 * - UndertowLogger.PREDICATE_LOGGER replaced by SLF4J
 * - reads Request.getPath(), the whole request path, in place of the relative path of the Undertow exchange: RESTHeart always evaluated its rules on the whole path
 * - the predicate context is kept in the attached parameter "predicate-context" of the request, through Predicate.context(Request), in place of the attachment PREDICATE_CONTEXT of the Undertow exchange
 */
package org.restheart.predicate;

import org.restheart.exchange.Request;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.restheart.path.PathMatcher;

/**
 * @author Stuart Douglas
 */
public class PathPrefixPredicate implements Predicate {

    public static final String PREFIX_MATCH_RECORD = "PREFIX_MATCH_RECORD";
    private final PathMatcher<Boolean> pathMatcher;
    private static final Logger LOGGER = LoggerFactory.getLogger(PathPrefixPredicate.class);
    private static final boolean traceEnabled;

    static {
        traceEnabled = LOGGER.isTraceEnabled();
    }

    PathPrefixPredicate(final String... paths) {
        PathMatcher<Boolean> matcher = new PathMatcher<>();
        for (String path : paths) {
            if (!path.startsWith("/")) {
                matcher.addPrefixPath("/" + path, Boolean.TRUE);
            } else {
                matcher.addPrefixPath(path, Boolean.TRUE);
            }
        }
        this.pathMatcher = matcher;
    }

    @Override
    public boolean resolve(final Request<?> value) {
        final String relativePath = value.path();
        PathMatcher.PathMatch<Boolean> result = pathMatcher.match(relativePath);

        boolean matches = Boolean.TRUE.equals(result.getValue());

        if (traceEnabled) {
            LOGGER.trace("Path prefix(s) [{}] {} input [{}] for {}.", pathMatcher.getPathMatchesSet().stream().collect(Collectors.joining(", ")), (matches ? "MATCH" : "DO NOT MATCH" ), relativePath, value);
        }
        if (matches) {
            Map<String, Object> context = Predicate.context(value);
            if (traceEnabled && result.getRemaining().length() > 0) {
                LOGGER.trace("Storing \"remaining\" string of [{}] for {}.", result.getRemaining(), value);
            }
            context.put("remaining", result.getRemaining());
            final PathPrefixMatchRecord transformer = new PathPrefixMatchRecord();
            transformer.setRemaining(result.getRemaining());
            transformer.setPrefix(result.getMatched());
            context.put(PREFIX_MATCH_RECORD, transformer);
        }
        return matches;
    }

    public String toString() {
        Set<String> matches = pathMatcher.getPathMatchesSet();
        if (matches.size() == 1) {
            return "path-prefix( '" + matches.toArray()[0] + "' )";
        } else {
            return "path-prefix( { '" + matches.stream().collect(Collectors.joining("', '")) + "' } )";
        }
    }

    public static class Builder implements PredicateBuilder {

        @Override
        public String name() {
            return "path-prefix";
        }

        @Override
        public Map<String, Class<?>> parameters() {
            return Collections.<String, Class<?>>singletonMap("path", org.restheart.predicate.Argument[].class);
        }

        @Override
        public Set<String> requiredParameters() {
            return Collections.singleton("path");
        }

        @Override
        public String defaultParameter() {
            return "path";
        }

        @Override
        public Predicate build(final Map<String, Object> arguments) {
            // the arguments may have variables: see Argument
            return org.restheart.predicate.Argument.predicate(arguments, config -> {
                String[] path = (String[]) config.get("path");
                return new PathPrefixPredicate(path);
            });
        }
    }

    public static class PathPrefixMatchRecord {

        private String prefix;
        private String remaining;
        private boolean overWritten;

        public void setPrefix(final String prefix) {
            this.prefix = prefix;
        }

        public void setRemaining(final String remaining) {
            this.remaining = remaining;
        }

        public void overWritten() {
            this.overWritten = true;
        }

        public boolean isOverWritten() {
            return this.overWritten;
        }

        public String getPrefix() {
            return prefix;
        }

        public String getRemaining() {
            return remaining;
        }

    }
}
