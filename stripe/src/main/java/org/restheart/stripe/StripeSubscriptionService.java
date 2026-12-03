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

import java.time.Instant;
import java.util.Map;

import org.restheart.emails.EmailSender;
import org.restheart.exchange.BsonRequest;
import org.restheart.exchange.BsonResponse;
import org.restheart.plugins.BsonService;
import org.restheart.plugins.Inject;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.stripe.StripeConfigData;
import org.restheart.plugins.stripe.SubscriptionOwner;
import org.restheart.plugins.stripe.SubscriptionOwnerProvider;
import org.restheart.stripe.util.RequestOverrides;
import org.restheart.stripe.util.StripeApi;
import org.restheart.stripe.util.StripeSubscriptions;
import org.restheart.stripe.util.SubscriptionView;
import org.restheart.stripe.webhook.SubscriptionSync;
import org.restheart.stripe.webhook.SubscriptionSyncRun;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code GET /stripe/subscription} — returns the caller's entity's current subscription
 * state: plan, status, seats, trial/period dates.
 *
 * <p>A {@code 200} with the {@code default-plan} state is returned for an entity with no
 * subscription — a free/unsubscribed entity is a legitimate state, not a missing resource.
 *
 * <p>Reading subscription state is not a billing-management operation — any member of the
 * entity may see the plan they are on — so this endpoint does not gate on
 * {@code canManageBilling}, unlike checkout, the Portal, and licence grants/revokes.
 *
 * <p>Reuses {@link SubscriptionView#build}, the same computation the {@code @subscription}
 * ACL variable uses, so this response and what the ACL plan gates enforce never disagree.
 *
 * <p>{@code 404} when {@code rh-stripe-subscriptions-disabled} is attached — see
 * {@link RequestOverrides}.
 */
@RegisterPlugin(
        name = "stripeSubscriptionService",
        description = "/stripe/subscription — the caller's entity's subscription state; POST reads it from Stripe now",
        defaultURI = "/stripe/subscription",
        enabledByDefault = false)
public class StripeSubscriptionService implements BsonService {

    private static final Logger LOGGER = LoggerFactory.getLogger(StripeSubscriptionService.class);

    @Inject("stripeConfig")
    private StripeConfigData conf;

    @Inject("stripeService")
    private StripeService stripeService;

    @Inject("stripeInitTracker")
    private StripeInitTracker initTracker;

    @Inject(value = "emails", required = false)
    private EmailSender emailSender;

    @Inject("config")
    private Map<String, Object> config;

    /** The address of the Stripe API, when not Stripe's own: {@code stripe-api-base}, for tests and stripe-mock. */
    private String stripeApiBase;

    @OnInit
    public void onInit() {
        stripeApiBase = StripeApi.base(config);
    }

    @Override
    public void handle(BsonRequest req, BsonResponse res) throws Exception {
        if (req.isOptions()) {
            handleOptions(req);
            return;
        }
        if (RequestOverrides.subscriptionsDisabled(req)) {
            res.setStatusCode(HttpStatus.SC_NOT_FOUND);
            return;
        }
        if (!req.isGet() && !req.isPost()) {
            res.setStatusCode(HttpStatus.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!req.isAuthenticated()) {
            res.setStatusCode(HttpStatus.SC_UNAUTHORIZED);
            return;
        }
        if (!initTracker.isSubscriptionsInitialized(RequestOverrides.db(req, conf))) {
            res.setInError(HttpStatus.SC_SERVICE_UNAVAILABLE, "Stripe subscriptions module is not initialized");
            return;
        }

        var provider = stripeService.getSubscriptionOwnerProvider();
        var scope = RequestOverrides.scope(req, conf);

        var ownerOpt = provider.fromRequest(req, scope);
        if (ownerOpt.isEmpty()) {
            res.setStatusCode(HttpStatus.SC_FORBIDDEN);
            return;
        }
        var owner = ownerOpt.get();

        var defaultPlanId = RequestOverrides.defaultPlan(req, conf);

        if (req.isPost()) {
            // sync now (#857): who comes back from Checkout or the portal does not wait for the webhook
            if (!provider.canManageBilling(req, owner)) {
                res.setStatusCode(HttpStatus.SC_FORBIDDEN);
                return;
            }
            if (hasCustomer(owner)) {
                try {
                    sync("sync on request", req, provider, owner, defaultPlanId);
                } catch (SubscriptionSync.StripeUnreadable | SubscriptionSync.Contended e) {
                    LOGGER.error("[stripe] sync on request of entity {} failed: {}", owner.id(), e.getMessage());
                    res.setInError(HttpStatus.SC_BAD_GATEWAY, "unable to reach Stripe");
                    return;
                }
            }
        } else if (hasCustomer(owner) && SubscriptionSync.isStale(provider.readStoredSubscription(owner, defaultPlanId), Instant.now())) {
            // a state an event never updated is found at the next read: its trial or period ended
            // since Stripe was last read, or that was more than a day ago (#857). A read that
            // cannot reach Stripe serves what is stored: the next one tries again.
            try {
                sync("stale state read again", req, provider, owner, defaultPlanId);
            } catch (SubscriptionSync.StripeUnreadable | SubscriptionSync.Contended e) {
                LOGGER.warn("[stripe] stale state of entity {} not read again from Stripe: {}", owner.id(), e.getMessage());
            }
        }

        var state = provider.readSubscription(owner, defaultPlanId);

        res.setStatusCode(HttpStatus.SC_OK);
        res.setContent(SubscriptionView.build(provider, req, conf, owner, state));
    }

    private static boolean hasCustomer(SubscriptionOwner owner) {
        return owner.stripeCustomerId() != null && !owner.stripeCustomerId().isBlank();
    }

    private void sync(String why, BsonRequest req, SubscriptionOwnerProvider provider, SubscriptionOwner owner, String defaultPlanId) {
        var options = StripeApi.options(RequestOverrides.secretKey(req, conf), stripeApiBase);
        SubscriptionSyncRun.run(why, emailSender, req, conf, provider, owner, owner.stripeCustomerId(),
                customerId -> StripeSubscriptions.current(customerId, options), RequestOverrides.plans(req, conf), defaultPlanId);
    }
}
