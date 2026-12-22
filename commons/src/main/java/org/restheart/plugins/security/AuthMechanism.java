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
package org.restheart.plugins.security;

import org.restheart.exchange.Request;
import org.restheart.exchange.Response;
import org.restheart.plugins.ConfigurablePlugin;
import org.restheart.security.SecurityContext;
import org.restheart.utils.PluginUtils;

/**
 * An authentication mechanism: it looks for credentials in a request, asks an
 * {@link Authenticator} to verify them, and writes the challenge when authentication is required
 * and did not succeed.
 *
 * <p>The mechanisms are tried in order of priority. The first that returns
 * {@link Outcome#AUTHENTICATED} ends the attempt; {@link Outcome#NOT_ATTEMPTED} passes the
 * request to the next; {@link Outcome#NOT_AUTHENTICATED} ends the attempt with a failure.</p>
 *
 * <pre>
 * &#64;RegisterPlugin(name = "myAuthMechanism", description = "authenticates with a token header")
 * public class MyAuthMechanism implements AuthMechanism {
 *     &#64;Override
 *     public Outcome authenticate(Request&lt;?&gt; request, SecurityContext securityContext) {
 *         var token = request.headers().first("X-Token");
 *         if (token == null) {
 *             return Outcome.NOT_ATTEMPTED;
 *         }
 *         var account = authenticator.verify(new PasswordCredential(token.toCharArray()));
 *         if (account == null) {
 *             securityContext.authenticationFailed("invalid token", getMechanismName());
 *             return Outcome.NOT_AUTHENTICATED;
 *         }
 *         securityContext.authenticationComplete(account, getMechanismName(), false);
 *         return Outcome.AUTHENTICATED;
 *     }
 *
 *     &#64;Override
 *     public Challenge sendChallenge(Request&lt;?&gt; request, Response&lt;?&gt; response, SecurityContext securityContext) {
 *         response.headers().set("WWW-Authenticate", "Token");
 *         return new Challenge(true, 401);
 *     }
 * }
 * </pre>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public interface AuthMechanism extends ConfigurablePlugin {
    /** What a mechanism concluded about a request. */
    enum Outcome {
        /** The request carries valid credentials: the account is on the security context. */
        AUTHENTICATED,
        /** The request carries no credentials for this mechanism. */
        NOT_ATTEMPTED,
        /** The request carries credentials this mechanism could not verify. */
        NOT_AUTHENTICATED
    }

    /**
     * What a mechanism did when asked for its challenge.
     *
     * @param sent true if the mechanism wrote a challenge on the response
     * @param status the status code the mechanism wants for the response, or null for none
     */
    record Challenge(boolean sent, Integer status) {
        /** No challenge written. */
        public static final Challenge NOT_SENT = new Challenge(false, null);
    }

    /**
     * Looks for credentials in the request and verifies them.
     *
     * @param request the request
     * @param securityContext where an authenticated account is recorded, with
     *        {@link SecurityContext#authenticationComplete}
     * @return the outcome, never null
     */
    Outcome authenticate(Request<?> request, SecurityContext securityContext);

    /**
     * Writes the challenge of this mechanism, called when authentication is required and no
     * mechanism authenticated the request.
     *
     * @param request the request
     * @param response the response, where the challenge goes
     * @param securityContext the security context of the request
     * @return what was done, never null
     */
    Challenge sendChallenge(Request<?> request, Response<?> response, SecurityContext securityContext);

    /**
     * @return the name of the mechanism, by default the name of the plugin
     */
    default String getMechanismName() {
        return PluginUtils.name(this);
    }
}
