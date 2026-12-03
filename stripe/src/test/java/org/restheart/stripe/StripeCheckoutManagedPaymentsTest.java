package org.restheart.stripe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.StripeConfigData;
import org.restheart.stripe.util.RequestOverrides;

import com.stripe.param.checkout.SessionCreateParams;

/**
 * A plan with {@code managed-payments: true} sends {@code managed_payments[enabled]} on its
 * subscription Checkout; any other plan leaves the parameter out (#852).
 */
class StripeCheckoutManagedPaymentsTest {

    private static Map<String, Object> params(PlanConfig plan) {
        var builder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                .setSuccessUrl("https://a.example/ok");
        StripeCheckoutService.managedPayments(builder, plan);
        return builder.build().toMap();
    }

    @Test
    void aPlanWithManagedPaymentsEnablesIt() {
        var plan = PlanConfig.fromMap(Map.of("price-id-monthly", "price_m", "managed-payments", true));

        assertEquals(Map.of("enabled", true), params(plan).get("managed_payments"));
    }

    @Test
    void aPlanWithoutManagedPaymentsLeavesTheParameterOut() {
        var plan = PlanConfig.fromMap(Map.of("price-id-monthly", "price_m"));

        assertFalse(params(plan).containsKey("managed_payments"));
    }

    @Test
    void aTenantsPlanOverridesTheNode() {
        // a multi-tenant deployment attaches the tenant's plans, parsed by PlanConfig.fromMap:
        // the tenant's managed-payments decides, whatever the node's configuration says
        var nodeConf = new StripeConfigData("sk_test_x", "whsec_x", "restheart", "teams", null, null, null);
        var req = mock(ByteArrayRequest.class);
        when(req.attachedParam(RequestOverrides.PLANS)).thenReturn(
                Map.of("pro", PlanConfig.fromMap(Map.of("price-id-monthly", "price_m", "managed-payments", true))));

        var plan = RequestOverrides.plans(req, nodeConf).get("pro");

        assertEquals(Map.of("enabled", true), params(plan).get("managed_payments"));
    }
}
