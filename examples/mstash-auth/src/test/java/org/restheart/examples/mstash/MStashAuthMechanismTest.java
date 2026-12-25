/*-
 * ========================LICENSE_START=================================
 * mstash-auth
 * %%
 * Copyright (C) 2026 RESTHeart contributors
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
package org.restheart.examples.mstash;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.restheart.configuration.ConfigurationException;
import org.restheart.exchange.UninitializedRequest;
import org.restheart.exchange.UninitializedResponse;
import org.restheart.http.HttpExchange;
import org.restheart.http.InMemoryExchange;
import org.restheart.security.JwtAccount;
import org.restheart.security.SecurityContext;

import com.sun.net.httpserver.HttpServer;

class MStashAuthMechanismTest {
    private HttpServer server;
    private MStashAuthMechanism mechanism;
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<String> body = new AtomicReference<>(
            "{\"active\":true,\"claims\":{\"uid\":\"user-1\",\"appId\":\"app-1\",\"role\":\"admin\"}}");
    private final AtomicReference<String> receivedToken = new AtomicReference<>();
    private final AtomicReference<String> receivedKey = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/auth/verify", exchange -> {
            calls.incrementAndGet();
            receivedToken.set(exchange.getRequestHeaders().getFirst("Authorization"));
            receivedKey.set(exchange.getRequestHeaders().getFirst("X-M-Stash-App"));
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            } catch (IOException ignored) {
                // The client may close early when the response is too large.
            }
        });
        server.start();
        mechanism = new MStashAuthMechanism(Map.of(
                "verification-url", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/auth/verify",
                "app-key", "pk_example",
                "app-id", "app-1"));
        mechanism.init();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private SecurityContext authenticate(String authorization) {
        var exchange = new InMemoryExchange("GET", "/", null);
        if (authorization != null) {
            exchange.requestHeaders().set("Authorization", authorization);
        }
        var request = UninitializedRequest.of(exchange);
        var response = UninitializedResponse.of(exchange);
        var context = new SecurityContext(request, response, exchange::status, () -> false);
        context.addAuthenticationMechanism(mechanism);
        context.authenticate();
        return context;
    }

    @Test
    void verifiesTheTokenAndUsesOnlyTheConfiguredRole() {
        var context = authenticate("Bearer token.example");

        assertTrue(context.isAuthenticated());
        assertEquals("Bearer token.example", receivedToken.get());
        assertEquals("pk_example", receivedKey.get());
        assertEquals("user-1", context.account().principal().getName());
        assertEquals(Set.of("mstash-user"), context.account().roles());
        var account = (JwtAccount) context.account();
        assertEquals("user-1", account.propertiesAsMap().get("uid"));
        assertEquals("app-1", account.propertiesAsMap().get("appId"));
        assertFalse(account.propertiesAsMap().containsKey("role"));
    }

    @Test
    void absentOrOtherCredentialsAreNotSentToMStash() {
        assertFalse(authenticate(null).isAuthenticated());
        assertFalse(authenticate("Basic example").isAuthenticated());
        assertEquals(0, calls.get());
    }

    @Test
    void rejectsInvalidTokensAndVerificationFailures() {
        assertFalse(authenticate("Bearer bad token").isAuthenticated());
        assertEquals(0, calls.get());

        status.set(403);
        assertFalse(authenticate("Bearer invalid").isAuthenticated());
        status.set(503);
        assertFalse(authenticate("Bearer token").isAuthenticated());
    }

    @Test
    void rejectsDuplicateAuthorizationHeaders() {
        var exchange = new InMemoryExchange("GET", "/", null);
        exchange.requestHeaders().add("Authorization", "Bearer first");
        exchange.requestHeaders().add("Authorization", "Bearer second");
        var context = new SecurityContext(UninitializedRequest.of(exchange),
                UninitializedResponse.of(exchange), exchange::status, () -> false);
        context.addAuthenticationMechanism(mechanism);

        assertFalse(context.authenticate());
        assertEquals(401, exchange.status());
        assertEquals(0, calls.get());
    }

    @Test
    void addsBearerChallengeWithoutDiscardingOtherChallenges() {
        var exchange = new InMemoryExchange("GET", "/", null);
        exchange.responseHeaders().add("WWW-Authenticate", "Basic realm=\"example\"");
        var context = new SecurityContext(UninitializedRequest.of(exchange), null,
                exchange::status, () -> false);
        context.addAuthenticationMechanism(mechanism);
        context.requireAuthentication();

        assertFalse(context.authenticate());
        assertEquals(401, exchange.status());
        assertEquals(List.of("Basic realm=\"example\"", "Bearer"),
                exchange.responseHeaders().all("WWW-Authenticate"));
    }

    @Test
    void failsExplicitlyWhenChallengeHeadersAreUnavailable() {
        var exchange = new InMemoryExchange("GET", "/", null);
        var noHeaders = (HttpExchange) Proxy.newProxyInstance(HttpExchange.class.getClassLoader(),
                new Class<?>[] { HttpExchange.class },
                (proxy, method, args) -> "responseHeaders".equals(method.getName())
                        ? null : method.invoke(exchange, args));

        var error = assertThrows(IllegalStateException.class,
                () -> mechanism.sendChallenge(UninitializedRequest.of(noHeaders), null, null));
        assertEquals("m-stash authentication challenge requires response headers", error.getMessage());
    }

    @Test
    void rejectsRedirectsAndAnUnavailableVerifier() {
        status.set(302);
        assertFalse(authenticate("Bearer token").isAuthenticated());
        server.stop(0);
        server = null;
        assertFalse(authenticate("Bearer token").isAuthenticated());
    }

    @Test
    void rejectsInactiveWrongAppAndMalformedResponses() {
        for (String response : new String[] {
                "{\"active\":false,\"claims\":{\"uid\":\"user-1\",\"appId\":\"app-1\"}}",
                "{\"active\":true,\"claims\":{\"uid\":\"user-1\",\"appId\":\"other\"}}",
                "{\"active\":true,\"claims\":{\"uid\":\"user-1\"}}",
                "{\"active\":\"true\",\"claims\":{\"uid\":\"user-1\",\"appId\":\"app-1\"}}",
                "{\"active\":true,\"claims\":{\"uid\":\"user-1\",\"appId\":null}}",
                "{\"active\":true,\"claims\":{\"uid\":123,\"appId\":\"app-1\"}}",
                "{\"active\":true,\"claims\":{\"uid\":\"\",\"appId\":\"app-1\"}}",
                "null",
                "not json",
                "x".repeat(17 * 1024)
        }) {
            body.set(response);
            var context = authenticate("Bearer token");
            assertFalse(context.isAuthenticated(), response);
            assertNull(context.account());
        }
    }

    @Test
    void acceptsTheVerifierBoundAppWhenNoAppIdIsConfigured() throws Exception {
        mechanism = new MStashAuthMechanism(Map.of(
                "verification-url", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/auth/verify",
                "app-key", "pk_example"));
        mechanism.init();
        assertTrue(authenticate("Bearer token").isAuthenticated());
        assertEquals("pk_example", receivedKey.get());

        body.set("{\"active\":true,\"claims\":{\"uid\":\"user-1\"}}");
        assertFalse(authenticate("Bearer token").isAuthenticated());
    }

    @Test
    void rejectsUnsafeOrIncompleteConfiguration() {
        var nonTls = new MStashAuthMechanism(Map.of(
                "verification-url", "http://example.com/v1/auth/verify",
                "app-key", "pk_example", "app-id", "app-1"));
        assertThrows(ConfigurationException.class, nonTls::init);
        var emptyApp = new MStashAuthMechanism(Map.of(
                "verification-url", "https://example.com/v1/auth/verify",
                "app-key", "pk_example", "app-id", ""));
        assertThrows(ConfigurationException.class, emptyApp::init);
        var invalidKey = new MStashAuthMechanism(Map.of(
                "verification-url", "https://example.com/v1/auth/verify",
                "app-key", "pk bad", "app-id", "app-1"));
        assertThrows(ConfigurationException.class, invalidKey::init);
    }
}
