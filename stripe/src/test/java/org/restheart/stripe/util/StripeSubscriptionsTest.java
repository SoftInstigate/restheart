package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.stripe.model.Subscription;

/**
 * Among a customer's subscriptions the one in force is the newest that has not ended, whatever
 * the order Stripe lists them in (#853).
 */
class StripeSubscriptionsTest {

    private static Subscription sub(String id, String status, long created) {
        var s = new Subscription();
        s.setId(id);
        s.setStatus(status);
        s.setCreated(created);
        return s;
    }

    @Test
    void anOldCanceledSubscriptionNeverHidesTheOneStartedAfterIt() {
        var canceled = sub("sub_old", "canceled", 100);
        var trialing = sub("sub_new", "trialing", 200);

        assertEquals("sub_new", StripeSubscriptions.inForce(List.of(canceled, trialing)).orElseThrow().getId());
        assertEquals("sub_new", StripeSubscriptions.inForce(List.of(trialing, canceled)).orElseThrow().getId());
    }

    @Test
    void aCanceledSubscriptionCreatedLaterDoesNotCount() {
        // a second checkout abandoned and expired after the first went through
        var active = sub("sub_paid", "active", 100);
        var expired = sub("sub_abandoned", "incomplete_expired", 200);

        assertEquals("sub_paid", StripeSubscriptions.inForce(List.of(expired, active)).orElseThrow().getId());
    }

    @Test
    void pastDueUnpaidAndPausedAreStillInForce() {
        for (var status : List.of("past_due", "unpaid", "paused", "incomplete", "trialing", "active")) {
            assertEquals("sub_1", StripeSubscriptions.inForce(List.of(sub("sub_1", status, 1))).orElseThrow().getId(), status);
        }
    }

    @Test
    void theNewestOfTwoInForce() {
        assertEquals("sub_b", StripeSubscriptions.inForce(List.of(sub("sub_a", "active", 100), sub("sub_b", "active", 200)))
                .orElseThrow().getId());
    }

    @Test
    void noneWhenAllEndedOrThereAreNone() {
        assertTrue(StripeSubscriptions.inForce(List.of(sub("sub_1", "canceled", 1), sub("sub_2", "incomplete_expired", 2))).isEmpty());
        assertTrue(StripeSubscriptions.inForce(List.of()).isEmpty());
        assertTrue(StripeSubscriptions.inForce(null).isEmpty());
    }
}
