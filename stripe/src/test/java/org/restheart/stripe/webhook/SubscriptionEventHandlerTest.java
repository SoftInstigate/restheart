package org.restheart.stripe.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.restheart.plugins.stripe.PlanConfig;

/**
 * The plan of a subscription comes from the effective catalog of the delivery, which on a
 * multi-tenant node is the tenant's and not the node's own configuration.
 */
class SubscriptionEventHandlerTest {

    private static final Map<String, PlanConfig> TENANT_PLANS = Map.of(
            "free", new PlanConfig(null, null, null, null, Map.of()),
            "pro", new PlanConfig("price_month", "price_year", 30, null, Map.of()));

    @Test
    void aPriceOfTheTenantGivesItsPlan() {
        assertEquals(Optional.of("pro"), SubscriptionEventHandler.planOfPrice(TENANT_PLANS, "price_month"));
        assertEquals(Optional.of("pro"), SubscriptionEventHandler.planOfPrice(TENANT_PLANS, "price_year"));
    }

    @Test
    void anUnknownPriceGivesNoPlan() {
        assertTrue(SubscriptionEventHandler.planOfPrice(TENANT_PLANS, "price_other").isEmpty());
        assertTrue(SubscriptionEventHandler.planOfPrice(TENANT_PLANS, null).isEmpty());
        assertTrue(SubscriptionEventHandler.planOfPrice(null, "price_month").isEmpty());
    }
}
