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

import org.restheart.exchange.Request;
import org.restheart.exchange.Response;
import org.restheart.security.SecurityContext;
import org.restheart.logging.RequestPhaseContext;
import org.restheart.logging.RequestPhaseContext.Phase;
import org.restheart.plugins.security.AuthMechanism;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * log the wapped AuthenticatorMechanism outcomes and makes sure that it can't
 * fail the whole authetication process if it doesn't authenticate the request.
 *
 * when multiple AuthenticatorMechanism are defined, the standard undertow
 * authentication process is:
 *
 * As an in-bound request is received the authenticate method is called on each
 * mechanism in turn until one of the following occurs: <br>
 * - A mechanism successfully authenticates the incoming request. <br>
 * - A mechanism attempts but fails to authenticate the request. <br>
 * - The list of mechanisms is exhausted.
 *
 * * See
 * http://undertow.io/javadoc/2.0.x/io/undertow/security/api/AuthenticationMechanism.html
 *
 * The restheart-security process is:
 *
 * As an in-bound request is received the authenticate method is called on each
 * mechanism in turn until one of the following occurs: <br>
 * - A mechanism successfully authenticates the incoming request. <br>
 * - The list of mechanisms is exhausted. <br>
 *
 * this is achieved avoiding the wrapper AuthenticationMechanism to return
 * NOT_AUTHENTICATED replacing the return value with NOT_ATTEMPTED
 *
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class AuthenticatorMechanismWrapper implements AuthMechanism {
    private static final Logger LOGGER = LoggerFactory.getLogger(AuthenticatorMechanismWrapper.class);

    private final AuthMechanism wrapped;

    public AuthenticatorMechanismWrapper(AuthMechanism wrapped) {
        this.wrapped = wrapped;
    }

    @Override
    public Outcome authenticate(final Request<?> request, final SecurityContext securityContext) {
        // This runs for each mechanism on each request: what only the logs need is computed only when it is logged.
        final boolean debug = LOGGER.isDebugEnabled();
        final long authenticateStartTime = System.currentTimeMillis();

        RequestPhaseContext.phase(Phase.ITEM);
        if (debug) {
            LOGGER.debug("AUTH: {} ({})", wrapped.mechanismName(), wrapped.getClass().getSimpleName());
        }

        try {
            final var outcome = wrapped.authenticate(request, securityContext);

            RequestPhaseContext.phase(Phase.SUBITEM);
            if (debug && outcome != null) {
                final var authenticateDuration = System.currentTimeMillis() - authenticateStartTime;
                switch (outcome) {
                    case NOT_AUTHENTICATED -> LOGGER.debug("NOT_AUTHENTICATED → NOT_ATTEMPTED ({}ms)", authenticateDuration);
                    case AUTHENTICATED -> LOGGER.debug("✓ AUTHENTICATED as '{}' ({}ms)", securityContext.account().principal().getName(), authenticateDuration);
                    case NOT_ATTEMPTED -> LOGGER.debug("NOT_ATTEMPTED ({}ms)", authenticateDuration);
                }
            }

            return outcome == Outcome.NOT_AUTHENTICATED ? Outcome.NOT_ATTEMPTED : outcome;
        } catch (Exception ex) {
            RequestPhaseContext.phase(Phase.SUBITEM);
            LOGGER.error("Error in authentication mechanism {} ({}) for {} {} after {}ms",
                    wrapped.mechanismName(), wrapped.getClass().getSimpleName(), request.methodName(), request.path(),
                    System.currentTimeMillis() - authenticateStartTime, ex);
            throw ex;
        }
    }

    @Override
    public Challenge sendChallenge(final Request<?> request, final Response<?> response, final SecurityContext securityContext) {
        final long challengeStartTime = System.currentTimeMillis();

        try {
            return wrapped.sendChallenge(request, response, securityContext);
        } catch (Exception ex) {
            LOGGER.error("Error sending challenge for mechanism {} ({}) for {} {} after {}ms",
                    wrapped.mechanismName(), wrapped.getClass().getSimpleName(), request.methodName(), request.path(),
                    System.currentTimeMillis() - challengeStartTime, ex);
            throw ex;
        }
    }

    @Override
    public String mechanismName() {
        return wrapped.mechanismName();
    }
}
