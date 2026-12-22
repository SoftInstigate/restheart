/*-
 * ========================LICENSE_START=================================
 * restheart-commons
 * %%
 * Copyright (C) 2019 - 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.handlers;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import java.util.Objects;

import org.restheart.path.PathMatcher;

import io.undertow.util.StatusCodes;

/**
 * Routes a request to the handler bound to its path: the one bound to exactly that path, else
 * the one bound to the longest prefix of it, else the one bound to "/". A request that matches
 * none gets a 404.
 *
 * <p>It is the router of RESTHeart, in place of Undertow's PathHandler, and decides as that one
 * does. It matches the relative path of the exchange and, before it calls the handler, moves the
 * matched part from the relative path to the resolved path: a router nested in a handler of
 * another router sees only what the outer one left.</p>
 */
public class PathRouter extends PipelinedHandler {
    private final PathMatcher<PipelinedHandler> pathMatcher = new PathMatcher<>();

    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        final var exchange = UndertowHttpExchange.undertow(httpExchange);
        final var match = pathMatcher.match(exchange.getRelativePath());

        if (match.getValue() == null) {
            exchange.setStatusCode(StatusCodes.NOT_FOUND);
            return;
        }

        exchange.setRelativePath(match.getRemaining());

        if (exchange.getResolvedPath().isEmpty()) {
            // first router: the resolved path is the matched part
            exchange.setResolvedPath(match.getMatched());
        } else {
            exchange.setResolvedPath(exchange.getResolvedPath() + match.getMatched());
        }

        match.getValue().handleRequest(httpExchange);
    }

    /**
     * Finds the handler a path is routed to, without handling a request.
     *
     * @param path the path to match
     * @return the match: its value is the handler, null if no handler is bound to the path
     */
    public PathMatcher.PathMatch<PipelinedHandler> match(final String path) {
        return pathMatcher.match(path);
    }

    /**
     * Binds a handler to a path and to every path under it. A path that does not start with "/"
     * gets one. Binding "/" sets the handler of the requests that match nothing else.
     *
     * @param path the prefix
     * @param handler the handler
     * @return this router
     */
    public synchronized PathRouter addPrefixPath(final String path, final PipelinedHandler handler) {
        Objects.requireNonNull(handler, "handler");
        pathMatcher.addPrefixPath(path, handler);
        return this;
    }

    /**
     * Binds a handler to exactly one path. An exact path wins over a prefix.
     *
     * @param path the path
     * @param handler the handler
     * @return this router
     */
    public synchronized PathRouter addExactPath(final String path, final PipelinedHandler handler) {
        Objects.requireNonNull(handler, "handler");
        pathMatcher.addExactPath(path, handler);
        return this;
    }

    public synchronized PathRouter removePrefixPath(final String path) {
        pathMatcher.removePrefixPath(path);
        return this;
    }

    public synchronized PathRouter removeExactPath(final String path) {
        pathMatcher.removeExactPath(path);
        return this;
    }

    public synchronized PathRouter clearPaths() {
        pathMatcher.clearPaths();
        return this;
    }

    public synchronized boolean containsPrefixPath(final String path) {
        return pathMatcher.getPathMatchesSet().contains(path);
    }

    public synchronized boolean containsExactPath(final String path) {
        return pathMatcher.getExactPathMatchesSet().contains(path);
    }
}
