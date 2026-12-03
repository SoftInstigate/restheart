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

import java.util.Map;

import org.bson.BsonDocument;
import org.restheart.emails.EmailLocale;
import org.restheart.exchange.BsonRequest;
import org.restheart.exchange.BsonResponse;
import org.restheart.plugins.BsonService;
import org.restheart.plugins.Inject;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.stripe.StripeConfigData;
import org.restheart.stripe.util.RequestOverrides;
import org.restheart.stripe.util.InvoiceView;
import org.restheart.stripe.util.PortalRequest;
import org.restheart.stripe.util.StripeLocales;
import org.restheart.utils.BsonUtils;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.stripe.exception.StripeException;
import com.stripe.model.Invoice;
import com.stripe.model.Subscription;
import com.stripe.model.billingportal.Session;
import com.stripe.net.RequestOptions;
import com.stripe.param.InvoiceListParams;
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

    @Inject("config")
    private Map<String, Object> config;

    /** The address of the Stripe API, when not Stripe's own: {@code stripe-api-base}, for tests and stripe-mock. */
    private String stripeApiBase;

    @OnInit
    public void onInit() {
        stripeApiBase = config != null && config.get("stripe-api-base") instanceof String base && !base.isBlank() ? base : null;
    }

    /** The options of a call to Stripe: the secret key of this request, on a multi-tenant node the tenant's. */
    private RequestOptions stripe(BsonRequest req) {
        var options = RequestOptions.builder().setApiKey(RequestOverrides.secretKey(req, conf));
        if (stripeApiBase != null) {
            options.setBaseUrl(stripeApiBase);
        }
        return options.build();
    }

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
        var invoices = req.isGet() && req.getPath().endsWith("/invoices");
        if (!req.isPost() && !invoices) {
            res.setStatusCode(HttpStatus.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (!req.isAuthenticated()) {
            res.setStatusCode(HttpStatus.SC_UNAUTHORIZED);
            return;
        }
        if (invoices) {
            invoices(req, res);
            return;
        }
        // The body is optional, and so are its fields: the language of the page the caller is
        // on, and what to open: a change to confirm, a page of the portal, or its home (#851, #855).
        String requestLocale;
        PortalRequest asked;
        try {
            var body = req.getContent() instanceof BsonDocument b ? b : null;
            requestLocale = body != null ? EmailLocale.ofRequest(body) : null;
            asked = PortalRequest.of(body);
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

        if (owner.stripeCustomerId() == null || owner.stripeCustomerId().isBlank()) {
            res.setStatusCode(HttpStatus.SC_PAYMENT_REQUIRED);
            return;
        }

        // what is asked is checked before anything is asked of Stripe (#851, #855)
        String subscriptionId = null;
        String priceId = null;
        if (asked.needsSubscription()) {
            var plans = RequestOverrides.plans(req, conf);
            var state = provider.readSubscription(owner, RequestOverrides.defaultPlan(req, conf));
            var refusal = asked.check(state, plans, provider.licensedCount(owner));
            if (refusal != null) {
                res.setInError(refusal.status(), refusal.message());
                return;
            }
            subscriptionId = state.stripeSubscriptionId();
            priceId = asked.interval() != null ? plans.get(state.plan()).priceId(asked.interval()) : null;
        }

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

        var opts = stripe(req);

        String itemId = null;
        if (asked.isChange()) {
            // Stripe confirms a change of one item, by its id: the subscription is read for it
            try {
                var items = Subscription.retrieve(subscriptionId, opts).getItems().getData();
                if (items.size() != 1) {
                    res.setInError(HttpStatus.SC_CONFLICT, "the subscription has " + items.size() + " items: change it in the portal");
                    return;
                }
                itemId = items.get(0).getId();
            } catch (StripeException e) {
                LOGGER.error("[stripe] failed to read subscription {}: {}", subscriptionId, e.getMessage());
                res.setInError(HttpStatus.SC_BAD_GATEWAY, "unable to reach Stripe");
                return;
            }
        }
        var flowData = asked.flowData(subscriptionId, itemId, priceId, returnUrl);
        if (flowData != null) {
            paramsBuilder.setFlowData(flowData);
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

    /**
     * {@code GET /stripe/portal/invoices}: the invoices of the caller's entity, newest first, for
     * who can manage its billing (#855). {@code limit} is how many, 12 by default and at most 100.
     * An entity that never went to Stripe has none.
     */
    private void invoices(BsonRequest req, BsonResponse res) {
        var provider = stripeService.getSubscriptionOwnerProvider();
        var ownerOpt = provider.fromRequest(req, RequestOverrides.scope(req, conf));
        if (ownerOpt.isEmpty() || !provider.canManageBilling(req, ownerOpt.get())) {
            res.setStatusCode(HttpStatus.SC_FORBIDDEN);
            return;
        }
        var owner = ownerOpt.get();

        long limit;
        try {
            limit = Long.parseLong(req.getQueryParameterOrDefault("limit", "12"));
        } catch (NumberFormatException e) {
            limit = -1;
        }
        if (limit < 1 || limit > 100) {
            res.setInError(HttpStatus.SC_BAD_REQUEST, "'limit' must be an integer between 1 and 100");
            return;
        }

        if (owner.stripeCustomerId() == null || owner.stripeCustomerId().isBlank()) {
            res.setContent(new org.bson.BsonArray());
            return;
        }

        try {
            var page = Invoice.list(InvoiceListParams.builder().setCustomer(owner.stripeCustomerId()).setLimit(limit).build(), stripe(req));
            res.setContent(InvoiceView.of(page.getData()));
        } catch (StripeException e) {
            LOGGER.error("[stripe] failed to list the invoices of customer {}: {}", owner.stripeCustomerId(), e.getMessage());
            res.setInError(HttpStatus.SC_BAD_GATEWAY, "unable to reach Stripe");
        }
    }
}
