/*-
 * ========================LICENSE_START=================================
 * restheart-security
 * %%
 * Copyright (C) 2018 - 2026 SoftInstigate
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

package org.restheart.security.authenticators;

import com.google.common.net.HttpHeaders;
import java.util.Base64;
import java.util.Map;

import org.restheart.exchange.ServiceRequest;
import org.restheart.exchange.ServiceResponse;
import org.restheart.plugins.Inject;
import org.restheart.plugins.InterceptPoint;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.PluginsRegistry;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.WildcardInterceptor;
import org.restheart.security.AuthCookie;
import static org.restheart.security.authenticators.AuthCookieHandler.enabled;

import io.undertow.util.Headers;


/**
 * Sets the rh_auth_token cookie when the URL is /token/cookie
 * (or legacy: when the URL contains the qparam ?set-auth-cookie)
 *
 * @author Andrea Di Cesare <andrea@softinstigate.com>
 */
@RegisterPlugin(name = "authCookieSetter",
        description = "sets the auth cookie for /token/cookie endpoint (or legacy ?set-auth-cookie)",
        interceptPoint = InterceptPoint.RESPONSE,
        enabledByDefault = true)
public class AuthCookieSetter implements WildcardInterceptor {
    @Inject("config")
    private Map<String, Object> config;

    @Inject("registry")
    PluginsRegistry pluginsRegistry;

    private boolean enabled = true;
    private boolean jwtAuthWithJwtAuthMechanism = false;
    private boolean allowLegacy = false; // allow legacy ?set-auth-cookie behavior

    private String name;
    private String domain;
    private String path;
    private boolean secure;
    private boolean httpOnly;
    private boolean sameSite;
    private String sameSiteMode;
    private int secondsUntilExpiration; // the number of seconds until the cookie expires
    
    private static final String TOKEN_COOKIE_ENDPOINT = "/token/cookie";

    @OnInit
    public void init() {
        this.enabled = enabled(pluginsRegistry, true);
        // true if the token manager is jwtTokenManager and jwtAuthenticationMechanism is enabled
        this.jwtAuthWithJwtAuthMechanism = pluginsRegistry.getTokenManager() != null && "jwtTokenManager".equals(pluginsRegistry.getTokenManager().getName()) && pluginsRegistry.getAuthMechanisms().stream().map(pr -> pr.getName()).anyMatch(n -> "jwtAuthenticationMechanism".equals(n));

        this.name = argOrDefault(config, "name", "rh_auth");
        this.secure = argOrDefault(config, "secure", true);
        this.domain = argOrDefault(config, "domain", "localhost");
        this.path = argOrDefault(config, "path", "/");
        this.httpOnly = argOrDefault(config, "http-only", true);
        this.sameSite = argOrDefault(config, "same-site", true);
        this.sameSiteMode = argOrDefault(config, "same-site-mode", "strict");
        var ttlMinutes = argOrDefault(config, "ttl", 15); // default 15 minutes
        this.secondsUntilExpiration = ttlMinutes * 60; // convert minutes to seconds
        this.allowLegacy = argOrDefault(config, "allow-legacy", false); // default: disable legacy
    }

    @Override
    public void handle(ServiceRequest<?> req, ServiceResponse<?> res) throws Exception {
        var authTokenHeader = res.getHeader("Auth-Token");

        // if the token is issued by jwtTokenManager and the jwtAuthenticationMechanism is enabled
        // use JWT authentication (i.e. Bearer_...) - underscore instead of space for RFC 6265 compliance
        // otherwise rely on tokenBasicAuthMechanism (i.e. Basic_...)
        var authToken = jwtAuthWithJwtAuthMechanism
                ? AuthCookie.bearerValue(authTokenHeader)
                : AuthCookie.BASIC_PREFIX.concat(Base64.getEncoder().encodeToString((req.getAuthenticatedAccount().getPrincipal().getName() + ":" + authTokenHeader).getBytes()));

        // Emit the auth cookie through the shared canonical builder so that the
        // format (Bearer_/Basic_ value, attributes) stays identical to the cookie
        // issued by restheart-accounts and expected by authCookieHandler.
        var setCookie = AuthCookie.header(this.name, authToken, domain(req), this.path,
                this.secure, this.httpOnly, this.sameSite, this.sameSiteMode, this.secondsUntilExpiration);

        res.getHeaders().add(HttpHeaders.SET_COOKIE, setCookie);
    }

    private String domain(ServiceRequest<?> req) {
        String overrideCookieDomain = req.attachedParam("override-cookie-domain");
        return overrideCookieDomain != null ? overrideCookieDomain : this.domain;
    }

    @Override
    public boolean resolve(ServiceRequest<?> req, ServiceResponse<?> res) {
        if (!this.enabled || req.isOptions() || res.getHeader("Auth-Token") == null) {
            return false;
        }

        // Primary: /token/cookie endpoint.
        //
        // Authentication is not required here, and that is deliberate. A token renewed inside the
        // grace window arrives on a request that is by definition NOT authenticated — its token
        // expired, which is why it is being renewed — so demanding it would leave the grace window
        // unusable by every browser app, the ones that meet an expired token most often.
        //
        // What stands in for it is the Auth-Token header, checked above: on this endpoint only
        // authTokenService sets it, and only after verifying the presented token's signature and
        // its expiry against the grace window. Nobody reaches this line by asking nicely; the
        // header means a component has already vouched for the caller.
        if (TOKEN_COOKIE_ENDPOINT.equals(req.getPath())) {
            return true;
        }

        // Everywhere else the old rule stands: a cookie is written only for a caller already
        // authenticated by this request.
        if (!req.isAuthenticated()) {
            return false;
        }

        // Legacy: ?set-auth-cookie query parameter (if enabled)
        if (this.allowLegacy && req.getQueryParameters().containsKey("set-auth-cookie")) {
            return true;
        }

        return false;
    }
}
