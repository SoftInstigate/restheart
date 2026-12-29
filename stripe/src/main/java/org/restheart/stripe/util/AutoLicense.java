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

import org.restheart.plugins.stripe.LicenseGrantResult;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SubscriptionOwner;
import org.restheart.plugins.stripe.SubscriptionOwnerProvider;

/**
 * {@code seats.auto-license}: keeps the licences of a team within its seats, in the order members
 * joined. The first ones to join hold the seats.
 *
 * <p>Runs when a user joins a team (the creator of a new team included) and after the
 * subscription changes. With more licences than seats (seats removed at the renewal, a Pro team
 * back on a one-seat Free plan), the licences of the last ones to join are revoked; with free
 * seats, members without a licence get them. Each grant goes through
 * {@link SubscriptionOwnerProvider#grantLicense}, which tests the free seats and writes in one
 * operation, so concurrent runs never exceed the seats. On a plan without the option it does
 * nothing.
 */
public final class AutoLicense {

    private AutoLicense() {
    }

    /** What a run changed. */
    public record Result(int granted, int revoked) {
        public boolean changed() {
            return granted > 0 || revoked > 0;
        }
    }

    private static final Result NOTHING = new Result(0, 0);

    /**
     * @param provider      the subscription owner provider
     * @param owner         the team
     * @param plans         the plans, as configured for this request
     * @param defaultPlanId the plan of a team without a subscription
     * @return the licences granted and revoked
     */
    public static Result fit(SubscriptionOwnerProvider provider, SubscriptionOwner owner,
                             Map<String, PlanConfig> plans, String defaultPlanId) {
        var state = provider.readSubscription(owner, defaultPlanId);
        var plan = plans == null ? null : plans.get(state.plan());
        if (!enabled(plan)) {
            return NOTHING;
        }

        var limit = Seats.limit(plan, state);

        var revoked = 0;
        if (limit != null) {
            var licensed = provider.licensedUserIds(owner);
            for (var i = licensed.size() - 1;i >= limit;i--) {
                provider.revokeLicense(owner, licensed.get(i));
                revoked++;
            }
        }

        var granted = 0;
        for (var userId : provider.unlicensedUserIds(owner)) {
            var result = provider.grantLicense(owner, userId, limit);
            if (result == LicenseGrantResult.GRANTED) {
                granted++;
            } else if (result == LicenseGrantResult.NO_SEAT_AVAILABLE) {
                break;
            }
        }
        return new Result(granted, revoked);
    }

    /** @return whether the plan has {@code seats.auto-license} */
    public static boolean enabled(PlanConfig plan) {
        return plan != null && plan.seats() != null && plan.seats().autoLicense();
    }
}
