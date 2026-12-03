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

import java.time.Instant;

/**
 * A subscription state as it is stored, with the revision of that write.
 *
 * @param state    the stored state, the default plan's when there is none
 * @param revision how many times a sync has written the state; {@code 0} for a state that no
 *                 sync has written yet, which includes the ones stored before revisions (#853)
 * @param syncedAt when the state was last read from Stripe, or {@code null} if never: what tells
 *                 a state worth reading again from one just read (#857)
 */
public record StoredSubscription(SubscriptionState state, long revision, Instant syncedAt) {

    /** A stored state with no record of when it was read from Stripe. */
    public StoredSubscription(SubscriptionState state, long revision) {
        this(state, revision, null);
    }
}
