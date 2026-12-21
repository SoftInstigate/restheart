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
 * A plan with {@code allow-promotion-codes: true} sends {@code allow_promotion_codes} on its
 * subscription Checkout, so the page has the promotion code field; any other plan leaves the
 * parameter out (#858).
 */
class StripeCheckoutPromotionCodesTest {

    private static Map<String, Object> params(PlanConfig plan) {
        var builder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                .setSuccessUrl("https://a.example/ok");
        StripeCheckoutService.managedPayments(builder, plan);
        StripeCheckoutService.promotionCodes(builder, plan);
        return builder.build().toMap();
    }

    @Test
    void aPlanWithPromotionCodesAllowsThem() {
        var plan = PlanConfig.fromMap(Map.of("price-id-monthly", "price_m", "allow-promotion-codes", true));

        assertEquals(true, params(plan).get("allow_promotion_codes"));
    }

    @Test
    void aPlanWithoutPromotionCodesLeavesTheParameterOut() {
        var plan = PlanConfig.fromMap(Map.of("price-id-monthly", "price_m"));

        assertFalse(params(plan).containsKey("allow_promotion_codes"));
    }

    @Test
    void togetherWithManagedPayments() {
        // Managed Payments does not refuse allow_promotion_codes: both go on the same session
        var plan = PlanConfig.fromMap(Map.of("price-id-monthly", "price_m", "managed-payments", true, "allow-promotion-codes", true));

        var params = params(plan);
        assertEquals(true, params.get("allow_promotion_codes"));
        assertEquals(Map.of("enabled", true), params.get("managed_payments"));
        assertFalse(params.containsKey("discounts"));
    }

    @Test
    void aTenantsPlanOverridesTheNode() {
        // a multi-tenant deployment attaches the tenant's plans, parsed by PlanConfig.fromMap:
        // the tenant's allow-promotion-codes decides, whatever the node's configuration says
        var nodeConf = new StripeConfigData("sk_test_x", "whsec_x", "restheart", "teams", null, null, null);
        var req = mock(ByteArrayRequest.class);
        when(req.attachedParam(RequestOverrides.PLANS)).thenReturn(
                Map.of("pro", PlanConfig.fromMap(Map.of("price-id-monthly", "price_m", "allow-promotion-codes", true))));

        var plan = RequestOverrides.plans(req, nodeConf).get("pro");

        assertEquals(true, params(plan).get("allow_promotion_codes"));
    }

    @Test
    void aTenantsPlanWithoutItTurnsItOff() {
        // the reverse: the tenant's plan has no allow-promotion-codes, so its Checkout has no field
        var nodeConf = new StripeConfigData("sk_test_x", "whsec_x", "restheart", "teams", null, null, null);
        var req = mock(ByteArrayRequest.class);
        when(req.attachedParam(RequestOverrides.PLANS)).thenReturn(
                Map.of("pro", PlanConfig.fromMap(Map.of("price-id-monthly", "price_m"))));

        var plan = RequestOverrides.plans(req, nodeConf).get("pro");

        assertFalse(params(plan).containsKey("allow_promotion_codes"));
    }
}
