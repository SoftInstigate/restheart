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
package org.restheart.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.restheart.http.InMemoryExchange;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.Request;
import org.restheart.exchange.Response;
import org.restheart.exchange.UninitializedRequest;
import org.restheart.exchange.UninitializedResponse;
import org.restheart.plugins.security.AuthMechanism;


/**
 * RESTHeart's SecurityContext keeps the behaviour of Undertow's SecurityContextImpl: the order of
 * the mechanisms, what each outcome means, and how the status code of the challenges is chosen.
 */
class SecurityContextTest {
    private final List<String> calls = new ArrayList<>();

    private AuthMechanism mechanism(String name, AuthMechanism.Outcome outcome, AuthMechanism.Challenge challenge, Account account) {
        return new AuthMechanism() {
            @Override
            public Outcome authenticate(Request<?> request, SecurityContext sc) {
                calls.add(name);
                if (outcome == Outcome.AUTHENTICATED) {
                    sc.authenticationComplete(account, name, false);
                }
                return outcome;
            }

            @Override
            public Challenge sendChallenge(Request<?> request, Response<?> response, SecurityContext sc) {
                calls.add(name + ":challenge");
                return challenge;
            }

            @Override
            public String mechanismName() {
                return name;
            }
        };
    }

    /** The status code set on the exchange, -1 if none */
    private static final class Status {
        int code = -1;
    }

    private record Ctx(SecurityContext sc, Status response) {
    }

    private static Ctx context(AuthMechanism... mechanisms) {
        var exchange = new InMemoryExchange("GET", "/", null);
        var response = new Status();
        var sc = new SecurityContext(UninitializedRequest.of(exchange), UninitializedResponse.of(exchange), code -> response.code = code, () -> false);
        for (var m : mechanisms) {
            sc.addAuthenticationMechanism(m);
        }
        return new Ctx(sc, response);
    }

    private static final AuthMechanism.Challenge SENT_401 = new AuthMechanism.Challenge(true, 401);
    private static final AuthMechanism.Challenge SENT_200 = new AuthMechanism.Challenge(true, 200);
    private static final Account ALICE = new BaseAccount("alice", Set.of("user"));

    @Test
    void withNoCredentialsAndNoRequirementTheRequestProceeds() {
        var c = context(mechanism("a", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_401, null));
        var before = c.response().code;

        assertTrue(c.sc().authenticate());
        assertFalse(c.sc().isAuthenticated());
        assertEquals(List.of("a"), calls, "no challenge when authentication is not required");
        assertEquals(before, c.response().code);
    }

    @Test
    void theFirstMechanismThatAuthenticatesEndsTheAttempt() {
        var c = context(mechanism("a", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_401, null),
                mechanism("b", AuthMechanism.Outcome.AUTHENTICATED, SENT_401, ALICE),
                mechanism("c", AuthMechanism.Outcome.AUTHENTICATED, SENT_401, null));

        assertTrue(c.sc().authenticate());
        assertSame(ALICE, c.sc().account());
        assertEquals("b", c.sc().mechanismName());
        assertEquals(List.of("a", "b"), calls);
    }

    @Test
    void aFailureMakesAuthenticationRequiredAndSendsTheChallenges() {
        var c = context(mechanism("a", AuthMechanism.Outcome.NOT_AUTHENTICATED, SENT_401, null),
                mechanism("b", AuthMechanism.Outcome.AUTHENTICATED, AuthMechanism.Challenge.NOT_SENT, ALICE));

        assertFalse(c.sc().authenticate());
        assertNull(c.sc().account());
        assertEquals(List.of("a", "a:challenge", "b:challenge"), calls, "b is not tried after a failure, but asked for its challenge");
        assertEquals(401, c.response().code);
    }

    @Test
    void requiredWithNoChallengeSentIsForbidden() {
        var c = context(mechanism("a", AuthMechanism.Outcome.NOT_ATTEMPTED, AuthMechanism.Challenge.NOT_SENT, null));
        c.sc().requireAuthentication();

        assertFalse(c.sc().authenticate());
        assertEquals(403, c.response().code);
    }

    @Test
    void anOkChallengeGivesWayToTheNextStatus() {
        var c = context(mechanism("a", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_200, null),
                mechanism("b", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_401, null));
        c.sc().requireAuthentication();

        assertFalse(c.sc().authenticate());
        assertEquals(401, c.response().code);
    }

    @Test
    void onlyOkChallengesLeaveOk() {
        var c = context(mechanism("a", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_200, null));
        c.sc().requireAuthentication();

        assertFalse(c.sc().authenticate());
        assertEquals(200, c.response().code);
    }

    @Test
    void theFirstNonOkStatusWins() {
        var c = context(mechanism("a", AuthMechanism.Outcome.NOT_ATTEMPTED, new AuthMechanism.Challenge(true, 401), null),
                mechanism("b", AuthMechanism.Outcome.NOT_ATTEMPTED, new AuthMechanism.Challenge(true, 407), null));
        c.sc().requireAuthentication();

        assertFalse(c.sc().authenticate());
        assertEquals(401, c.response().code);
    }

    @Test
    void aListOfMechanismsIsUsedInItsOrder_andIsNotModifiedWhenAnotherMechanismIsAdded() {
        var shared = List.of(mechanism("a", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_401, null),
                mechanism("b", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_401, null));

        var first = context();
        first.sc().addAuthenticationMechanisms(shared);
        first.sc().addAuthenticationMechanism(mechanism("c", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_401, null));
        assertTrue(first.sc().authenticate());
        assertEquals(List.of("a", "b", "c"), calls);
        assertEquals(2, shared.size());

        // the same list, for the context of another request
        calls.clear();
        var second = context(mechanism("z", AuthMechanism.Outcome.NOT_ATTEMPTED, SENT_401, null));
        second.sc().addAuthenticationMechanisms(shared);
        assertTrue(second.sc().authenticate());
        assertEquals(List.of("z", "a", "b"), calls);
    }
}
