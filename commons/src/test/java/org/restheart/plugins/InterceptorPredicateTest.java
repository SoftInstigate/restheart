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
package org.restheart.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.ByteArrayResponse;
import org.restheart.http.InMemoryExchange;

/** The predicate an interceptor declares to say which requests it applies to. */
class InterceptorPredicateTest {
    private static final ClassLoader LOADER = InterceptorPredicateTest.class.getClassLoader();

    private static ByteArrayRequest request(final String method, final String uri) {
        return ByteArrayRequest.init(new InMemoryExchange(method, uri, null));
    }

    @RegisterPlugin(name = "notes", description = "applies to the reads of the notes", interceptPoint = InterceptPoint.RESPONSE,
            predicate = "method(GET) and path-prefix('/notes')")
    static class OnNotes implements ByteArrayInterceptor {
        @Override
        public void handle(final ByteArrayRequest request, final ByteArrayResponse response) {
            // nothing to do
        }
    }

    @RegisterPlugin(name = "all", description = "declares no predicate")
    static class OnAll implements ByteArrayInterceptor {
        @Override
        public void handle(final ByteArrayRequest request, final ByteArrayResponse response) {
            // nothing to do
        }
    }

    @RegisterPlugin(name = "wrong", description = "its predicate does not parse", predicate = "method(GET and")
    static class Wrong implements ByteArrayInterceptor {
        @Override
        public void handle(final ByteArrayRequest request, final ByteArrayResponse response) {
            // nothing to do
        }
    }

    @Test
    void thePredicateOfTheAnnotationSaysWhichRequestsTheInterceptorAppliesTo() {
        final var interceptor = new OnNotes();
        final var predicate = interceptor.predicate();

        assertEquals("method(GET) and path-prefix('/notes')", predicate.text());
        assertTrue(predicate.test(request("GET", "/notes/1")));
        assertFalse(predicate.test(request("POST", "/notes")), "another method");
        assertFalse(predicate.test(request("GET", "/other")), "another path");
        assertSame(predicate, new OnNotes().predicate(), "read once for the class");
        assertTrue(interceptor.resolve(request("POST", "/other"), null), "resolve() says yes when it is not written: the predicate decides");
    }

    @Test
    void anInterceptorWithNoPredicateIsAskedAboutEveryRequest() {
        assertSame(InterceptorPredicate.NONE, new OnAll().predicate());
        assertNull(InterceptorPredicate.NONE.text());
        assertTrue(InterceptorPredicate.NONE.test(request("DELETE", "/anything")));
        assertSame(InterceptorPredicate.NONE, InterceptorPredicate.of(" ", InterceptPoint.RESPONSE, LOADER));
        assertSame(InterceptorPredicate.NONE, InterceptorPredicate.of(null, InterceptPoint.RESPONSE, LOADER));
    }

    @Test
    void aPredicateThatDoesNotParseIsRefused() {
        final var refused = assertThrows(IllegalArgumentException.class, () -> new Wrong().predicate());
        assertTrue(refused.getMessage().contains("method(GET and"), refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> InterceptorPredicate.of("no-such-predicate(1)", InterceptPoint.RESPONSE, LOADER));
    }

    /** The user is known after the authentication: before it the variable would never have a value. */
    @Test
    void aPredicateWithTheUserIsRefusedForAnInterceptorThatRunsBeforeTheAuthentication() {
        final var predicate = "path-prefix('/notes') and equals(@user.role, 'editor')";
        for (final var point : new InterceptPoint[]{InterceptPoint.REQUEST_BEFORE_AUTH, InterceptPoint.REQUEST_BEFORE_EXCHANGE_INIT}) {
            final var refused = assertThrows(IllegalArgumentException.class, () -> InterceptorPredicate.of(predicate, point, LOADER));
            assertTrue(refused.getMessage().contains("@user.role"), refused.getMessage());
        }
        for (final var point : new InterceptPoint[]{InterceptPoint.REQUEST_AFTER_AUTH, InterceptPoint.RESPONSE, InterceptPoint.RESPONSE_ASYNC}) {
            assertEquals(predicate, InterceptorPredicate.of(predicate, point, LOADER).text());
        }
        // the name of a variable inside quotes is text
        assertEquals("equals('@user', 'x')", InterceptorPredicate.of("equals('@user', 'x')", InterceptPoint.REQUEST_BEFORE_AUTH, LOADER).text());
    }
}
