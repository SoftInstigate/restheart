/*-
 * ========================LICENSE_START=================================
 * restheart-commons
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
package org.restheart.plugins.stripe;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.restheart.exchange.ServiceRequest;

/**
 * Service Provider Interface for resolving <em>who owns a subscription</em> and where its
 * billing state is stored.
 *
 * <p>Implementations control how the paying entity is resolved from a request or from a
 * Stripe Customer id, whether a caller may manage its billing, and how the Stripe Customer
 * linkage, the subscription state, and seat licences are persisted. {@code restheart-stripe}
 * consults this interface for every billing operation.
 *
 * <p>A default implementation ({@code DefaultSubscriptionOwnerProvider}, in
 * {@code restheart-stripe}) is backed by the {@code restheart-accounts} team: the entity is
 * the team resolved from the configured team claim, ownership follows
 * {@code accountsConfig.ownership-role}, and state is stored on the team document. Custom
 * implementations can be registered at startup via:
 *
 * <pre>{@code
 * @RegisterPlugin(name = "myBillingOwnerProvider", description = "...")
 * public class MyBillingOwnerProvider implements SubscriptionOwnerProvider, Initializer {
 *     @Inject("stripeService") private SubscriptionOwnerProviderRegistry stripeService;
 *
 *     @Override
 *     public void init() {
 *         stripeService.registerSubscriptionOwnerProvider(this);
 *     }
 *     // ... implement methods ...
 * }
 * }</pre>
 *
 * <p>If no custom provider is registered, {@code restheart-stripe} falls back to the
 * built-in {@code DefaultSubscriptionOwnerProvider}.
 *
 * @see SubscriptionOwnerProviderRegistry
 * @see SubscriptionOwner
 * @see BillingScope
 */
public interface SubscriptionOwnerProvider {

    // ── resolution: scope in, entity out ────────────────────────────────────

    /**
     * Resolves the paying entity for the given request.
     *
     * <p>Takes the request rather than a user id because implementations differ in what
     * they read: the default one reads a JWT team claim, another might read a header,
     * a path segment, or the authenticated principal's own properties.
     *
     * @param req   the incoming request
     * @param scope where to resolve the entity, from the effective {@code stripeConfig}
     * @return the resolved entity, or empty if the caller has none
     */
    Optional<SubscriptionOwner> fromRequest(ServiceRequest<?> req, BillingScope scope);

    /**
     * Resolves the paying entity holding the given Stripe Customer id. Used on the
     * webhook path, which has no request and no authenticated principal.
     *
     * @param scope            where to resolve the entity
     * @param stripeCustomerId the {@code cus_xxx} value
     * @return the resolved entity, or empty if not found
     */
    Optional<SubscriptionOwner> byStripeCustomerId(BillingScope scope, String stripeCustomerId);

    /**
     * Resolves the paying entity with the given id — used to resolve a Checkout
     * session's {@code client_reference_id} on the webhook path.
     *
     * @param scope   where to resolve the entity
     * @param ownerId the entity id, as a string (e.g. an ObjectId hex string)
     * @return the resolved entity, or empty if not found
     */
    Optional<SubscriptionOwner> byId(BillingScope scope, String ownerId);

    /**
     * Whether the caller may manage this entity's billing: open the Customer Portal,
     * start a checkout, or grant/revoke a seat licence. Spending money, or consuming a
     * scarce resource, is not something every member of an entity should be able to do.
     *
     * @param req   the incoming request
     * @param owner the resolved entity
     * @return {@code true} if the caller may manage {@code owner}'s billing
     */
    boolean canManageBilling(ServiceRequest<?> req, SubscriptionOwner owner);

    // ── persistence: the provider decides where the Stripe linkage and state live ──

    /**
     * Links a newly created Stripe Customer to this entity.
     *
     * <p>Must be atomic and idempotent: if a concurrent call already linked one, keep it
     * and return that value rather than overwriting — this is what makes it safe for two
     * simultaneous first checkouts to both call this method, since only one Customer must
     * win. Callers use the return value, not the argument, so a losing racer transparently
     * proceeds with the winner's Customer.
     *
     * @param owner            the entity to link
     * @param stripeCustomerId a candidate Stripe Customer id
     * @return the effective, persisted Stripe Customer id for this entity
     */
    String linkStripeCustomer(SubscriptionOwner owner, String stripeCustomerId);

    /**
     * @param owner        the entity
     * @param defaultPlanId the effective default plan id (the module resolves per-tenant
     *                      overrides before calling this — the provider does not read
     *                      {@code StripeConfigData} itself)
     * @return the current subscription state, never {@code null} — the {@code defaultPlanId}
     *         state when the entity has no subscription
     */
    SubscriptionState readSubscription(SubscriptionOwner owner, String defaultPlanId);

    /**
     * The stored subscription state together with its revision, read in one go: the pair a sync
     * needs for its conditional write.
     *
     * @param owner         the entity
     * @param defaultPlanId the effective default plan id
     * @return the state (the {@code defaultPlanId} state when there is none) and its revision,
     *         {@code 0} for a state never written by a sync
     */
    StoredSubscription readStoredSubscription(SubscriptionOwner owner, String defaultPlanId);

    /**
     * Replaces the subscription state if its revision is still {@code revision}, and increments it.
     *
     * <p>The state is read from Stripe at each event, never taken from the event (Stripe delivers
     * events in any order, and tells integrations not to order them by {@code created}). Two
     * deliveries can be processed at once: each reads the revision, then reads Stripe, then
     * writes here. A write that succeeds was read from Stripe after every write already stored,
     * so the newest read wins; one that fails starts again from a new read (#853).
     *
     * @param owner    the entity
     * @param state    the state read from Stripe
     * @param revision the revision read with {@link #readStoredSubscription} before reading Stripe
     * @return {@code false} if another write got in between: read again and retry
     */
    boolean writeSubscription(SubscriptionOwner owner, SubscriptionState state, long revision);

    /**
     * Records that the notice of a trial about to end was sent for the trial ending at
     * {@code trialEnd}, once.
     *
     * @param owner    the entity
     * @param trialEnd the end of the trial the notice is about
     * @return {@code true} the first time for this {@code trialEnd}; {@code false} if it was
     *         already recorded, as for a redelivered event
     */
    boolean markTrialWillEndNotified(SubscriptionOwner owner, Instant trialEnd);

    // ── seat licensing ───────────────────────────────────────────────────────

    /**
     * Grants a seat licence to a membership of this entity.
     *
     * <p>Must test availability and write in a single atomic operation — a check
     * followed by a separate write is a race between two concurrent grants on the
     * last available seat.
     *
     * @param owner  the entity
     * @param userId the member to licence
     * @param limit  the plan's seat limit ({@code null} for unlimited); comes from module
     *               configuration, which the provider does not read itself
     * @return the outcome — see {@link LicenseGrantResult}
     */
    LicenseGrantResult grantLicense(SubscriptionOwner owner, String userId, Integer limit);

    /**
     * Revokes a member's seat licence. A no-op if the member was not licensed.
     *
     * @param owner  the entity
     * @param userId the member to revoke
     */
    void revokeLicense(SubscriptionOwner owner, String userId);

    /**
     * @param owner the entity
     * @return the number of currently licensed members
     */
    int licensedCount(SubscriptionOwner owner);

    /**
     * @param owner the entity
     * @return the ids of currently licensed members
     */
    List<String> licensedUserIds(SubscriptionOwner owner);

    /**
     * The members without a seat licence, in the order they joined: the ones
     * {@code seats.auto-license} licenses when seats are free. A provider that does not override
     * this gets no automatic licences.
     *
     * @param owner the entity
     * @return the ids of the members without a licence
     */
    default List<String> unlicensedUserIds(SubscriptionOwner owner) {
        return List.of();
    }

    /**
     * @param owner  the entity
     * @param userId a member id
     * @return {@code true} if that member currently holds a seat licence
     */
    boolean isLicensed(SubscriptionOwner owner, String userId);

    // ── language ─────────────────────────────────────────────────────────────

    /**
     * The language the entity's billing contact chose: the emails to
     * {@link SubscriptionOwner#ownerEmail()} are written in it, and Stripe is told about it.
     *
     * <p>Asked only when an email is about to be sent or a Stripe Customer created, never on
     * the path of an ordinary request: an implementation may read the database here.
     *
     * @param owner the entity
     * @return a language code of 2 to 5 letters, or empty when the contact has none; the
     *         default implementation knows none
     */
    default Optional<String> locale(SubscriptionOwner owner) {
        return Optional.empty();
    }
}
