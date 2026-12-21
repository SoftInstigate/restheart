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

import java.util.Optional;

import com.stripe.exception.StripeException;
import com.stripe.model.Subscription;

/**
 * Reads from Stripe, now, the subscription in force of a customer.
 *
 * <p>A webhook event says that something changed for a customer; what changed is read here,
 * never taken from the event (#853).
 */
@FunctionalInterface
public interface SubscriptionReader {

    /**
     * @param customerId the Stripe Customer id
     * @return the customer's subscription in force, or empty when the customer has none
     * @throws StripeException if Stripe cannot be read: the delivery must fail, so that Stripe
     *                         sends the event again
     */
    Optional<Subscription> current(String customerId) throws StripeException;
}
