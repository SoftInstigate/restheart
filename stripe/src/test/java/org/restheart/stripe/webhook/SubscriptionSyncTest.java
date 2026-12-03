package org.restheart.stripe.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.bson.BsonObjectId;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.restheart.plugins.stripe.BillingScope;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.StoredSubscription;
import org.restheart.plugins.stripe.SubscriptionOwner;
import org.restheart.plugins.stripe.SubscriptionOwnerProvider;
import org.restheart.plugins.stripe.SubscriptionState;

import com.stripe.exception.ApiConnectionException;
import com.stripe.model.Subscription;
import com.stripe.net.ApiResource;

/**
 * A sync stores what Stripe says now, whatever event started it and whatever was stored (#853).
 */
class SubscriptionSyncTest {

    private static final SubscriptionOwner TEAM = new SubscriptionOwner(new BsonObjectId(),
            new BillingScope("db", "teams"), "Crew", "owner@example.com", "cus_1");

    private static final Map<String, PlanConfig> PLANS = Map.of(
            "free", PlanConfig.fromMap(Map.of("seats", Map.of("mode", "capped", "max", 1))),
            "pro", PlanConfig.fromMap(Map.of("price-id-monthly", "price_month", "seats", Map.of("mode", "per_seat"))));

    private static final SubscriptionState FREE = SubscriptionState.defaultFor("free");

    private static Subscription stripe(String id, String status, int quantity, Long trialEnd) {
        return ApiResource.GSON.fromJson("""
                {"id": "%s", "object": "subscription", "customer": "cus_1", "status": "%s", "created": 1796291000,
                 "cancel_at_period_end": false, "trial_end": %s,
                 "items": {"object": "list", "data": [{"id": "si_1", "object": "subscription_item", "quantity": %d,
                   "current_period_end": 1798970000, "price": {"id": "price_month", "object": "price"}}]}}
                """.formatted(id, status, trialEnd, quantity), Subscription.class);
    }

    private static SubscriptionOwnerProvider storing(SubscriptionState state, long revision) {
        var provider = mock(SubscriptionOwnerProvider.class);
        when(provider.readStoredSubscription(TEAM, "free")).thenReturn(new StoredSubscription(state, revision));
        when(provider.licensedCount(TEAM)).thenReturn(1);
        when(provider.writeSubscription(eq(TEAM), any(), anyLong())).thenReturn(true);
        return provider;
    }

    private static SubscriptionState written(SubscriptionOwnerProvider provider, long atRevision) {
        var state = ArgumentCaptor.forClass(SubscriptionState.class);
        verify(provider).writeSubscription(eq(TEAM), state.capture(), eq(atRevision));
        return state.getValue();
    }

    @Test
    void aTrialIsStoredAsTrialing_whateverEventStartedTheSync() {
        // the trial's invoice of zero is paid while the subscription is trialing: the event that
        // starts the sync does not matter, Stripe's answer does
        var provider = storing(FREE, 0);

        var outcome = SubscriptionSync.run(provider, TEAM, "cus_1",
                c -> Optional.of(stripe("sub_1", "trialing", 1, 1798882000L)), PLANS, "free");

        assertTrue(outcome.changed());
        var state = written(provider, 0);
        assertEquals("trialing", state.status());
        assertEquals("pro", state.plan());
        assertTrue(state.isTrialing());
        assertEquals(1798882000L, state.trialEnd().getEpochSecond());
    }

    @Test
    void aStoredStateThatIsNotStripesIsCorrected() {
        // what the old handler left behind: active, written from invoice.payment_succeeded
        var wrong = new SubscriptionState("pro", "price_month", "active", "sub_1", null, null, 1, false, null);
        var provider = storing(wrong, 0);

        SubscriptionSync.run(provider, TEAM, "cus_1", c -> Optional.of(stripe("sub_1", "trialing", 1, 1798882000L)), PLANS, "free");

        assertEquals("trialing", written(provider, 0).status());
    }

    @Test
    void aDuplicateChangesNothing_andStampsThatStripeWasRead() {
        var provider = storing(FREE, 0);
        var first = SubscriptionSync.run(provider, TEAM, "cus_1", c -> Optional.of(stripe("sub_1", "active", 2, null)), PLANS, "free");

        var again = storing(first.current(), 1);
        var outcome = SubscriptionSync.run(again, TEAM, "cus_1", c -> Optional.of(stripe("sub_1", "active", 2, null)), PLANS, "free");

        assertFalse(outcome.changed(), "no change: no notification, whatever the number of deliveries");
        assertEquals(first.current(), outcome.current());
        // the same state is written again: the write records when Stripe was last read (#857)
        assertEquals(first.current(), written(again, 1));
    }

    // ── a state worth reading again (#857) ──────────────────────────────────

    private static final Instant NOW = Instant.parse("2027-01-10T12:00:00Z");

    private static StoredSubscription stored(String trialEnd, String periodEnd, String syncedAt) {
        var state = new SubscriptionState("pro", "price_month", trialEnd != null ? "trialing" : "active", "sub_1",
                trialEnd != null ? Instant.parse(trialEnd) : null, periodEnd != null ? Instant.parse(periodEnd) : null, 1, false, null);
        return new StoredSubscription(state, 3, syncedAt != null ? Instant.parse(syncedAt) : null);
    }

    @Test
    void aStateJustReadIsNotStale() {
        assertFalse(SubscriptionSync.isStale(stored(null, "2027-02-01T00:00:00Z", "2027-01-10T08:00:00Z"), NOW));
    }

    @Test
    void aTrialOrAPeriodThatEndedSinceTheLastReadMakesTheStateStale() {
        // the trial ended yesterday and the state still says trialing: the event never came
        assertTrue(SubscriptionSync.isStale(stored("2027-01-10T09:00:00Z", "2027-01-10T09:00:00Z", "2027-01-10T08:00:00Z"), NOW));
        assertTrue(SubscriptionSync.isStale(stored(null, "2027-01-10T11:59:00Z", "2027-01-10T08:00:00Z"), NOW));
        // an end already past when Stripe was last read does not count again
        assertFalse(SubscriptionSync.isStale(stored("2027-01-09T00:00:00Z", "2027-02-01T00:00:00Z", "2027-01-10T08:00:00Z"), NOW));
    }

    @Test
    void aStateReadMoreThanADayAgo_orNeverStamped_isStale() {
        assertTrue(SubscriptionSync.isStale(stored(null, "2027-02-01T00:00:00Z", "2027-01-09T11:00:00Z"), NOW));
        assertTrue(SubscriptionSync.isStale(stored(null, "2027-02-01T00:00:00Z", null), NOW));
    }

    @Test
    void anEntityWithoutASubscriptionHasNothingToReadAgain() {
        assertFalse(SubscriptionSync.isStale(new StoredSubscription(FREE, 0, null), NOW));
    }

    @Test
    void theSeatsAreStripes() {
        var two = new SubscriptionState("pro", "price_month", "active", "sub_1", null, null, 2, false, null);
        var provider = storing(two, 5);

        SubscriptionSync.run(provider, TEAM, "cus_1", c -> Optional.of(stripe("sub_1", "active", 3, null)), PLANS, "free");

        assertEquals(3, written(provider, 5).seats());
    }

    @Test
    void whenAnotherSyncWritesFirst_thisOneReadsStripeAgain() {
        // this sync read "past_due"; before it wrote, another one stored "active". Its write is
        // refused, and it must not insist with what it read: it reads the revision and Stripe again
        var provider = mock(SubscriptionOwnerProvider.class);
        var pastDue = new SubscriptionState("pro", "price_month", "past_due", "sub_1", null,
                java.time.Instant.ofEpochSecond(1798970000), 1, false, null);
        var storedActive = new SubscriptionState("pro", "price_month", "active", "sub_1", null, null, 1, false, null);
        when(provider.readStoredSubscription(TEAM, "free"))
                .thenReturn(new StoredSubscription(storedActive, 3))
                .thenReturn(new StoredSubscription(pastDue, 4));
        when(provider.licensedCount(TEAM)).thenReturn(1);
        when(provider.writeSubscription(eq(TEAM), any(), eq(3L))).thenReturn(false);
        when(provider.writeSubscription(eq(TEAM), any(), eq(4L))).thenReturn(true);

        var answers = new ArrayDeque<>(List.of(stripe("sub_1", "past_due", 1, null), stripe("sub_1", "active", 1, null)));
        var outcome = SubscriptionSync.run(provider, TEAM, "cus_1", c -> Optional.of(answers.poll()), PLANS, "free");

        assertTrue(answers.isEmpty(), "Stripe is read again after a refused write");
        assertEquals("active", outcome.current().status());
        assertEquals("past_due", outcome.previous().status());
        verify(provider, times(2)).writeSubscription(eq(TEAM), any(), anyLong());
    }

    @Test
    void aSyncThatNeverGetsToWriteFails_soStripeDeliversAgain() {
        var provider = storing(FREE, 0);
        when(provider.writeSubscription(eq(TEAM), any(), anyLong())).thenReturn(false);

        assertThrows(SubscriptionSync.Contended.class, () -> SubscriptionSync.run(provider, TEAM, "cus_1",
                c -> Optional.of(stripe("sub_1", "active", 1, null)), PLANS, "free"));
        verify(provider, times(SubscriptionSync.ATTEMPTS)).writeSubscription(eq(TEAM), any(), anyLong());
    }

    @Test
    void whenStripeCannotBeRead_nothingIsWrittenAndTheSyncFails() {
        var provider = storing(FREE, 0);

        assertThrows(SubscriptionSync.StripeUnreadable.class, () -> SubscriptionSync.run(provider, TEAM, "cus_1", c -> {
            throw new ApiConnectionException("timeout");
        }, PLANS, "free"));
        verify(provider, never()).writeSubscription(any(), any(), anyLong());
    }

    @Test
    void withNoSubscriptionInForce_anEntityThatHadOneGoesBackToTheDefaultPlan() {
        var paid = new SubscriptionState("pro", "price_month", "active", "sub_1", null, null, 3, false, null);
        var provider = storing(paid, 2);

        var outcome = SubscriptionSync.run(provider, TEAM, "cus_1", c -> Optional.empty(), PLANS, "free");

        var state = written(provider, 2);
        assertEquals("free", state.plan());
        assertEquals("canceled", state.status());
        assertEquals(1, state.seats());
        assertEquals(null, state.stripeSubscriptionId());
        assertEquals("pro", outcome.previous().plan());
    }

    @Test
    void withNoSubscriptionInForce_anEntityThatNeverHadOneIsLeftAsItIs() {
        var provider = storing(FREE, 0);

        var outcome = SubscriptionSync.run(provider, TEAM, "cus_1", c -> Optional.empty(), PLANS, "free");

        assertFalse(outcome.changed());
        verify(provider, never()).writeSubscription(any(), any(), anyLong());
    }

    @Test
    void anUnknownPriceKeepsThePlanStored() {
        var gold = new SubscriptionState("pro", "price_month", "active", "sub_1", null, null, 1, false, null);
        var provider = storing(gold, 1);
        var other = ApiResource.GSON.fromJson("""
                {"id": "sub_1", "object": "subscription", "status": "active", "created": 1,
                 "items": {"object": "list", "data": [{"id": "si_1", "object": "subscription_item", "quantity": 1,
                   "price": {"id": "price_unknown", "object": "price"}}]}}
                """, Subscription.class);

        SubscriptionSync.run(provider, TEAM, "cus_1", c -> Optional.of(other), PLANS, "free");

        var state = written(provider, 1);
        assertEquals("pro", state.plan());
        assertEquals("price_unknown", state.priceId());
    }
}
