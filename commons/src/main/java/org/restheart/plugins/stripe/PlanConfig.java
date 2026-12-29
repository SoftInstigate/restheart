/*-
 * ========================LICENSE_START=================================
 * restheart-commons
 * %%
 * Copyright (C) 2019 - 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.plugins.stripe;

import java.util.Map;

/**
 * Configuration of a single plan in the {@code stripeConfig.plans} catalog.
 *
 * <p>Display data — name, description, amount, currency — is deliberately not here.
 * It is fetched from the Stripe Product/Price the price ids point at, so that the
 * pricing shown to the customer is always the one actually charged. This record
 * carries only what the module must enforce.
 *
 * @param priceIdMonthly    Stripe Price id for the monthly interval, or {@code null}
 *                          if this plan is not purchasable monthly (e.g. {@code free})
 * @param priceIdAnnual     Stripe Price id for the annual interval, or {@code null}
 * @param trialPeriodDays   trial days for a Checkout session on this plan, or
 *                          {@code null} to use {@link StripeConfigData#defaultTrialPeriodDays()}
 * @param seats             seat mode and limit for this plan; {@code null} is treated as
 *                           {@link SeatsMode#UNLIMITED} with no maximum
 * @param limits             arbitrary additional plan limits (e.g. {@code max-projects}),
 *                            opaque to the module — surfaced via {@code GET /stripe/plans}
 *                            and {@code @subscription} for the deployment's own ACL rules
 * @param trialWithoutCard   whether Checkout asks for no card during the trial
 * @param adjustableQuantity for a {@code per_seat} plan, whether the Stripe Checkout page lets
 *                            the buyer change the quantity ({@code adjustable-quantity}, default
 *                            {@code true}); with {@code false} it shows the seats the application
 *                            chose with {@code quantity}, without the control (#848)
 * @param managedPayments    whether the subscription Checkout of this plan uses Stripe Managed
 *                            Payments, Stripe as merchant of record ({@code managed-payments},
 *                            default {@code false}, #852)
 * @param allowPromotionCodes whether the subscription Checkout page of this plan has the field
 *                            where the buyer enters a promotion code ({@code allow-promotion-codes},
 *                            default {@code false}, #858)
 */
public record PlanConfig(
        String priceIdMonthly,
        String priceIdAnnual,
        Integer trialPeriodDays,
        SeatsConfig seats,
        Map<String, Object> limits,
        boolean trialWithoutCard,
        boolean adjustableQuantity,
        boolean managedPayments,
        boolean allowPromotionCodes) {

    /** A plan whose Checkout takes no promotion code, as every plan did before {@code allow-promotion-codes}. */
    public PlanConfig(String priceIdMonthly, String priceIdAnnual, Integer trialPeriodDays, SeatsConfig seats,
                      Map<String, Object> limits, boolean trialWithoutCard, boolean adjustableQuantity, boolean managedPayments) {
        this(priceIdMonthly, priceIdAnnual, trialPeriodDays, seats, limits, trialWithoutCard, adjustableQuantity, managedPayments, false);
    }

    /** A plan sold without Managed Payments, as every plan was before {@code managed-payments}. */
    public PlanConfig(String priceIdMonthly, String priceIdAnnual, Integer trialPeriodDays, SeatsConfig seats,
                      Map<String, Object> limits, boolean trialWithoutCard, boolean adjustableQuantity) {
        this(priceIdMonthly, priceIdAnnual, trialPeriodDays, seats, limits, trialWithoutCard, adjustableQuantity, false);
    }

    /** A plan whose Checkout quantity the buyer can change, as every plan did before {@code adjustable-quantity}. */
    public PlanConfig(String priceIdMonthly, String priceIdAnnual, Integer trialPeriodDays, SeatsConfig seats,
                      Map<String, Object> limits, boolean trialWithoutCard) {
        this(priceIdMonthly, priceIdAnnual, trialPeriodDays, seats, limits, trialWithoutCard, true);
    }


    /** A plan whose trial asks for a card, as every plan did before {@code trial-without-card}. */
    public PlanConfig(String priceIdMonthly, String priceIdAnnual, Integer trialPeriodDays, SeatsConfig seats,
                      Map<String, Object> limits) {
        this(priceIdMonthly, priceIdAnnual, trialPeriodDays, seats, limits, false);
    }

    /**
     * @return {@code true} if this plan has a price id for the given interval
     *         ({@code "month"} or {@code "year"}) and can therefore be purchased
     *         through Checkout
     */
    public boolean purchasableFor(String interval) {
        return priceId(interval) != null;
    }

    /**
     * @param interval {@code "month"} or {@code "year"}
     * @return the price id for that interval, or {@code null} if this plan has none
     */
    public String priceId(String interval) {
        return "year".equals(interval) ? priceIdAnnual : priceIdMonthly;
    }

    /**
     * The billing interval a price of this plan stands for (#854).
     *
     * @param priceId a Stripe Price id
     * @return {@code "month"} for the plan's monthly price, {@code "year"} for its annual one,
     *         {@code null} for any other price, or none
     */
    public String intervalOf(String priceId) {
        if (priceId == null || priceId.isBlank()) {
            return null;
        }
        if (priceId.equals(priceIdMonthly)) {
            return "month";
        }
        return priceId.equals(priceIdAnnual) ? "year" : null;
    }

    /**
     * Parses a single plan entry using the same field names {@code stripeConfig.plans.<id>} uses
     * in YAML: {@code price-id-monthly}, {@code price-id-annual}, {@code trial-period-days},
     * {@code trial-without-card}, {@code adjustable-quantity}, {@code managed-payments},
     * {@code allow-promotion-codes}, {@code seats.mode} / {@code seats.max} / {@code seats.auto-license},
     * {@code limits}.
     *
     * <p>This is the <em>one</em> parser for a plan entry — {@code StripeConfig} (this module's
     * own YAML loader) and a multi-tenant deployment's own per-tenant config interceptor (which
     * parses the equivalent structure out of a MongoDB document instead of YAML) both call this,
     * so the two representations of "a plan" cannot silently drift apart. A deployment converts
     * its {@code BsonDocument} to a {@code Map<String, Object>} first (e.g. via the driver's
     * {@code Document} codec) — this method does not know or care where the map came from.
     *
     * <p>Tolerant the same way the YAML loader is: an unrecognized {@code seats.mode} falls back
     * to {@link SeatsMode#UNLIMITED} rather than throwing, and a missing {@code seats} block is
     * {@link SeatsMode#UNLIMITED} with no maximum.
     */
    public static PlanConfig fromMap(Map<String, Object> planMap) {
        var seatsMap = planMap.get("seats") instanceof Map<?, ?> m ? asStringKeyedMap(m) : null;
        var seats = parseSeats(seatsMap);

        var limits = planMap.get("limits") instanceof Map<?, ?> m ? asStringKeyedMap(m) : Map.<String, Object>of();

        return new PlanConfig(
                configVal(planMap, "price-id-monthly", (String) null),
                configVal(planMap, "price-id-annual", (String) null),
                configVal(planMap, "trial-period-days", (Integer) null),
                seats,
                limits,
                Boolean.TRUE.equals(planMap.get("trial-without-card")),
                !Boolean.FALSE.equals(planMap.get("adjustable-quantity")),
                Boolean.TRUE.equals(planMap.get("managed-payments")),
                Boolean.TRUE.equals(planMap.get("allow-promotion-codes")));
    }

    private static SeatsConfig parseSeats(Map<String, Object> seatsMap) {
        if (seatsMap == null) {
            return new SeatsConfig(SeatsMode.UNLIMITED, null);
        }
        var modeStr = configVal(seatsMap, "mode", "unlimited");
        SeatsMode mode;
        try {
            mode = SeatsMode.valueOf(modeStr.toUpperCase());
        } catch (IllegalArgumentException e) {
            mode = SeatsMode.UNLIMITED;
        }
        var max = configVal(seatsMap, "max", (Integer) null);
        var autoLicense = Boolean.TRUE.equals(seatsMap.get("auto-license"));
        return new SeatsConfig(mode, max, autoLicense);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asStringKeyedMap(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    @SuppressWarnings("unchecked")
    private static <T> T configVal(Map<?, ?> map, String key, T defaultValue) {
        if (map == null || !map.containsKey(key) || map.get(key) == null) {
            return defaultValue;
        }
        try {
            return (T) map.get(key);
        } catch (ClassCastException e) {
            return defaultValue;
        }
    }
}
