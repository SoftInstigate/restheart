package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SeatsConfig;
import org.restheart.plugins.stripe.SeatsMode;
import org.restheart.plugins.stripe.SubscriptionState;
import org.restheart.utils.HttpStatus;

/**
 * {@code POST /stripe/portal} opens the home of the portal, one of its pages, or the confirmation
 * of a change of seats or interval; what is asked is checked before Stripe is (#851, #855).
 */
class PortalRequestTest {

    private static final Map<String, PlanConfig> PLANS = Map.of(
            "pro", new PlanConfig("price_m", "price_y", null, new SeatsConfig(SeatsMode.PER_SEAT, 5), Map.of()),
            "solo", new PlanConfig("price_solo_m", null, null, new SeatsConfig(SeatsMode.PER_SEAT, 5), Map.of()));

    private static final SubscriptionState MONTHLY = new SubscriptionState("pro", "price_m", "active", "sub_1", null, null, 2, false, null);
    private static final SubscriptionState FREE = SubscriptionState.defaultFor("free");

    private static PortalRequest of(String json) {
        return PortalRequest.of(BsonDocument.parse(json));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> flow(PortalRequest request) {
        return (Map<String, Object>) PortalRequest.flowMap(request.flowData("sub_1", "si_1", "price_y", "https://app.example/billing")).get("flow_data");
    }

    // ── what is asked ────────────────────────────────────────────────────────

    @Test
    void anEmptyBodyOrNoneOpensTheHome() {
        assertEquals(new PortalRequest(null, null, null), PortalRequest.of(null));
        assertEquals(new PortalRequest(null, null, null), of("{locale: 'it'}"));
        assertNull(of("{}").flowData(null, null, null, "https://app.example/billing"));
        assertFalse(of("{}").needsSubscription());
    }

    @Test
    void theFieldsAreRead() {
        assertEquals(new PortalRequest(3L, null, null), of("{seats: 3}"));
        assertEquals(new PortalRequest(null, "year", null), of("{interval: 'year'}"));
        assertEquals(new PortalRequest(3L, "year", null), of("{seats: 3, interval: 'year'}"));
        assertEquals(new PortalRequest(null, null, "payment_method_update"), of("{flow: 'payment_method_update'}"));
    }

    @Test
    void aFieldThatIsNotWhatItMustBeIsRefusedWithItsName() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> of("{seats: 'three'}")).getMessage().contains("'seats'"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> of("{interval: 'week'}")).getMessage().contains("'interval'"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> of("{interval: 12}")).getMessage().contains("'interval'"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> of("{flow: 'invoices'}")).getMessage().contains("'flow'"));
        // a page of the portal and a change to confirm are two different things to open
        assertTrue(assertThrows(IllegalArgumentException.class, () -> of("{flow: 'subscription_cancel', seats: 2}")).getMessage().contains("cannot come with"));
    }

    // ── checked before Stripe ───────────────────────────────────────────────

    @Test
    void theHomeAndThePaymentMethodNeedNoSubscription() {
        assertNull(of("{}").check(FREE, PLANS, 1));
        assertNull(of("{flow: 'payment_method_update'}").check(FREE, PLANS, 1));
    }

    @Test
    void everythingElseNeedsAnActiveSubscription() {
        for (var body : new String[] { "{seats: 3}", "{interval: 'year'}", "{flow: 'subscription_update'}", "{flow: 'subscription_cancel'}" }) {
            assertEquals(HttpStatus.SC_CONFLICT, of(body).check(FREE, PLANS, 1).status(), body);
        }
        assertNull(of("{flow: 'subscription_cancel'}").check(MONTHLY, PLANS, 2));
        assertNull(of("{flow: 'subscription_update'}").check(MONTHLY, PLANS, 2));
    }

    @Test
    void theIntervalMustBeAnotherOneThePlanSells() {
        assertNull(of("{interval: 'year'}").check(MONTHLY, PLANS, 2));

        var already = of("{interval: 'month'}").check(MONTHLY, PLANS, 2);
        assertEquals(HttpStatus.SC_BAD_REQUEST, already.status());
        assertTrue(already.message().contains("already billed by the month"));

        var solo = new SubscriptionState("solo", "price_solo_m", "active", "sub_2", null, null, 1, false, null);
        var noPrice = of("{interval: 'year'}").check(solo, PLANS, 1);
        assertEquals(HttpStatus.SC_CONFLICT, noPrice.status());
        assertTrue(noPrice.message().contains("no price billed by the year"));
    }

    @Test
    void theSeatsKeepTheirBounds_andMayStayTheSameWhenTheIntervalChanges() {
        assertEquals(HttpStatus.SC_BAD_REQUEST, of("{seats: 1}").check(MONTHLY, PLANS, 2).status());
        assertEquals(HttpStatus.SC_BAD_REQUEST, of("{seats: 6}").check(MONTHLY, PLANS, 2).status());
        assertEquals(HttpStatus.SC_BAD_REQUEST, of("{seats: 2}").check(MONTHLY, PLANS, 2).status());
        assertNull(of("{seats: 2, interval: 'year'}").check(MONTHLY, PLANS, 2));
        // out of bounds is refused also with an interval
        assertEquals(HttpStatus.SC_BAD_REQUEST, of("{seats: 6, interval: 'year'}").check(MONTHLY, PLANS, 2).status());
    }

    // ── what Stripe is asked ────────────────────────────────────────────────

    @Test
    @SuppressWarnings("unchecked")
    void aChangeOfIntervalIsConfirmedOnStripeWithThePriceOfThePlan() {
        var flow = flow(of("{interval: 'year'}"));

        assertEquals("subscription_update_confirm", flow.get("type"));
        var confirm = (Map<String, Object>) flow.get("subscription_update_confirm");
        assertEquals("sub_1", confirm.get("subscription"));
        var item = ((java.util.List<Map<String, Object>>) confirm.get("items")).get(0);
        assertEquals("si_1", item.get("id"));
        assertEquals("price_y", item.get("price"));
        assertFalse(item.containsKey("quantity"), "the seats stay as they are");
        assertEquals("https://app.example/billing",
                ((Map<String, Object>) ((Map<String, Object>) flow.get("after_completion")).get("redirect")).get("return_url"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void seatsAndIntervalTogetherAreOneConfirmation() {
        var confirm = (Map<String, Object>) flow(of("{seats: 4, interval: 'year'}")).get("subscription_update_confirm");
        var item = ((java.util.List<Map<String, Object>>) confirm.get("items")).get(0);

        assertEquals(4L, item.get("quantity"));
        assertEquals("price_y", item.get("price"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aChangeOfSeatsAloneLeavesThePrice() {
        var confirm = (Map<String, Object>) flow(of("{seats: 4}")).get("subscription_update_confirm");
        var item = ((java.util.List<Map<String, Object>>) confirm.get("items")).get(0);

        assertEquals(4L, item.get("quantity"));
        assertFalse(item.containsKey("price"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void thePagesOfThePortal() {
        assertEquals("payment_method_update", flow(of("{flow: 'payment_method_update'}")).get("type"));

        var update = flow(of("{flow: 'subscription_update'}"));
        assertEquals("subscription_update", update.get("type"));
        assertEquals("sub_1", ((Map<String, Object>) update.get("subscription_update")).get("subscription"));

        var cancel = flow(of("{flow: 'subscription_cancel'}"));
        assertEquals("subscription_cancel", cancel.get("type"));
        assertEquals("sub_1", ((Map<String, Object>) cancel.get("subscription_cancel")).get("subscription"));
    }
}
