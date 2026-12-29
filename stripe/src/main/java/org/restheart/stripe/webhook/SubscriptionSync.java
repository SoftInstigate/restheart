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

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.StoredSubscription;
import org.restheart.plugins.stripe.SubscriptionOwner;
import org.restheart.plugins.stripe.SubscriptionOwnerProvider;
import org.restheart.plugins.stripe.SubscriptionState;
import org.restheart.stripe.util.AutoLicense;
import org.restheart.stripe.util.Seats;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.stripe.exception.StripeException;
import com.stripe.model.Subscription;
import com.stripe.model.SubscriptionItem;

/**
 * Brings the stored subscription state of an entity to what Stripe says now.
 *
 * <p>Stripe delivers events in any order and more than once, and tells integrations neither to
 * depend on the order nor to derive it from {@code created}: the payload of an event is a
 * snapshot that can be stale when it is processed. So an event only starts a sync, and the sync
 * reads the state from Stripe (#853).
 *
 * <p>Two deliveries can be processed at once, and a read of Stripe is a picture of one moment:
 * the one that read first must not write last. The write is therefore conditional on the
 * revision read before Stripe was read; when another sync wrote meanwhile, this one starts again.
 * A write that succeeds was read from Stripe after every write already stored, so the newest
 * read wins, on any number of nodes and with no clock involved.
 */
public final class SubscriptionSync {

    private static final Logger LOGGER = LoggerFactory.getLogger(SubscriptionSync.class);

    /** How many times a sync starts again when another one writes first. */
    static final int ATTEMPTS = 5;

    private SubscriptionSync() {
    }

    /**
     * What a sync did.
     *
     * @param previous the state stored before
     * @param current  the state stored now
     * @param changed  whether the state changed: {@code false} when Stripe says what was already
     *                 stored, as for a duplicate event
     */
    public record Outcome(SubscriptionState previous, SubscriptionState current, boolean changed) {
    }

    /** Stripe could not be read: the delivery fails and Stripe sends the event again. */
    public static final class StripeUnreadable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        StripeUnreadable(String customerId, StripeException cause) {
            super("could not read the subscriptions of customer " + customerId + " from Stripe: " + cause.getMessage(), cause);
        }
    }

    /** Other syncs kept writing first: the delivery fails and Stripe sends the event again. */
    public static final class Contended extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Contended(SubscriptionOwner owner) {
            super("the subscription of entity " + owner.id() + " kept changing during " + ATTEMPTS + " attempts to sync it");
        }
    }

    /**
     * Reads the customer's subscription in force from Stripe and stores its state.
     *
     * @param provider      the owner provider
     * @param owner         the entity
     * @param customerId    its Stripe Customer id
     * @param reader        reads Stripe
     * @param plans         the effective plan catalog
     * @param defaultPlanId the effective default plan
     * @return the state before and after
     * @throws StripeUnreadable if Stripe cannot be read
     * @throws Contended        if other syncs wrote first at every attempt
     */
    public static Outcome run(SubscriptionOwnerProvider provider, SubscriptionOwner owner, String customerId,
                              SubscriptionReader reader, Map<String, PlanConfig> plans, String defaultPlanId) {
        for (var attempt = 1;attempt <= ATTEMPTS;attempt++) {
            // the revision first, then Stripe: what Stripe answers is newer than every write up to this revision
            var stored = provider.readStoredSubscription(owner, defaultPlanId);
            var previous = stored.state();

            Optional<Subscription> inForce;
            try {
                inForce = reader.current(customerId);
            } catch (StripeException e) {
                throw new StripeUnreadable(customerId, e);
            }

            var licensedCount = provider.licensedCount(owner);
            var current = fitted(inForce
                    .map(subscription -> stateOf(subscription, previous, licensedCount, plans))
                    .orElseGet(() -> withoutSubscription(previous, licensedCount, plans, defaultPlanId)), plans);

            // an entity that never had a subscription and has none: nothing to store
            if (inForce.isEmpty() && previous.stripeSubscriptionId() == null) {
                return new Outcome(previous, previous, false);
            }
            // written also when nothing changed: the write stamps when Stripe was read, which is
            // what tells a state worth reading again from one just read (#857)
            if (provider.writeSubscription(owner, current, stored.revision())) {
                return new Outcome(previous, current, !current.equals(previous));
            }
            LOGGER.debug("[stripe] sync of entity {}: another write got in first, attempt {} of {}", owner.id(), attempt, ATTEMPTS);
        }
        throw new Contended(owner);
    }

    /** How old a state read from Stripe may be before a read of it reads Stripe again. */
    static final Duration MAX_AGE = Duration.ofHours(24);

    /**
     * Whether a stored state is worth reading again from Stripe before it is served (#857).
     *
     * <p>The state is written when an event arrives, and Stripe gives up on an event it cannot
     * deliver for days. A state left behind that way is found here, with no schedule and no list
     * of events to go through: a subscription whose trial or period ended after it was last
     * read has changed on Stripe for sure, and one last read more than a day ago may have.
     * An entity without a subscription has nothing to read again.
     *
     * @param stored the stored state, with when it was last read from Stripe
     * @param now    the present moment
     */
    public static boolean isStale(StoredSubscription stored, Instant now) {
        var state = stored.state();
        if (state == null || state.stripeSubscriptionId() == null) {
            return false;
        }
        var syncedAt = stored.syncedAt();
        if (syncedAt == null || syncedAt.plus(MAX_AGE).isBefore(now)) {
            return true;
        }
        return endedSince(state.trialEnd(), syncedAt, now) || endedSince(state.currentPeriodEnd(), syncedAt, now);
    }

    private static boolean endedSince(Instant end, Instant syncedAt, Instant now) {
        return end != null && end.isAfter(syncedAt) && !end.isAfter(now);
    }

    /** The state of a subscription read from Stripe. */
    static SubscriptionState stateOf(Subscription subscription, SubscriptionState previous, int licensedCount,
                                     Map<String, PlanConfig> plans) {
        var items = subscription.getItems() != null && subscription.getItems().getData() != null
                ? subscription.getItems().getData()
                : List.<SubscriptionItem>of();
        var item = items.isEmpty() ? null : items.get(0);

        var priceId = item != null && item.getPrice() != null ? item.getPrice().getId() : null;
        var attribution = planOfPrice(plans, priceId);

        String planId;
        if (attribution.isPresent()) {
            planId = attribution.get();
        } else {
            planId = previous.plan();
            if (priceId != null) {
                LOGGER.warn("[stripe] subscription {} carries unrecognised price id {} — keeping previous plan {}",
                        subscription.getId(), priceId, planId);
            }
        }

        var seats = item != null && item.getQuantity() != null ? item.getQuantity().intValue() : 1;
        var currentPeriodEnd = item != null && item.getCurrentPeriodEnd() != null
                ? Instant.ofEpochSecond(item.getCurrentPeriodEnd())
                : null;
        var trialEnd = subscription.getTrialEnd() != null ? Instant.ofEpochSecond(subscription.getTrialEnd()) : null;
        var cancelAtPeriodEnd = Boolean.TRUE.equals(subscription.getCancelAtPeriodEnd());

        var limitProbe = new SubscriptionState(planId, priceId, subscription.getStatus(), subscription.getId(),
                trialEnd, currentPeriodEnd, seats, cancelAtPeriodEnd, previous.overLimitSince());
        var limit = Seats.limit(plans.get(planId), limitProbe);
        var overLimitSince = overLimitSince(previous.overLimitSince(), limit, licensedCount);

        return new SubscriptionState(planId, priceId, subscription.getStatus(), subscription.getId(),
                trialEnd, currentPeriodEnd, seats, cancelAtPeriodEnd, overLimitSince);
    }

    /**
     * The state of an entity whose customer has no subscription in force: what is stored when it
     * never had one, otherwise the default plan, as canceled.
     */
    static SubscriptionState withoutSubscription(SubscriptionState previous, int licensedCount,
                                                 Map<String, PlanConfig> plans, String defaultPlanId) {
        if (previous.stripeSubscriptionId() == null) {
            return previous;
        }
        var limit = Seats.limit(plans.get(defaultPlanId), SubscriptionState.defaultFor(defaultPlanId));
        return new SubscriptionState(defaultPlanId, null, "canceled", null, null, null, 1, false,
                overLimitSince(previous.overLimitSince(), limit, licensedCount));
    }

    /**
     * On a plan with seats.auto-license the licences are brought within the seats right after the
     * state is written, so the entity is never over the limit: no over-limit date.
     */
    private static SubscriptionState fitted(SubscriptionState state, Map<String, PlanConfig> plans) {
        if (state.overLimitSince() == null || !AutoLicense.enabled(plans.get(state.plan()))) {
            return state;
        }
        return new SubscriptionState(state.plan(), state.priceId(), state.status(), state.stripeSubscriptionId(),
                state.trialEnd(), state.currentPeriodEnd(), state.seats(), state.cancelAtPeriodEnd(), null);
    }

    /**
     * The plan a price id belongs to, in the effective catalog of the delivery: on a multi-tenant
     * node the tenant's plans, which the node's own configuration does not hold.
     */
    static Optional<String> planOfPrice(Map<String, PlanConfig> plans, String priceId) {
        if (priceId == null || priceId.isBlank() || plans == null) {
            return Optional.empty();
        }
        return plans.entrySet().stream()
                .filter(e -> priceId.equals(e.getValue().priceIdMonthly()) || priceId.equals(e.getValue().priceIdAnnual()))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    private static Instant overLimitSince(Instant previousOverLimitSince, Integer limit, int licensedCount) {
        if (limit == null || licensedCount <= limit) {
            return null;
        }
        return previousOverLimitSince != null ? previousOverLimitSince : Instant.now();
    }
}
