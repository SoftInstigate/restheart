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
import java.util.Set;

import org.bson.BsonDocument;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SubscriptionState;
import org.restheart.utils.HttpStatus;

import com.stripe.param.billingportal.SessionCreateParams;
import com.stripe.param.billingportal.SessionCreateParams.FlowData;

/**
 * What {@code POST /stripe/portal} is asked to open: the home of the Customer Portal, or one of
 * its pages directly, so that an application offers each thing where it belongs and sends the
 * customer to Stripe only for it (#851, #855).
 *
 * <ul>
 *   <li>{@code seats} and {@code interval}, alone or together: Stripe's confirmation of that
 *       change of the subscription, with the amount;</li>
 *   <li>{@code flow}: {@code payment_method_update}, {@code subscription_update} or
 *       {@code subscription_cancel}, the page of the portal for it;</li>
 *   <li>nothing: the home of the portal.</li>
 * </ul>
 *
 * @param seats    the new number of seats, or {@code null}
 * @param interval the new billing interval, {@code "month"} or {@code "year"}, or {@code null}
 * @param flow     the page of the portal to open, or {@code null}
 */
public record PortalRequest(Long seats, String interval, String flow) {

    public static final String PAYMENT_METHOD_UPDATE = "payment_method_update";
    public static final String SUBSCRIPTION_UPDATE = "subscription_update";
    public static final String SUBSCRIPTION_CANCEL = "subscription_cancel";

    private static final Set<String> FLOWS = Set.of(PAYMENT_METHOD_UPDATE, SUBSCRIPTION_UPDATE, SUBSCRIPTION_CANCEL);

    /** Why a request is refused: the HTTP status and the message. */
    public record Refusal(int status, String message) {
    }

    /** A change of the subscription the customer confirms on Stripe: its seats, its interval, or both. */
    public boolean isChange() {
        return seats != null || interval != null;
    }

    /** Whether the request needs an active subscription: every page but the home and the payment method. */
    public boolean needsSubscription() {
        return isChange() || SUBSCRIPTION_UPDATE.equals(flow) || SUBSCRIPTION_CANCEL.equals(flow);
    }

    /**
     * Reads the request from the body, which is optional and so are its fields.
     *
     * @param body the request body, or {@code null}
     * @return the request
     * @throws IllegalArgumentException with the message for a {@code 400}, when a field is not what it must be
     */
    public static PortalRequest of(BsonDocument body) {
        if (body == null) {
            return new PortalRequest(null, null, null);
        }

        Long seats = null;
        if (body.containsKey("seats")) {
            var s = body.get("seats");
            if (s == null || !(s.isInt32() || s.isInt64())) {
                throw new IllegalArgumentException("'seats' must be an integer");
            }
            seats = s.isInt32() ? s.asInt32().getValue() : s.asInt64().getValue();
        }

        String interval = null;
        if (body.containsKey("interval")) {
            var i = body.get("interval");
            if (i == null || !i.isString() || !("month".equals(i.asString().getValue()) || "year".equals(i.asString().getValue()))) {
                throw new IllegalArgumentException("'interval' must be 'month' or 'year'");
            }
            interval = i.asString().getValue();
        }

        String flow = null;
        if (body.containsKey("flow")) {
            var f = body.get("flow");
            if (f == null || !f.isString() || !FLOWS.contains(f.asString().getValue())) {
                throw new IllegalArgumentException("'flow' must be one of payment_method_update, subscription_update, subscription_cancel");
            }
            flow = f.asString().getValue();
        }

        if (flow != null && (seats != null || interval != null)) {
            throw new IllegalArgumentException("'flow' opens a page of the portal: it cannot come with 'seats' or 'interval'");
        }
        return new PortalRequest(seats, interval, flow);
    }

    /**
     * Whether the request may go to Stripe for this subscription, checked before anything is asked
     * of Stripe: the seats with the bounds of the checkout ({@link SeatChange}), the interval
     * against the prices of the plan.
     *
     * @return {@code null} when it may, otherwise why not
     */
    public Refusal check(SubscriptionState state, Map<String, PlanConfig> plans, int licensedCount) {
        if (!needsSubscription()) {
            return null;
        }
        if (state == null || !state.isActive() || state.stripeSubscriptionId() == null) {
            return new Refusal(HttpStatus.SC_CONFLICT, isChange()
                    ? "no active subscription: seats and interval are chosen at checkout"
                    : "no active subscription");
        }
        if (seats != null) {
            var refusal = SeatChange.check(state, plans, licensedCount, seats);
            // the same seats are fine when the interval changes with them
            if (refusal != null && !(interval != null && seats == state.seats())) {
                return new Refusal(refusal.status(), refusal.message());
            }
        }
        if (interval != null) {
            var plan = plans == null ? null : plans.get(state.plan());
            if (plan == null || plan.priceId(interval) == null) {
                return new Refusal(HttpStatus.SC_CONFLICT, "the plan '" + state.plan() + "' has no price billed by the " + interval);
            }
            if (interval.equals(plan.intervalOf(state.priceId()))) {
                return new Refusal(HttpStatus.SC_BAD_REQUEST, "the subscription is already billed by the " + interval);
            }
        }
        return null;
    }

    /**
     * The page of the portal this request opens, as Stripe's {@code flow_data}; {@code null} for
     * the home of the portal. After it, Stripe sends the customer back to {@code returnUrl}.
     *
     * @param subscriptionId the Stripe subscription, for every flow but the payment method
     * @param itemId         the item of the subscription to change, for a change
     * @param priceId        the price of the new interval, for a change of interval
     * @param returnUrl      where Stripe sends the customer back
     */
    public FlowData flowData(String subscriptionId, String itemId, String priceId, String returnUrl) {
        if (!isChange() && flow == null) {
            return null;
        }
        var flowData = FlowData.builder()
                .setAfterCompletion(FlowData.AfterCompletion.builder()
                        .setType(FlowData.AfterCompletion.Type.REDIRECT)
                        .setRedirect(FlowData.AfterCompletion.Redirect.builder().setReturnUrl(returnUrl).build())
                        .build());

        if (isChange()) {
            var item = FlowData.SubscriptionUpdateConfirm.Item.builder().setId(itemId);
            if (seats != null) {
                item.setQuantity(seats);
            }
            if (interval != null) {
                item.setPrice(priceId);
            }
            return flowData.setType(FlowData.Type.SUBSCRIPTION_UPDATE_CONFIRM)
                    .setSubscriptionUpdateConfirm(FlowData.SubscriptionUpdateConfirm.builder()
                            .setSubscription(subscriptionId)
                            .addItem(item.build())
                            .build())
                    .build();
        }
        return switch (flow) {
            case SUBSCRIPTION_UPDATE -> flowData.setType(FlowData.Type.SUBSCRIPTION_UPDATE)
                    .setSubscriptionUpdate(FlowData.SubscriptionUpdate.builder().setSubscription(subscriptionId).build())
                    .build();
            case SUBSCRIPTION_CANCEL -> flowData.setType(FlowData.Type.SUBSCRIPTION_CANCEL)
                    .setSubscriptionCancel(FlowData.SubscriptionCancel.builder().setSubscription(subscriptionId).build())
                    .build();
            default -> flowData.setType(FlowData.Type.PAYMENT_METHOD_UPDATE).build();
        };
    }

    /** {@code flow_data} as the map sent to Stripe, for the tests. */
    static Map<String, Object> flowMap(FlowData flowData) {
        return SessionCreateParams.builder().setCustomer("cus_x").setFlowData(flowData).build().toMap();
    }
}
