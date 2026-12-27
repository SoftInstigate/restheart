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
 * Modified by SoftInstigate: a port of io.undertow.security.impl.SecurityContextImpl and
 * AbstractSecurityContext from Undertow 2.4.4.Final, without notifications, programmatic login,
 * identity manager and security manager checks, on the account and mechanism types of RESTHeart.
 * The order of the mechanisms, the outcomes and the choice of the status code of the challenges
 * are Undertow's.
 */
package org.restheart.security;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import org.restheart.exchange.Request;
import org.restheart.exchange.Response;
import org.restheart.plugins.security.AuthMechanism;
import org.restheart.plugins.security.AuthMechanism.Challenge;

/**
 * The state of the authentication of one request.
 *
 * <p>The mechanisms are tried in the order they were added. The first that authenticates the
 * request ends the attempt. One that reports a failure makes authentication required. When it is
 * required and no mechanism authenticated the request, every mechanism is asked for its challenge,
 * and the status code of the response is chosen from theirs.</p>
 */
public final class SecurityContext {
    private enum State { NOT_ATTEMPTED, ATTEMPTED, AUTHENTICATED, CHALLENGE_SENT }

    private static final int OK = 200, FORBIDDEN = 403;

    private final Request<?> request;
    private final Response<?> response;
    private final IntConsumer status;
    private final BooleanSupplier responseStarted;
    /** the list given to addAuthenticationMechanisms, as it is, until a mechanism is added to it: then a copy */
    private List<AuthMechanism> mechanisms = List.of();
    private boolean ownMechanisms;
    private State state = State.NOT_ATTEMPTED;
    private boolean authenticationRequired;
    private Account account;
    private String mechanismName;

    /**
     * @param request the request, passed to the mechanisms
     * @param response the response, where the challenges write their headers
     * @param status sets the status code of the response on the exchange, as Undertow did: the
     *        response of the service is not created yet when the challenges are sent
     * @param responseStarted tells whether the response has already started
     */
    public SecurityContext(final Request<?> request, final Response<?> response, final IntConsumer status, final BooleanSupplier responseStarted) {
        this.request = request;
        this.response = response;
        this.status = status;
        this.responseStarted = responseStarted;
    }

    public void addAuthenticationMechanism(final AuthMechanism mechanism) {
        if (!ownMechanisms) {
            final var copy = new ArrayList<AuthMechanism>(mechanisms.size() + 4);
            copy.addAll(mechanisms);
            mechanisms = copy;
            ownMechanisms = true;
        }
        mechanisms.add(mechanism);
    }

    /**
     * Adds the mechanisms, in their order. The same list can be given to the context of each request: when no
     * mechanism was added before, it is used as it is, with no copy, and it is never modified.
     *
     * @param mechanisms the mechanisms to try, in this order
     */
    public void addAuthenticationMechanisms(final List<AuthMechanism> mechanisms) {
        if (!ownMechanisms && this.mechanisms.isEmpty()) {
            this.mechanisms = mechanisms;
        } else {
            for (final var mechanism : mechanisms) {
                addAuthenticationMechanism(mechanism);
            }
        }
    }

    public void requireAuthentication() {
        authenticationRequired = true;
    }

    public boolean isAuthenticationRequired() {
        return authenticationRequired;
    }

    public boolean isAuthenticated() {
        return account != null;
    }

    public Account account() {
        return account;
    }

    public String mechanismName() {
        return mechanismName;
    }

    /**
     * Called by a mechanism that authenticated the request.
     *
     * @param account the account
     * @param mechanism the name of the mechanism
     * @param cachingRequired kept from Undertow's signature; RESTHeart caches nothing here
     */
    public void authenticationComplete(final Account account, final String mechanism, final boolean cachingRequired) {
        this.account = account;
        this.mechanismName = mechanism;
    }

    /**
     * Called by a mechanism that found credentials and could not verify them.
     *
     * @param message why
     * @param mechanism the name of the mechanism
     */
    public void authenticationFailed(final String message, final String mechanism) {
        // Undertow sent a notification here; RESTHeart registers no receiver
    }

    /**
     * Runs the mechanisms, and the challenges when authentication is required and did not succeed.
     *
     * @return true if the request may proceed: authenticated, or not required to be
     */
    public boolean authenticate() {
        if (state == State.ATTEMPTED || (state == State.CHALLENGE_SENT && !responseStarted.getAsBoolean())) {
            state = State.NOT_ATTEMPTED;
        }
        return !transition();
    }

    /** @return true if the request is held: a challenge was sent */
    private boolean transition() {
        while (transitionRequired()) {
            state = switch (state) {
                case NOT_ATTEMPTED -> attempt();
                case ATTEMPTED -> sendChallenges();
                default -> throw new IllegalStateException("It should not be possible to reach this.");
            };
        }
        return switch (state) {
            case NOT_ATTEMPTED, ATTEMPTED, AUTHENTICATED -> false;
            default -> true;
        };
    }

    private boolean transitionRequired() {
        return switch (state) {
            // RESTHeart always authenticates pro-actively
            case NOT_ATTEMPTED -> true;
            case ATTEMPTED -> isAuthenticationRequired();
            default -> false;
        };
    }

    private State attempt() {
        for (var mechanism : mechanisms) {
            final var outcome = mechanism.authenticate(request, this);
            if (outcome == null) {
                throw new IllegalStateException("the authentication mechanism " + mechanism.mechanismName() + " returned no outcome");
            }
            switch (outcome) {
                case AUTHENTICATED -> {
                    return State.AUTHENTICATED;
                }
                case NOT_AUTHENTICATED -> {
                    requireAuthentication();
                    return State.ATTEMPTED;
                }
                case NOT_ATTEMPTED -> {
                }
            }
        }
        return State.ATTEMPTED;
    }

    private State sendChallenges() {
        Integer chosen = null;
        boolean sent = false;
        for (var mechanism : mechanisms) {
            final Challenge result = mechanism.sendChallenge(request, response, this);
            if (result == null) {
                throw new IllegalStateException("the authentication mechanism " + mechanism.mechanismName() + " returned no challenge");
            }
            if (result.sent()) {
                sent = true;
                final var desired = result.status();
                if (desired != null && (chosen == null || chosen == OK)) {
                    chosen = desired;
                    if (chosen != OK && !responseStarted.getAsBoolean()) {
                        status.accept(chosen);
                    }
                }
            }
        }
        if (!responseStarted.getAsBoolean()) {
            if (chosen == null) {
                if (!sent) {
                    status.accept(FORBIDDEN);
                }
            } else if (chosen == OK) {
                status.accept(chosen);
            }
        }
        return State.CHALLENGE_SENT;
    }
}
