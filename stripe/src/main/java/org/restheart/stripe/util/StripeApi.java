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

import java.util.Map;

import com.stripe.net.RequestOptions;

/**
 * The options of a call to the Stripe API from a service: the secret key of the request, on a
 * multi-tenant node the tenant's, and the address of the API when it is not Stripe's own.
 */
public final class StripeApi {

    private StripeApi() {
    }

    /**
     * {@code stripe-api-base} of a service's own configuration: the address of the Stripe API
     * for that service, for tests and stripe-mock; {@code null} for Stripe's own.
     */
    public static String base(Map<String, Object> config) {
        return config != null && config.get("stripe-api-base") instanceof String base && !base.isBlank() ? base : null;
    }

    public static RequestOptions options(String secretKey, String base) {
        var options = RequestOptions.builder().setApiKey(secretKey);
        if (base != null) {
            options.setBaseUrl(base);
        }
        return options.build();
    }
}
