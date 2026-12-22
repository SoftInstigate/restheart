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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.restheart.undertow.UndertowHttpExchange;
import org.restheart.undertow.UndertowHandlers;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.PathHandler;
import io.undertow.server.handlers.PathTemplateHandler;

/**
 * The routers of RESTHeart take the place of Undertow's PathHandler and PathTemplateHandler at the
 * point where every request enters. For the same bindings and the same request they must choose
 * the same handler, hand it the same relative and resolved path, and answer 404 to the same
 * requests.
 */
class RoutersAgreeWithUndertowTest {
    private static final List<String> PREFIXES = List.of("/", "/ping", "/api", "/api/v2", "/db", "db2", "/tokens/", "/a/b/c");

    private static final List<String> EXACT = List.of("/ping", "/health", "/api/v2/status", "/db/_size");

    private static final List<String> TEMPLATES = List.of("/{tenant}/coll", "/{tenant}/coll/{id}", "/fixed/{id}", "/files/*", "/plain");

    private static final List<String> PATHS = List.of("/", "", "/ping", "/ping/", "/ping/x", "/pingx", "/api", "/api/", "/api/v1/x", "/api/v2", "/api/v2/x",
        "/api/v2/status", "/api/v2/status/x", "/db", "/db/coll", "/db/coll/doc", "/db/_size", "/db2/coll", "/tokens", "/tokens/abc", "/a/b/c", "/a/b/c/d",
        "/a/b", "/health", "/health/x", "/nothing/here", "/acme/coll", "/acme/coll/42", "/acme/coll/42/x", "/fixed/7", "/files/a/b.txt", "/plain", "/plain/x");

    /** What a handler saw when the router called it. */
    private static HttpHandler recorder(String name, List<String> calls) {
        return exchange -> calls.add(name + " relative=" + exchange.getRelativePath() + " resolved=" + exchange.getResolvedPath());
    }

    private static HttpServerExchange exchange(String path) {
        var exchange = new HttpServerExchange(null);
        exchange.setRequestPath(path);
        exchange.setRelativePath(path);
        return exchange;
    }

    private static String outcome(HttpHandler router, String path, List<String> calls) throws Exception {
        calls.clear();
        var exchange = exchange(path);
        router.handleRequest(exchange);
        return calls + " status=" + exchange.getStatusCode() + " relative=" + exchange.getRelativePath() + " resolved=" + exchange.getResolvedPath();
    }

    @Test
    void prefixAndExactBindingsRouteAsInUndertow() throws Exception {
        var ourCalls = new ArrayList<String>();
        var theirCalls = new ArrayList<String>();
        var ours = new PathRouter();
        var theirs = new PathHandler();

        for (var p : PREFIXES) {
            ours.addPrefixPath(p, UndertowHandlers.of(recorder("prefix " + p, ourCalls)));
            theirs.addPrefixPath(p, recorder("prefix " + p, theirCalls));
        }
        for (var p : EXACT) {
            ours.addExactPath(p, UndertowHandlers.of(recorder("exact " + p, ourCalls)));
            theirs.addExactPath(p, recorder("exact " + p, theirCalls));
        }

        for (var path : PATHS) {
            assertEquals(outcome(theirs, path, theirCalls), outcome(UndertowHandlers.undertow(ours), path, ourCalls), "request to " + path);
        }

        for (var p : PREFIXES) {
            assertEquals(theirs.containsPrefixPath(p), ours.containsPrefixPath(p), "contains prefix " + p);
        }
        for (var p : EXACT) {
            assertEquals(theirs.containsExactPath(p), ours.containsExactPath(p), "contains exact " + p);
        }

        // unbinding: also "/", after which a request that matches nothing gets a 404
        for (var p : List.of("/api/v2", "/", "/tokens/")) {
            ours.removePrefixPath(p);
            theirs.removePrefixPath(p);
        }
        ours.removeExactPath("/health");
        theirs.removeExactPath("/health");

        for (var path : PATHS) {
            assertEquals(outcome(theirs, path, theirCalls), outcome(UndertowHandlers.undertow(ours), path, ourCalls), "request to " + path + " after unbinding");
        }
    }

    @Test
    void aRouterNestedInAnotherSeesWhatTheOuterOneLeft() throws Exception {
        var ourCalls = new ArrayList<String>();
        var theirCalls = new ArrayList<String>();

        var ourInner = new PathRouter().addPrefixPath("/coll", UndertowHandlers.of(recorder("coll", ourCalls))).addPrefixPath("/", UndertowHandlers.of(recorder("inner default", ourCalls)));
        var ours = new PathRouter().addPrefixPath("/api", ourInner).addPrefixPath("/", UndertowHandlers.of(recorder("outer default", ourCalls)));

        var theirInner = new PathHandler().addPrefixPath("/coll", recorder("coll", theirCalls)).addPrefixPath("/", recorder("inner default", theirCalls));
        var theirs = new PathHandler().addPrefixPath("/api", theirInner).addPrefixPath("/", recorder("outer default", theirCalls));

        for (var path : List.of("/api/coll/doc", "/api/coll", "/api/other", "/api", "/coll/doc", "/")) {
            assertEquals(outcome(theirs, path, theirCalls), outcome(UndertowHandlers.undertow(ours), path, ourCalls), "request to " + path);
        }
    }

    @Test
    void templatesRouteAsInUndertow() throws Exception {
        var ourCalls = new ArrayList<String>();
        var theirCalls = new ArrayList<String>();
        var ours = new PathTemplateRouter();
        // without the rewriting of the query parameters, as MongoService used it
        var theirs = new PathTemplateHandler(false);

        for (var t : TEMPLATES) {
            ours.add(t, UndertowHandlers.of(recorder("template " + t, ourCalls)));
            theirs.add(t, recorder("template " + t, theirCalls));
        }

        for (var path : PATHS) {
            assertEquals(outcome(theirs, path, theirCalls), outcome(UndertowHandlers.undertow(ours), path, ourCalls), "request to " + path);

            // the match left in the exchange: the template and the values of its parameters
            var theirExchange = exchange(path);
            theirs.handleRequest(theirExchange);
            var theirMatch = theirExchange.getAttachment(io.undertow.util.PathTemplateMatch.ATTACHMENT_KEY);

            var ourExchange = exchange(path);
            ours.handleRequest(UndertowHttpExchange.of(ourExchange));
            var ourMatch = (org.restheart.path.PathTemplateMatch) UndertowHttpExchange.of(ourExchange).attachments().get(PathTemplateRouter.PATH_TEMPLATE_MATCH);

            assertEquals(theirMatch == null, ourMatch == null, "a match is left for " + path);
            if (theirMatch != null) {
                assertEquals(theirMatch.getMatchedTemplate(), ourMatch.getMatchedTemplate(), "template for " + path);
                assertEquals(theirMatch.getParameters(), ourMatch.getParameters(), "parameters for " + path);
            }
        }

        ours.remove("/fixed/{id}");
        theirs.remove("/fixed/{id}");
        assertEquals(outcome(theirs, "/fixed/7", theirCalls), outcome(UndertowHandlers.undertow(ours), "/fixed/7", ourCalls));
    }

    @Test
    void aHandlerIsRequired() {
        assertThrows(RuntimeException.class, () -> new PathHandler().addPrefixPath("/x", null));
        assertThrows(NullPointerException.class, () -> new PathRouter().addPrefixPath("/x", null));
        assertThrows(NullPointerException.class, () -> new PathRouter().addExactPath("/x", null));
        assertThrows(NullPointerException.class, () -> new PathTemplateRouter().add("/x/{y}", null));
    }
}
