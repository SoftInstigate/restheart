package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SeatsConfig;
import org.restheart.plugins.stripe.SeatsMode;
import org.restheart.plugins.stripe.SubscriptionState;

/** The seats a team may ask for through the portal (#851). */
class SeatChangeTest {
    private static final Map<String, PlanConfig> PLANS = Map.of(
            "team", new PlanConfig("price_m", null, null, new SeatsConfig(SeatsMode.PER_SEAT, 5), Map.of()),
            "gold", new PlanConfig("price_g", null, null, new SeatsConfig(SeatsMode.CAPPED, 3), Map.of()));

    private static SubscriptionState state(String plan, String status, int seats) {
        return new SubscriptionState(plan, "price", status, status == null ? null : "sub_1", null, null, seats, false, null);
    }

    @Test
    void anActivePerSeatSubscriptionWithinTheBoundsGoesToStripe() {
        assertNull(SeatChange.check(state("team", "active", 3), PLANS, 3, 4));
        assertNull(SeatChange.check(state("team", "trialing", 3), PLANS, 1, 2));
    }

    @Test
    void withoutAnActiveSubscriptionIsAConflict() {
        assertEquals(409, SeatChange.check(state("free", null, 1), PLANS, 1, 2).status());
        assertEquals(409, SeatChange.check(state("team", "canceled", 3), PLANS, 1, 2).status());
    }

    @Test
    void aPlanNotPerSeatIsAConflict() {
        assertEquals(409, SeatChange.check(state("gold", "active", 1), PLANS, 1, 2).status());
    }

    @Test
    void outsideTheBoundsOrUnchangedIsABadRequest() {
        var below = SeatChange.check(state("team", "active", 3), PLANS, 3, 2);
        assertEquals(400, below.status());
        assertEquals("seats must be at least 3: the seats in use", below.message());
        assertEquals("seats must be at most 5", SeatChange.check(state("team", "active", 3), PLANS, 1, 6).message());
        assertEquals("seats is already 3", SeatChange.check(state("team", "active", 3), PLANS, 1, 3).message());
    }
}
