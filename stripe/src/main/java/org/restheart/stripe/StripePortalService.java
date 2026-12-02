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

import org.bson.BsonDocument;
import org.restheart.emails.EmailLocale;
import org.restheart.exchange.BsonRequest;
import org.restheart.exchange.BsonResponse;
import org.restheart.plugins.BsonService;
import org.restheart.plugins.Inject;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.stripe.StripeConfigData;
import org.restheart.stripe.util.RequestOverrides;
import org.restheart.stripe.util.SeatChange;
import org.restheart.stripe.util.StripeLocales;
import org.restheart.utils.BsonUtils;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.stripe.exception.StripeException;
import com.stripe.model.Subscription;
import com.stripe.model.billingportal.Session;
import com.stripe.net.RequestOptions;
import com.stripe.param.billingportal.SessionCreateParams;

/**
 * {@code POST /stripe/portal} — creates a Stripe Customer Portal session so the caller's
 * entity can manage its own billing: payment method, invoices, plan change, cancellation.
 *
 * <p>Response {@code 201}: {@code {"url": "https://billing.stripe.com/..."}}
 *
 * <p>⚠️ Does not provision a Stripe Customer — see {@link org.restheart.stripe.util.CustomerProvisioning}.
 * An entity with no Customer has no subscription, no payment method and no invoices, so the
 * Portal would open on an empty page: a {@code 402} instead.
 *
 * <p>Gated on {@code canManageBilling}: the Portal gives full control over the subscription
 * (cancel it, change plan, see every invoice and the billing address on them) — not
 * something every member of an entity should be able to do.
 *
 * <p>Optional body field {@code seats} (#851): on a {@code per_seat} plan, the session opens on
 * Stripe's confirmation of that quantity ({@code subscription_update_confirm}), and goes back to
 * the return url once confirmed. The checks of {@link SeatChange} run first: {@code 409} without
 * an active per-seat subscription, {@code 400} outside the bounds or for the current quantity.
 * Stripe applies the portal configuration's proration and end-of-period rules.
 *
 * <p>{@code 404} when {@code rh-stripe-subscriptions-disabled} is attached — see
 * {@link RequestOverrides}.
 */
@RegisterPlugin(
        name = "stripePortalService",
        description = "POST /stripe/portal — create a Stripe Customer Portal session",
        defaultURI = "/stripe/portal",
        enabledByDefault = false)
public class StripePortalService implements BsonService {

    private static final Logger LOGGER = LoggerFactory.getLogger(StripePortalService.class);

    @Inject("stripeConfig")
    private StripeConfigData conf;

    @Inject("stripeService")
    private StripeService stripeService;

    @Override
    public void handle(BsonRequest req, BsonResponse res) throws Exception {
        if (req.isOptions()) {
            handleOptions(req);
            return;
        }
        // The portal belongs to whoever has a Stripe Customer, and since products
        // mode started provisioning one, that is no longer only subscribers. A
        // shop's buyer has cards, past payments and invoices to look at exactly
        // as a subscriber does — it is Stripe's page either way, and it renders
        // what the Customer holds.
        //
        // Gone with it: the subscriptions-initialised check below, which asked
        // whether a collection this endpoint never reads exists. It answered 503
        // "Stripe subscriptions module is not initialized" to a shop that has no
        // subscriptions and never will, for a page that would have worked.
        if (RequestOverrides.subscriptionsDisabled(req) && RequestOverrides.productsDisabled(req)) {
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
        // The body is optional, and so are its fields: the language of the page the caller is
        // on, for the portal, and the seats to confirm (#851).
        String requestLocale;
        Long seats = null;
        try {
            requestLocale = req.getContent() instanceof BsonDocument body ? EmailLocale.ofRequest(body) : null;
        } catch (IllegalArgumentException e) {
            res.setInError(HttpStatus.SC_BAD_REQUEST, e.getMessage());
            return;
        }
        if (req.getContent() instanceof BsonDocument body && body.containsKey("seats")) {
            var s = body.get("seats");
            if (s == null || !(s.isInt32() || s.isInt64())) {
                res.setInError(HttpStatus.SC_BAD_REQUEST, "'seats' must be an integer");
                return;
            }
            seats = s.isInt32() ? s.asInt32().getValue() : s.asInt64().getValue();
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

        if (owner.stripeCustomerId() == null || owner.stripeCustomerId().isBlank()) {
            res.setStatusCode(HttpStatus.SC_PAYMENT_REQUIRED);
            return;
        }

        // the seats are checked before anything is asked of Stripe (#851)
        String subscriptionId = null;
        if (seats != null) {
            var state = provider.readSubscription(owner, RequestOverrides.defaultPlan(req, conf));
            var refusal = SeatChange.check(state, RequestOverrides.plans(req, conf), provider.licensedCount(owner), seats);
            if (refusal != null) {
                res.setInError(refusal.status(), refusal.message());
                return;
            }
            subscriptionId = state.stripeSubscriptionId();
        }

        var apiKey = RequestOverrides.secretKey(req, conf);

        // Where Stripe sends them back.
        //
        // `portal-return-url` is a subscriptions setting, and a shop that sells
        // products has no reason to have set it — so fall back to where an
        // abandoned checkout goes, which is a page of that same shop and the
        // nearest thing to "back where you were". Stripe rejects a session with
        // no return url at all, so an empty one is a 400 the buyer cannot read.
        var returnUrl = RequestOverrides.portalReturnUrl(req, conf);
        if (returnUrl == null || returnUrl.isBlank()) {
            var products = RequestOverrides.products(req, conf);
            returnUrl = products != null ? products.cancelUrl() : null;
        }
        if (returnUrl == null || returnUrl.isBlank()) {
            res.setInError(HttpStatus.SC_SERVICE_UNAVAILABLE,
                    "No return url configured: set subscriptions.portal-return-url "
                            + "or products.cancel-url");
            return;
        }

        var paramsBuilder = SessionCreateParams.builder()
                .setCustomer(owner.stripeCustomerId())
                .setReturnUrl(returnUrl);

        // The same rule as the Checkout page: the language the client names for this request,
        // then the one of the billing contact. With neither, nothing is set and Stripe follows
        // the Customer's preferred_locales or the browser, as before.
        StripeLocales.portal(requestLocale != null ? requestLocale : provider.locale(owner).orElse(null))
                .ifPresent(paramsBuilder::setLocale);

        var opts = RequestOptions.builder().setApiKey(apiKey).build();

        if (subscriptionId != null) {
            // Stripe confirms a change of one item, by its id: the subscription is read for it
            String itemId;
            try {
                var items = Subscription.retrieve(subscriptionId, opts).getItems().getData();
                if (items.size() != 1) {
                    res.setInError(HttpStatus.SC_CONFLICT, "the subscription has " + items.size() + " items: change its seats in the portal");
                    return;
                }
                itemId = items.get(0).getId();
            } catch (StripeException e) {
                LOGGER.error("[stripe] failed to read subscription {}: {}", subscriptionId, e.getMessage());
                res.setInError(HttpStatus.SC_BAD_GATEWAY, "unable to reach Stripe");
                return;
            }
            paramsBuilder.setFlowData(SessionCreateParams.FlowData.builder()
                    .setType(SessionCreateParams.FlowData.Type.SUBSCRIPTION_UPDATE_CONFIRM)
                    .setSubscriptionUpdateConfirm(SessionCreateParams.FlowData.SubscriptionUpdateConfirm.builder()
                            .setSubscription(subscriptionId)
                            .addItem(SessionCreateParams.FlowData.SubscriptionUpdateConfirm.Item.builder()
                                    .setId(itemId)
                                    .setQuantity(seats)
                                    .build())
                            .build())
                    .setAfterCompletion(SessionCreateParams.FlowData.AfterCompletion.builder()
                            .setType(SessionCreateParams.FlowData.AfterCompletion.Type.REDIRECT)
                            .setRedirect(SessionCreateParams.FlowData.AfterCompletion.Redirect.builder()
                                    .setReturnUrl(returnUrl)
                                    .build())
                            .build())
                    .build());
        }

        var params = paramsBuilder.build();

        Session session;
        try {
            session = Session.create(params, opts);
        } catch (StripeException e) {
            LOGGER.error("[stripe] failed to create Portal session for customer {}: {}",
                    owner.stripeCustomerId(), e.getMessage());
            res.setInError(HttpStatus.SC_BAD_GATEWAY, "unable to reach Stripe");
            return;
        }

        res.setStatusCode(HttpStatus.SC_CREATED);
        res.setContent(BsonUtils.document().put("url", session.getUrl()));
    }
}
