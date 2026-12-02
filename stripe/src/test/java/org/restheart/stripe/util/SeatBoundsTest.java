package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SeatsConfig;
import org.restheart.plugins.stripe.SeatsMode;

/** The seats a per-seat plan may have, at checkout (#848). */
class SeatBoundsTest {
    private static PlanConfig perSeat(Integer max) {
        return new PlanConfig("price_m", null, null, new SeatsConfig(SeatsMode.PER_SEAT, max), Map.of());
    }

    @Test
    void neverFewerThanTheSeatsInUseNorThanOne() {
        assertEquals(new SeatBounds(3, SeatBounds.DEFAULT_MAX), SeatBounds.of(perSeat(null), 3));
        assertEquals(1, SeatBounds.of(perSeat(null), 0).min());
    }

    @Test
    void atMostThePlansSeatsMax() {
        assertEquals(5, SeatBounds.of(perSeat(5), 1).max());
    }

    @Test
    void saysWhichBoundIsBroken() {
        var bounds = SeatBounds.of(perSeat(5), 3);
        assertNull(bounds.violation(3));
        assertNull(bounds.violation(5));
        assertEquals("seats must be at least 3: the seats in use", bounds.violation(2));
        assertEquals("seats must be at most 5", bounds.violation(6));
        assertEquals("seats must be at least 1", SeatBounds.of(perSeat(5), 0).violation(0));
    }
}
