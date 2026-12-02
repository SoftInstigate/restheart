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
package org.restheart.stripe;

import org.bson.BsonValue;
import org.restheart.exchange.ServiceRequest;
import org.restheart.plugins.accounts.MembershipListener;
import org.restheart.plugins.stripe.StripeConfigData;
import org.restheart.stripe.util.AutoLicense;
import org.restheart.stripe.util.RequestOverrides;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code seats.auto-license} on joining: when restheart-accounts adds a user to a team whose plan
 * has the option (the creator of a new team included), the team's free seats go to its members
 * without a licence, the new one included.
 *
 * <p>Registered by {@link StripeInitializer} with the {@code accountsService} provider. It reads the
 * plans and the database of the request that added the member, so per-tenant settings apply.
 */
class AutoLicenseListener implements MembershipListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(AutoLicenseListener.class);

    private final StripeService stripeService;
    private final StripeConfigData conf;

    AutoLicenseListener(StripeService stripeService, StripeConfigData conf) {
        this.stripeService = stripeService;
        this.conf = conf;
    }

    @Override
    public void memberAdded(ServiceRequest<?> req, String userId, BsonValue teamId) {
        fit(req, teamId, userId + " joined");
    }

    /** A member removed frees their seat for a member without one. */
    @Override
    public void memberRemoved(ServiceRequest<?> req, String userId, BsonValue teamId) {
        fit(req, teamId, userId + " left");
    }

    private void fit(ServiceRequest<?> req, BsonValue teamId, String why) {
        if (RequestOverrides.subscriptionsDisabled(req)) {
            return;
        }
        var teamIdHex = teamId == null ? null
                : teamId.isObjectId() ? teamId.asObjectId().getValue().toHexString()
                : teamId.isString() ? teamId.asString().getValue()
                : null;
        if (teamIdHex == null) {
            return;
        }

        var provider = stripeService.getSubscriptionOwnerProvider();
        var owner = provider.byId(RequestOverrides.scope(req, conf), teamIdHex);
        if (owner.isEmpty()) {
            return;
        }

        var result = AutoLicense.fit(provider, owner.get(),
                RequestOverrides.plans(req, conf), RequestOverrides.defaultPlan(req, conf));
        if (result.changed()) {
            LOGGER.info("[stripe] auto-license: {} licence(s) granted, {} revoked in team {} after {}",
                    result.granted(), result.revoked(), teamIdHex, why);
        }
    }
}
