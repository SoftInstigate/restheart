/*-
 * ========================LICENSE_START=================================
 * restheart-core
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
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
package org.restheart.security.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.Request;
import org.restheart.exchange.Response;
import org.restheart.http.InMemoryExchange;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.security.AuthMechanism;
import org.restheart.security.SecurityContext;

/** The wrapper adds the logs to a mechanism, and nothing else: its outcomes, its challenge and its errors are those of the mechanism. */
public class AuthenticatorMechanismWrapperTest {
    @RegisterPlugin(name = "testMechanism", description = "a mechanism for the test")
    static class Mechanism implements AuthMechanism {
        private final Outcome outcome;
        int calls;

        Mechanism(final Outcome outcome) {
            this.outcome = outcome;
        }

        @Override
        public Outcome authenticate(final Request<?> request, final SecurityContext securityContext) {
            calls++;
            if (outcome == null) {
                throw new IllegalStateException("the mechanism failed");
            }
            return outcome;
        }

        @Override
        public Challenge sendChallenge(final Request<?> request, final Response<?> response, final SecurityContext securityContext) {
            return new Challenge(true, 401);
        }
    }

    @Test
    public void authenticatedAndNotAttemptedAreThoseOfTheMechanism() {
        for (final var outcome : new AuthMechanism.Outcome[] {AuthMechanism.Outcome.AUTHENTICATED, AuthMechanism.Outcome.NOT_ATTEMPTED}) {
            final var mechanism = new Mechanism(outcome);
            // the account is read only for the debug log, which is off in the tests
            assertEquals(outcome, new AuthenticatorMechanismWrapper(mechanism).authenticate(null, null));
            assertEquals(1, mechanism.calls);
        }
    }

    @Test
    public void notAuthenticatedBecomesNotAttempted_soThatTheNextMechanismCanTry() {
        assertEquals(AuthMechanism.Outcome.NOT_ATTEMPTED,
                new AuthenticatorMechanismWrapper(new Mechanism(AuthMechanism.Outcome.NOT_AUTHENTICATED)).authenticate(null, null));
    }

    @Test
    public void theNameAndTheChallengeAreThoseOfTheMechanism() {
        final var mechanism = new Mechanism(AuthMechanism.Outcome.NOT_ATTEMPTED);
        final var wrapper = new AuthenticatorMechanismWrapper(mechanism);
        assertEquals("testMechanism", wrapper.mechanismName());
        assertEquals(new AuthMechanism.Challenge(true, 401), wrapper.sendChallenge(null, null, null));
    }

    @Test
    public void anErrorOfTheMechanismIsThrownAsItIs() {
        final var request = ByteArrayRequest.init(new InMemoryExchange("GET", "/secret", null));
        final var wrapper = new AuthenticatorMechanismWrapper(new Mechanism(null));
        final var thrown = assertThrows(IllegalStateException.class, () -> wrapper.authenticate(request, null));
        assertSame("the mechanism failed", thrown.getMessage());
    }
}
