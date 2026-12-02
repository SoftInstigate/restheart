/*-
 * ========================LICENSE_START=================================
 * restheart-stripe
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
package org.restheart.stripe.util;

import org.restheart.plugins.stripe.PlanConfig;

/**
 * How many seats a {@code per_seat} plan may have, for the quantity chosen at checkout (#848): never fewer than the seats in use (the licensed count), never fewer
 * than one, and at most the plan's {@code seats.max} when it sets one, else {@link #DEFAULT_MAX}.
 */
public record SeatBounds(int min, int max) {
    /** The cap when the plan sets no {@code seats.max}. */
    public static final int DEFAULT_MAX = 1000;

    public static SeatBounds of(PlanConfig plan, int licensedCount) {
        var max = plan != null && plan.seats() != null && plan.seats().max() != null ? plan.seats().max() : DEFAULT_MAX;
        return new SeatBounds(Math.max(1, licensedCount), Math.max(1, max));
    }

    /**
     * @return {@code null} if {@code seats} is within the bounds, otherwise the message that says
     *         which bound it breaks
     */
    public String violation(long seats) {
        if (seats < min) {
            return min == 1 ? "seats must be at least 1" : "seats must be at least " + min + ": the seats in use";
        }
        if (seats > max) {
            return "seats must be at most " + max;
        }
        return null;
    }
}
