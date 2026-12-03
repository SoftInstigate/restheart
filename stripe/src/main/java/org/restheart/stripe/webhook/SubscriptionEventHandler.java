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
import java.util.Optional;
import java.util.Set;

import org.restheart.emails.EmailSender;
import org.restheart.plugins.stripe.NotificationConfig;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SubscriptionOwner;
import org.restheart.plugins.stripe.SubscriptionState;
import org.restheart.stripe.util.AutoLicense;
import org.restheart.stripe.util.Seats;
import org.restheart.stripe.util.StripeCatalogCache;
import org.restheart.stripe.util.StripeNotifications;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.stripe.model.Event;

/**
 * Handles subscription-related Stripe webhook events.
 *
 * <p>Every event about a customer's subscription or its invoices does the same thing: it starts
 * a {@link SubscriptionSync}, which reads the state from Stripe. The payload gives the customer
 * and nothing else, so neither the order of the deliveries nor a duplicate changes the result
 * (#853). An invoice event in particular says nothing by itself about the subscription: a trial
 * starts with a paid invoice of zero while the subscription is {@code trialing}.
 *
 * <p>The notifications follow the change of the stored state, not the arrival of an event: a
 * second delivery finds the state already there and sends nothing.
 */
public class SubscriptionEventHandler implements StripeEventHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(SubscriptionEventHandler.class);

    private final StripeCatalogCache catalogCache;
    private final EmailSender emailSender;

    public SubscriptionEventHandler(StripeCatalogCache catalogCache, EmailSender emailSender) {
        this.catalogCache = catalogCache;
        this.emailSender = emailSender;
    }

    @Override
    public Set<String> handledEventTypes() {
        return Set.of(
                "checkout.session.completed",
                "customer.subscription.created",
                "customer.subscription.updated",
                "customer.subscription.deleted",
                "customer.subscription.trial_will_end",
                "invoice.payment_succeeded",
                "invoice.payment_failed",
                "product.updated",
                "price.updated");
    }

    @Override
    public void handle(Event event, StripeEventContext ctx) throws Exception {
        switch (event.getType()) {
            case "customer.subscription.created", "customer.subscription.updated", "customer.subscription.deleted" ->
                sync(event, ctx, true);
            // a checkout of another mode, or an invoice that is not a subscription's, has a customer no entity is linked to
            case "checkout.session.completed", "invoice.payment_succeeded", "invoice.payment_failed" ->
                sync(event, ctx, false);
            case "customer.subscription.trial_will_end" -> handleTrialWillEnd(event, ctx);
            case "product.updated", "price.updated" -> catalogCache.invalidateAll();
            default -> LOGGER.debug("[stripe] unhandled event type: {}", event.getType());
        }
    }

    // ── Handlers ─────────────────────────────────────────────────────────────

    /** The entity an event is about and its state after the sync the event started. */
    private record Synced(SubscriptionOwner owner, SubscriptionSync.Outcome outcome) {
    }

    /**
     * Syncs the entity linked to the event's customer with Stripe, then brings the licences within
     * the seats and sends the notifications of the change.
     *
     * @param expectOwner whether an event with no linked entity is worth a warning
     * @return the entity and the outcome, or empty when the event's customer is linked to none
     */
    private Optional<Synced> sync(Event event, StripeEventContext ctx, boolean expectOwner) {
        var customerId = EventPayloads.customerId(event);
        if (customerId == null) {
            LOGGER.debug("[stripe] {} {} names no customer: nothing to sync", event.getType(), event.getId());
            return Optional.empty();
        }

        var ownerOpt = ctx.provider().byStripeCustomerId(ctx.scope(), customerId);
        if (ownerOpt.isEmpty()) {
            if (expectOwner) {
                LOGGER.warn("[stripe] {} for unknown customer {} — no entity is linked to it", event.getType(), customerId);
            } else {
                LOGGER.debug("[stripe] {} for customer {}, linked to no entity", event.getType(), customerId);
            }
            return Optional.empty();
        }
        var owner = ownerOpt.get();

        var outcome = SubscriptionSync.run(ctx.provider(), owner, customerId, ctx.subscriptions(), ctx.plans(), ctx.defaultPlanId());

        // every time, also when the state did not change: a delivery that failed after the write
        // comes back, finds the state there, and still has the licences to settle
        autoLicense(ctx, owner, outcome.current());

        if (outcome.changed()) {
            LOGGER.info("[stripe] {}: entity {} is now on plan {} ({}), {} seat(s)", event.getType(), owner.id(),
                    outcome.current().plan(), outcome.current().status(), outcome.current().seats());
            notifyChange(ctx, owner, outcome.previous(), outcome.current());
        }
        return Optional.of(new Synced(owner, outcome));
    }

    /** The notifications a change of the stored state calls for. */
    private void notifyChange(StripeEventContext ctx, SubscriptionOwner owner, SubscriptionState previous, SubscriptionState current) {
        if (current.overLimitSince() != null && !current.overLimitSince().equals(previous.overLimitSince())) {
            LOGGER.info("[stripe] entity {} entered over-limit state (plan={})", owner.id(), current.plan());
            notifyOverLimit(ctx, owner, current);
        }
        if ("past_due".equals(current.status()) && !"past_due".equals(previous.status())) {
            var vars = Map.of("plan", current.plan() != null ? current.plan() : "");
            StripeNotifications.send(emailSender, ctx.req(), ctx.conf(), NotificationConfig.PAYMENT_FAILED, owner, ctx.provider(), vars);
        }
        if (previous.stripeSubscriptionId() != null && current.stripeSubscriptionId() == null) {
            var vars = Map.of("plan", previous.plan() != null ? previous.plan() : "");
            StripeNotifications.send(emailSender, ctx.req(), ctx.conf(), NotificationConfig.SUBSCRIPTION_CANCELED, owner, ctx.provider(), vars);
        }
    }

    /**
     * seats.auto-license after a subscription change: a trial started or seats added give the free
     * seats to the members without a licence; seats removed, or a return to a smaller plan, revoke
     * the licences of the last ones to join.
     */
    private void autoLicense(StripeEventContext ctx, SubscriptionOwner owner, SubscriptionState state) {
        var result = AutoLicense.fit(ctx.provider(), owner, ctx.plans(), ctx.defaultPlanId());
        if (result.changed()) {
            LOGGER.info("[stripe] auto-license: {} licence(s) granted, {} revoked in entity {} (plan={})",
                    result.granted(), result.revoked(), owner.id(), state.plan());
        }
    }

    private void notifyOverLimit(StripeEventContext ctx, SubscriptionOwner owner, SubscriptionState state) {
        var planConf = ctx.plans().get(state.plan());
        var limit = Seats.limit(planConf, state);

        var vars = new HashMap<String, String>();
        vars.put("plan", state.plan());
        vars.put("seats-limit", limit != null ? String.valueOf(limit) : "∞");
        vars.put("seats-licensed", String.valueOf(ctx.provider().licensedCount(owner)));

        StripeNotifications.send(emailSender, ctx.req(), ctx.conf(), NotificationConfig.OVER_LIMIT, owner, ctx.provider(), vars);
    }

    /**
     * The notice that a trial is about to end. It is the one notification that is not a change of
     * state, so it is recorded: once for each trial end, whatever the number of deliveries. The
     * trial end is the one Stripe has now; a trial that is over or was extended past the notice
     * gets none from an event that comes late.
     */
    private void handleTrialWillEnd(Event event, StripeEventContext ctx) {
        var synced = sync(event, ctx, true);
        if (synced.isEmpty()) {
            return;
        }
        var owner = synced.get().owner();
        var state = synced.get().outcome().current();
        if (!state.isTrialing() || state.trialEnd() == null) {
            LOGGER.debug("[stripe] trial_will_end for entity {}, which is not in a trial now: no notice", owner.id());
            return;
        }
        if (!ctx.provider().markTrialWillEndNotified(owner, state.trialEnd())) {
            return;
        }

        var vars = new HashMap<String, String>();
        vars.put("plan", state.plan() != null ? state.plan() : "");
        vars.put("trial-end-date", state.trialEnd().toString());
        StripeNotifications.send(emailSender, ctx.req(), ctx.conf(), NotificationConfig.TRIAL_WILL_END, owner, ctx.provider(), vars);
    }

    /** @see SubscriptionSync#planOfPrice */
    static Optional<String> planOfPrice(Map<String, PlanConfig> plans, String priceId) {
        return SubscriptionSync.planOfPrice(plans, priceId);
    }
}
