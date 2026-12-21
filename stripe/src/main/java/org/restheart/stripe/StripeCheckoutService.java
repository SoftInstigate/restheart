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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.bson.BsonDocument;
import org.restheart.emails.EmailLocale;
import org.restheart.exchange.BsonRequest;
import org.restheart.exchange.BsonResponse;
import org.restheart.plugins.BsonService;
import org.restheart.plugins.Inject;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SeatsMode;
import org.restheart.plugins.stripe.StripeConfigData;
import org.restheart.stripe.util.SeatBounds;
import org.restheart.stripe.util.CustomerProvisioning;
import org.restheart.stripe.util.RequestOverrides;
import org.restheart.stripe.util.StripeLocales;
import org.restheart.stripe.util.StripeIds;
import org.restheart.utils.BsonUtils;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.net.RequestOptions;
import com.stripe.param.checkout.SessionCreateParams;

/**
 * {@code POST /stripe/checkout} — creates a Stripe Checkout session for upgrading the
 * caller's entity to the requested plan.
 *
 * <p>Request body: {@code {"plan": "gold", "interval": "month"|"year"}}.
 * Response {@code 201}: {@code {"url": "https://checkout.stripe.com/..."}}
 *
 * <p>This is the only path in the module that creates a Stripe Customer — see
 * {@link CustomerProvisioning}. There is no {@code 402}: an entity with no Customer gets
 * one here, on demand.
 *
 * <p>Requires the caller to be authenticated and to be allowed to manage the resolved
 * entity's billing ({@link org.restheart.plugins.stripe.SubscriptionOwnerProvider#canManageBilling}) —
 * starting a checkout commits the entity to a recurring charge.
 *
 * <p>{@code 404} when {@code rh-stripe-subscriptions-disabled} is attached — see
 * {@link RequestOverrides}.
 */
@RegisterPlugin(
        name = "stripeCheckoutService",
        description = "POST /stripe/checkout — create a Stripe Checkout session",
        defaultURI = "/stripe/checkout",
        enabledByDefault = false)
public class StripeCheckoutService implements BsonService {

    private static final Logger LOGGER = LoggerFactory.getLogger(StripeCheckoutService.class);

    @Inject("stripeConfig")
    private StripeConfigData conf;

    @Inject("stripeService")
    private StripeService stripeService;

    @Inject("stripeInitTracker")
    private StripeInitTracker initTracker;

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
        if (!req.isPost()) {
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

        if (!(req.getContent() instanceof BsonDocument body)) {
            res.setInError(HttpStatus.SC_BAD_REQUEST, "request body must be a JSON object");
            return;
        }

        var planId = stringField(body, "plan");
        var interval = stringField(body, "interval");
        if (planId == null || interval == null || !("month".equals(interval) || "year".equals(interval))) {
            res.setInError(HttpStatus.SC_BAD_REQUEST, "'plan' and 'interval' ('month' or 'year') are required");
            return;
        }

        // optional, for a per-seat plan: the seats the application chose (#848)
        Long requestedQuantity = null;
        if (body.containsKey("quantity")) {
            var q = body.get("quantity");
            if (q == null || !(q.isInt32() || q.isInt64())) {
                res.setInError(HttpStatus.SC_BAD_REQUEST, "'quantity' must be an integer");
                return;
            }
            requestedQuantity = q.isInt32() ? q.asInt32().getValue() : q.asInt64().getValue();
        }

        // optional: the language of the page the caller is on, for the Checkout page
        String requestLocale;
        try {
            requestLocale = EmailLocale.ofRequest(body);
        } catch (IllegalArgumentException e) {
            res.setInError(HttpStatus.SC_BAD_REQUEST, e.getMessage());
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

        if (!provider.canManageBilling(req, owner)) {
            res.setStatusCode(HttpStatus.SC_FORBIDDEN);
            return;
        }

        var plans = RequestOverrides.plans(req, conf);
        var planConf = plans.get(planId);
        if (planConf == null || !planConf.purchasableFor(interval)) {
            res.setInError(HttpStatus.SC_BAD_REQUEST, "plan '" + planId + "' is not purchasable for interval '" + interval + "'");
            return;
        }

        var defaultPlanId = RequestOverrides.defaultPlan(req, conf);
        var currentState = provider.readSubscription(owner, defaultPlanId);
        if (currentState.isActive()) {
            res.setStatusCode(HttpStatus.SC_CONFLICT);
            return;
        }

        var seatsMode = planConf.seats() != null ? planConf.seats().mode() : SeatsMode.UNLIMITED;
        var isPerSeat = seatsMode == SeatsMode.PER_SEAT;
        // the seats asked for are checked before anything is created on Stripe (#848)
        var bounds = SeatBounds.of(planConf, isPerSeat ? provider.licensedCount(owner) : 0);
        if (isPerSeat && requestedQuantity != null) {
            var violation = bounds.violation(requestedQuantity);
            if (violation != null) {
                res.setInError(HttpStatus.SC_BAD_REQUEST, violation);
                return;
            }
        }

        var apiKey = RequestOverrides.secretKey(req, conf);
        var ownerId = StripeIds.toIdString(owner.id());

        String customerId;
        try {
            customerId = CustomerProvisioning.ensureCustomer(provider, owner, apiKey);
        } catch (StripeException e) {
            LOGGER.error("[stripe] failed to provision Customer for owner {}: {}", ownerId, e.getMessage());
            res.setInError(HttpStatus.SC_BAD_GATEWAY, "unable to reach Stripe");
            return;
        }

        var priceId = planConf.priceId(interval);

        // Per-seat plans: the seats the application chose (#848), within the bounds, else the
        // current licensed count (at least 1). The buyer can change it on the hosted page unless
        // the plan says adjustable-quantity: false, and never below the seats in use. For capped
        // plans the price already includes the cap: quantity must stay 1, and
        // adjustable_quantity must stay disabled, or the buyer could multiply the cap by raising it.
        long quantity = 1;
        var adjustable = SessionCreateParams.LineItem.AdjustableQuantity.builder().setEnabled(false);
        if (isPerSeat) {
            quantity = requestedQuantity != null ? requestedQuantity : bounds.min();
            if (planConf.adjustableQuantity()) {
                adjustable = SessionCreateParams.LineItem.AdjustableQuantity.builder()
                        .setEnabled(true)
                        .setMinimum((long) bounds.min())
                        .setMaximum((long) bounds.max());
            }
        }

        var lineItemBuilder = SessionCreateParams.LineItem.builder()
                .setPrice(priceId)
                .setQuantity(quantity)
                .setAdjustableQuantity(adjustable.build());

        var sessionBuilder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                .setCustomer(customerId)
                .setClientReferenceId(ownerId)
                .setSuccessUrl(RequestOverrides.successUrl(req, conf))
                .setCancelUrl(RequestOverrides.cancelUrl(req, conf))
                .addLineItem(lineItemBuilder.build())
                .putMetadata("owner_id", ownerId)
                .putMetadata("plan", planId);

        // The Checkout page is shown now, to the caller: the language the client names for this
        // request comes first, then the one of the billing contact. With neither, nothing is
        // set and Stripe follows the browser, as before.
        // Managed Payments (#852): Stripe is the merchant of record of the subscription, and
        // calculates and collects the taxes; this session sets none of the parameters it refuses
        // (automatic_tax, tax_id_collection, invoice_creation, customer_update name/address)
        managedPayments(sessionBuilder, planConf);
        // the promotion code field (#858), of the plan of this request: on a multi-tenant node the
        // tenant's plan (RequestOverrides), so each tenant decides for its own Checkout
        promotionCodes(sessionBuilder, planConf);

        var checkoutLocale = StripeLocales.checkout(
                requestLocale != null ? requestLocale : provider.locale(owner).orElse(null));
        checkoutLocale.ifPresent(sessionBuilder::setLocale);

        // the plan of this request, which on a multi-tenant node is the tenant's (RequestOverrides),
        // not the node's own configuration: its trial first, then the node's default
        var trialDays = planConf.trialPeriodDays() != null ? planConf.trialPeriodDays() : conf.effectiveTrialPeriodDays(planId);
        if (trialDays > 0) {
            var subscriptionData = SessionCreateParams.SubscriptionData.builder()
                    .setTrialPeriodDays((long) trialDays)
                    .putMetadata("owner_id", ownerId)
                    .putMetadata("plan", planId);
            // trial-without-card: Checkout asks for no card, and a trial that ends with none
            // cancels the subscription, so the entity goes back to the default plan
            if (planConf.trialWithoutCard()) {
                sessionBuilder.setPaymentMethodCollection(SessionCreateParams.PaymentMethodCollection.IF_REQUIRED);
                subscriptionData.setTrialSettings(SessionCreateParams.SubscriptionData.TrialSettings.builder()
                        .setEndBehavior(SessionCreateParams.SubscriptionData.TrialSettings.EndBehavior.builder()
                                .setMissingPaymentMethod(
                                        SessionCreateParams.SubscriptionData.TrialSettings.EndBehavior.MissingPaymentMethod.CANCEL)
                                .build())
                        .build());
            }
            sessionBuilder.setSubscriptionData(subscriptionData.build());
        }

        var params = sessionBuilder.build();
        var opts = RequestOptions.builder()
                .setApiKey(apiKey)
                .setIdempotencyKey(idempotencyKey(ownerId, params.toMap()))
                .build();

        Session session;
        try {
            session = Session.create(params, opts);
        } catch (StripeException e) {
            LOGGER.error("[stripe] failed to create Checkout session for owner {}: {}", ownerId, e.getMessage());
            res.setInError(HttpStatus.SC_BAD_GATEWAY, "unable to reach Stripe");
            return;
        }

        res.setStatusCode(HttpStatus.SC_CREATED);
        res.setContent(BsonUtils.document().put("url", session.getUrl()));
    }

    /**
     * Sets {@code managed_payments[enabled]} on the subscription Checkout of a plan with
     * {@code managed-payments: true} (#852): Stripe sells as merchant of record. A plan without it
     * leaves the parameter out, as before.
     */
    static void managedPayments(SessionCreateParams.Builder sessionBuilder, PlanConfig planConf) {
        if (planConf.managedPayments()) {
            sessionBuilder.setManagedPayments(SessionCreateParams.ManagedPayments.builder().setEnabled(true).build());
        }
    }

    /**
     * Sets {@code allow_promotion_codes} on the subscription Checkout of a plan with
     * {@code allow-promotion-codes: true} (#858): the page has the field where the buyer enters a
     * promotion code created in the Dashboard. A plan without it leaves the parameter out, as
     * before. Compatible with Managed Payments, which does not refuse it; the session sets no
     * {@code discounts}, which Stripe does not accept together with it.
     */
    static void promotionCodes(SessionCreateParams.Builder sessionBuilder, PlanConfig planConf) {
        if (planConf.allowPromotionCodes()) {
            sessionBuilder.setAllowPromotionCodes(true);
        }
    }

    /**
     * The idempotency key of a checkout: the owner and a hash of every parameter sent to Stripe.
     *
     * <p>A double click sends the same parameters and gets the same session. Any change (the plan,
     * the interval, the language, the return addresses, the seats, the trial) gives a new key.
     * Stripe keeps a key for 24 hours and refuses it with other parameters, so a key made of a few
     * of them only (the owner, the plan, the interval, the language) blocked the owner's checkout
     * for a day as soon as another parameter changed (#840).
     */
    static String idempotencyKey(String ownerId, Map<String, Object> params) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(canonical(params).getBytes(StandardCharsets.UTF_8));
            return "stripe-checkout-" + ownerId + "-" + HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** The parameters as a string whose map keys are sorted at every level, so equal maps give equal strings. */
    private static String canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            var sorted = new TreeMap<String, Object>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), v));
            var out = new StringBuilder("{");
            sorted.forEach((k, v) -> out.append(k).append('=').append(canonical(v)).append(';'));
            return out.append('}').toString();
        }
        if (value instanceof List<?> list) {
            var out = new StringBuilder("[");
            list.forEach(v -> out.append(canonical(v)).append(','));
            return out.append(']').toString();
        }
        return String.valueOf(value);
    }

    private static String stringField(BsonDocument body, String key) {
        return body.containsKey(key) && body.get(key).isString() ? body.getString(key).getValue() : null;
    }
}
