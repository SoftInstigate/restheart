/*-
 * ========================LICENSE_START=================================
 * restheart-stripe
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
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
package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The catalog of plans asked for the first time: the cache has no entry, and {@code Cache.get}
 * gives {@code null} for it (#836).
 */
class StripeCatalogCacheTest {

    @Test
    void theFirstCallBuildsTheCatalogInsteadOfFailing() {
        var cache = new StripeCatalogCache();

        // no plan, so no call to Stripe: what is tested is the empty cache
        var first = cache.get("sk_test_none", Map.of());
        var second = cache.get("sk_test_none", Map.of());

        assertTrue(first.isEmpty());
        assertEquals(first, second);
    }
}
