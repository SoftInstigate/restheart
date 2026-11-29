package org.restheart.stripe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The checkout's idempotency key follows every parameter sent to Stripe: the same checkout gets the
 * same key, a changed one a new key, so Stripe never refuses a key that comes back changed (#840).
 */
class StripeCheckoutIdempotencyTest {

    private static Map<String, Object> params(String successUrl, long quantity) {
        var item = new LinkedHashMap<String, Object>();
        item.put("price", "price_month");
        item.put("quantity", quantity);
        var p = new LinkedHashMap<String, Object>();
        p.put("mode", "subscription");
        p.put("success_url", successUrl);
        p.put("line_items", List.of(item));
        return p;
    }

    @Test
    void theSameCheckoutGetsTheSameKey() {
        assertEquals(
                StripeCheckoutService.idempotencyKey("owner1", params("https://a.example/ok", 1)),
                StripeCheckoutService.idempotencyKey("owner1", params("https://a.example/ok", 1)));
    }

    @Test
    void theOrderOfTheMapsDoesNotMatter() {
        var reversed = new LinkedHashMap<String, Object>();
        var original = params("https://a.example/ok", 1);
        var keys = new java.util.ArrayList<>(original.keySet());
        java.util.Collections.reverse(keys);
        keys.forEach(k -> reversed.put(k, original.get(k)));
        assertEquals(StripeCheckoutService.idempotencyKey("owner1", original), StripeCheckoutService.idempotencyKey("owner1", reversed));
    }

    @Test
    void aChangedParameterGetsANewKey() {
        var key = StripeCheckoutService.idempotencyKey("owner1", params("https://a.example/ok", 1));
        assertNotEquals(key, StripeCheckoutService.idempotencyKey("owner1", params("https://b.example/ok", 1)));
        assertNotEquals(key, StripeCheckoutService.idempotencyKey("owner1", params("https://a.example/ok", 3)));
        assertNotEquals(key, StripeCheckoutService.idempotencyKey("owner2", params("https://a.example/ok", 1)));
    }

    @Test
    void theKeyNamesTheOwnerAndStaysShort() {
        var key = StripeCheckoutService.idempotencyKey("owner1", params("https://a.example/ok", 1));
        assertTrue(key.startsWith("stripe-checkout-owner1-"));
        assertTrue(key.length() <= 255, "Stripe accepts keys up to 255 characters");
    }
}
