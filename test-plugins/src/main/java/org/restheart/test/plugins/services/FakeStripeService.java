/*-
 * ========================LICENSE_START=================================
 * restheart-test-plugins
 * %%
 * Copyright (C) 2020 - 2026 SoftInstigate
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * =========================LICENSE_END==================================
 */
package org.restheart.test.plugins.services;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.restheart.exchange.JsonRequest;
import org.restheart.exchange.JsonResponse;
import org.restheart.plugins.JsonService;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.utils.HttpStatus;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * A stand-in for the Stripe API in the integration tests: the subscriptions Stripe "has".
 *
 * <p>The Stripe webhook reads a customer's subscriptions from Stripe at each event, instead of
 * trusting the event (#853). With {@code /stripeWebhookService/stripe-api-base} pointing here, a
 * test first says what Stripe has, then delivers an event, in any order and any number of times.
 *
 * <ul>
 *   <li>{@code PUT /test-stripe/subscriptions/{id}} — the test sets a subscription, as the JSON
 *       Stripe would return (with its {@code customer});</li>
 *   <li>{@code DELETE /test-stripe/subscriptions/{id}} — the test removes it;</li>
 *   <li>{@code GET /test-stripe/v1/subscriptions?customer=} — what the Stripe SDK calls: the
 *       customer's subscriptions, as a Stripe list. A customer whose id contains
 *       {@code stripe_down} gets a 500, as when Stripe cannot be read;</li>
 *   <li>{@code PUT /test-stripe/invoices/{id}} and {@code GET /test-stripe/v1/invoices?customer=}
 *       — the same for the invoices, which {@code GET /stripe/portal/invoices} lists (#855).</li>
 * </ul>
 */
@RegisterPlugin(
        name = "fakeStripe",
        description = "a stand-in for the Stripe API: the subscriptions of a customer, set by the tests",
        enabledByDefault = false,
        secure = false,
        defaultURI = "/test-stripe")
public class FakeStripeService implements JsonService {

    private static final String CONTROL = "/test-stripe/subscriptions/";
    private static final String LIST = "/test-stripe/v1/subscriptions";
    private static final String INVOICES_CONTROL = "/test-stripe/invoices/";
    private static final String INVOICES_LIST = "/test-stripe/v1/invoices";

    private final Map<String, JsonObject> subscriptions = new ConcurrentHashMap<>();
    private final Map<String, JsonObject> invoices = new ConcurrentHashMap<>();

    @Override
    public void handle(JsonRequest request, JsonResponse response) throws Exception {
        var path = request.getPath();

        if (request.isOptions()) {
            handleOptions(request);
        } else if (path.startsWith(CONTROL) && request.isPut()) {
            var id = path.substring(CONTROL.length());
            var subscription = request.getContent().getAsJsonObject();
            subscription.addProperty("id", id);
            subscription.addProperty("object", "subscription");
            subscriptions.put(id, subscription);
            response.setStatusCode(HttpStatus.SC_OK);
        } else if (path.startsWith(CONTROL) && request.isDelete()) {
            subscriptions.remove(path.substring(CONTROL.length()));
            response.setStatusCode(HttpStatus.SC_NO_CONTENT);
        } else if (path.equals(LIST) && request.isGet()) {
            list(request, response, subscriptions, "/v1/subscriptions");
        } else if (path.startsWith(INVOICES_CONTROL) && request.isPut()) {
            var id = path.substring(INVOICES_CONTROL.length());
            var invoice = request.getContent().getAsJsonObject();
            invoice.addProperty("id", id);
            invoice.addProperty("object", "invoice");
            invoices.put(id, invoice);
            response.setStatusCode(HttpStatus.SC_OK);
        } else if (path.equals(INVOICES_LIST) && request.isGet()) {
            list(request, response, invoices, "/v1/invoices");
        } else {
            response.setStatusCode(HttpStatus.SC_NOT_FOUND);
        }
    }

    private void list(JsonRequest request, JsonResponse response, Map<String, JsonObject> objects, String url) {
        var customer = request.getQueryParameterOrDefault("customer", "");

        if (customer.contains("stripe_down")) {
            var error = new JsonObject();
            error.addProperty("type", "api_error");
            error.addProperty("message", "the fake Stripe is down for this customer");
            var body = new JsonObject();
            body.add("error", error);
            response.setContent(body);
            response.setStatusCode(HttpStatus.SC_INTERNAL_SERVER_ERROR);
            return;
        }

        var data = new JsonArray();
        objects.values().stream()
                .filter(s -> s.has("customer") && customer.equals(s.get("customer").getAsString()))
                .forEach(data::add);

        var body = new JsonObject();
        body.addProperty("object", "list");
        body.addProperty("url", url);
        body.addProperty("has_more", false);
        body.add("data", data);
        response.setContent(body);
    }
}
