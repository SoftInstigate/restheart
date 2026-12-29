/*-
 * ========================LICENSE_START=================================
 * restheart-stripe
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
package org.restheart.stripe.util;

import java.util.Map;

import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SeatsMode;
import org.restheart.plugins.stripe.SubscriptionState;
import org.restheart.utils.HttpStatus;

/**
 * Whether a team may ask for a new number of seats through {@code POST /stripe/portal} (#851).
 * The checks run before anything is asked of Stripe, with the same bounds as the quantity at
 * checkout (#848): see {@link SeatBounds}.
 */
public final class SeatChange {

    /** Why the change is refused: the HTTP status and the message. */
    public record Refusal(int status, String message) {
    }

    private SeatChange() {
    }

    /**
     * @param state         the team's subscription
     * @param plans         the configured plans
     * @param licensedCount the seats in use
     * @param seats         the seats asked for
     * @return {@code null} when the change may go to Stripe, otherwise why not
     */
    public static Refusal check(SubscriptionState state, Map<String, PlanConfig> plans, int licensedCount, long seats) {
        if (state == null || !state.isActive() || state.stripeSubscriptionId() == null) {
            return new Refusal(HttpStatus.SC_CONFLICT, "no active subscription: seats are chosen at checkout");
        }
        var plan = plans == null ? null : plans.get(state.plan());
        if (plan == null || plan.seats() == null || plan.seats().mode() != SeatsMode.PER_SEAT) {
            return new Refusal(HttpStatus.SC_CONFLICT, "the plan '" + state.plan() + "' is not per seat");
        }
        var violation = SeatBounds.of(plan, licensedCount).violation(seats);
        if (violation != null) {
            return new Refusal(HttpStatus.SC_BAD_REQUEST, violation);
        }
        if (seats == state.seats()) {
            return new Refusal(HttpStatus.SC_BAD_REQUEST, "seats is already " + seats);
        }
        return null;
    }
}
