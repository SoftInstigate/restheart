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

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.stripe.exception.StripeException;
import com.stripe.model.Subscription;
import com.stripe.net.RequestOptions;
import com.stripe.param.SubscriptionListParams;

/**
 * The subscription in force of a Stripe customer, read from Stripe.
 */
public final class StripeSubscriptions {

    private static final Logger LOGGER = LoggerFactory.getLogger(StripeSubscriptions.class);

    /** The statuses of a subscription that is over for good. */
    private static final Set<String> ENDED = Set.of("canceled", "incomplete_expired");

    private StripeSubscriptions() {
    }

    /**
     * Lists the customer's subscriptions and returns the one in force.
     *
     * <p>The list, and not a retrieve by id: Stripe documents the top-level lists of API v1 as
     * immediately consistent and names the list APIs for read-after-write flows. All statuses are
     * asked for, because the list leaves the canceled ones out by default and an owner whose
     * subscriptions are all canceled must be told apart from one Stripe could not answer for.
     *
     * @param customerId the Stripe Customer id
     * @param options    the request options, with the API key of the request
     * @return the subscription in force, or empty when the customer has none
     * @throws StripeException if Stripe cannot be read
     */
    public static Optional<Subscription> current(String customerId, RequestOptions options) throws StripeException {
        var params = SubscriptionListParams.builder()
                .setCustomer(customerId)
                .setStatus(SubscriptionListParams.Status.ALL)
                .setLimit(100L)
                .build();
        var page = Subscription.list(params, options);
        if (Boolean.TRUE.equals(page.getHasMore())) {
            LOGGER.warn("[stripe] customer {} has more than 100 subscriptions: only the newest 100 are considered", customerId);
        }
        return inForce(page.getData());
    }

    /**
     * The subscription in force among those of one customer: the newest that has not ended.
     *
     * <p>An entity holds one subscription. A customer can still have several in Stripe, an old
     * canceled one beside the one started after it: the ended ones never count, whatever event
     * brought the sync here.
     */
    public static Optional<Subscription> inForce(List<Subscription> subscriptions) {
        if (subscriptions == null) {
            return Optional.empty();
        }
        return subscriptions.stream()
                .filter(s -> s.getStatus() != null && !ENDED.contains(s.getStatus()))
                .max(Comparator.comparing((Subscription s) -> s.getCreated() != null ? s.getCreated() : 0L)
                        .thenComparing(s -> s.getId() != null ? s.getId() : ""));
    }
}
