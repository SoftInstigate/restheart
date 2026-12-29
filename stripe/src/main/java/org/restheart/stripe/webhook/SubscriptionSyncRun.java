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
package org.restheart.stripe.webhook;

import java.util.HashMap;
import java.util.Map;

import org.restheart.emails.EmailSender;
import org.restheart.exchange.ServiceRequest;
import org.restheart.plugins.stripe.NotificationConfig;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.StripeConfigData;
import org.restheart.plugins.stripe.SubscriptionOwner;
import org.restheart.plugins.stripe.SubscriptionOwnerProvider;
import org.restheart.plugins.stripe.SubscriptionState;
import org.restheart.stripe.util.AutoLicense;
import org.restheart.stripe.util.Seats;
import org.restheart.stripe.util.StripeNotifications;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A sync with what follows it: the licences brought within the seats, and the notifications of
 * the change. The same wherever a sync starts: a webhook event, a request to sync now, or a read
 * of a state worth reading again (#853, #857). The notifications follow the change of the stored
 * state, so however many syncs find the same state, each is sent once.
 */
public final class SubscriptionSyncRun {

    private static final Logger LOGGER = LoggerFactory.getLogger(SubscriptionSyncRun.class);

    private SubscriptionSyncRun() {
    }

    /**
     * Syncs the entity with Stripe, then settles the licences and sends the notifications.
     *
     * @param why         what started the sync, for the log
     * @param emailSender the sender of the notifications, or {@code null} without the emails plugin
     * @return the state before and after
     * @throws SubscriptionSync.StripeUnreadable if Stripe cannot be read
     * @throws SubscriptionSync.Contended        if other syncs wrote first at every attempt
     */
    public static SubscriptionSync.Outcome run(String why, EmailSender emailSender, ServiceRequest<?> req, StripeConfigData conf,
                                               SubscriptionOwnerProvider provider, SubscriptionOwner owner, String customerId, SubscriptionReader reader,
                                               Map<String, PlanConfig> plans, String defaultPlanId) {
        var outcome = SubscriptionSync.run(provider, owner, customerId, reader, plans, defaultPlanId);

        // every time, also when the state did not change: a sync that failed after the write
        // comes back, finds the state there, and still has the licences to settle
        var licences = AutoLicense.fit(provider, owner, plans, defaultPlanId);
        if (licences.changed()) {
            LOGGER.info("[stripe] auto-license: {} licence(s) granted, {} revoked in entity {} (plan={})",
                    licences.granted(), licences.revoked(), owner.id(), outcome.current().plan());
        }

        if (outcome.changed()) {
            LOGGER.info("[stripe] {}: entity {} is now on plan {} ({}), {} seat(s)", why, owner.id(),
                    outcome.current().plan(), outcome.current().status(), outcome.current().seats());
            notifyChange(emailSender, req, conf, provider, owner, plans, outcome.previous(), outcome.current());
        }
        return outcome;
    }

    /** The notifications a change of the stored state calls for. */
    private static void notifyChange(EmailSender emailSender, ServiceRequest<?> req, StripeConfigData conf,
                                     SubscriptionOwnerProvider provider, SubscriptionOwner owner, Map<String, PlanConfig> plans,
                                     SubscriptionState previous, SubscriptionState current) {
        if (current.overLimitSince() != null && !current.overLimitSince().equals(previous.overLimitSince())) {
            LOGGER.info("[stripe] entity {} entered over-limit state (plan={})", owner.id(), current.plan());
            var limit = Seats.limit(plans.get(current.plan()), current);
            var vars = new HashMap<String, String>();
            vars.put("plan", current.plan());
            vars.put("seats-limit", limit != null ? String.valueOf(limit) : "∞");
            vars.put("seats-licensed", String.valueOf(provider.licensedCount(owner)));
            StripeNotifications.send(emailSender, req, conf, NotificationConfig.OVER_LIMIT, owner, provider, vars);
        }
        if ("past_due".equals(current.status()) && !"past_due".equals(previous.status())) {
            var vars = Map.of("plan", current.plan() != null ? current.plan() : "");
            StripeNotifications.send(emailSender, req, conf, NotificationConfig.PAYMENT_FAILED, owner, provider, vars);
        }
        if (previous.stripeSubscriptionId() != null && current.stripeSubscriptionId() == null) {
            var vars = Map.of("plan", previous.plan() != null ? previous.plan() : "");
            StripeNotifications.send(emailSender, req, conf, NotificationConfig.SUBSCRIPTION_CANCELED, owner, provider, vars);
        }
    }
}
