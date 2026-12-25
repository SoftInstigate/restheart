/*-
 * ========================LICENSE_START=================================
 * mstash-auth
 * %%
 * Copyright (C) 2026 RESTHeart contributors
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
package org.restheart.examples.mstash;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.restheart.configuration.ConfigurationException;
import org.restheart.exchange.Request;
import org.restheart.exchange.Response;
import org.restheart.plugins.Inject;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.security.AuthMechanism;
import org.restheart.security.JwtAccount;
import org.restheart.security.SecurityContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Verifies m-stash bearer tokens for one configured application.
 *
 * @author ranfysvalle02
 */
@RegisterPlugin(name = "mStashAuthMechanism",
        description = "authenticates m-stash bearer tokens",
        enabledByDefault = false,
        priority = -100)
public class MStashAuthMechanism implements AuthMechanism {
    private static final Logger LOGGER = LoggerFactory.getLogger(MStashAuthMechanism.class);
    private static final int MAX_RESPONSE_BYTES = 16 * 1024;
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Inject("config")
    private Map<String, Object> config;

    private URI verificationUrl;
    private String appKey;
    private String appId;
    private HttpClient client;

    public MStashAuthMechanism() {
    }

    MStashAuthMechanism(Map<String, Object> config) {
        this.config = config;
    }

    @OnInit
    public void init() throws ConfigurationException {
        String url = required("verification-url");
        appKey = required("app-key");
        appId = config.containsKey("app-id") ? required("app-id") : null;
        if (!appKey.matches("[A-Za-z0-9._~-]+")) {
            throw new ConfigurationException("mStashAuthMechanism: invalid app-key");
        }
        try {
            verificationUrl = URI.create(url);
        } catch (IllegalArgumentException ex) {
            throw new ConfigurationException("mStashAuthMechanism: invalid verification-url", ex);
        }

        var host = verificationUrl.getHost();
        var scheme = verificationUrl.getScheme();
        boolean localHttp = "http".equalsIgnoreCase(scheme)
                && ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host));
        if (host == null || (!"https".equalsIgnoreCase(scheme) && !localHttp)
                || verificationUrl.getUserInfo() != null || verificationUrl.getQuery() != null
                || verificationUrl.getFragment() != null) {
            throw new ConfigurationException("mStashAuthMechanism: verification-url must be HTTPS, or HTTP on localhost");
        }

        client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private String required(String key) throws ConfigurationException {
        if (config == null || !(config.get(key) instanceof String value) || value.isBlank()
                || !value.equals(value.trim()) || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            throw new ConfigurationException("mStashAuthMechanism requires a non-empty " + key);
        }
        return value;
    }

    @Override
    public Outcome authenticate(Request<?> request, SecurityContext securityContext) {
        var headers = request.headers().all("Authorization");
        if (headers == null || headers.isEmpty()) {
            return Outcome.NOT_ATTEMPTED;
        }
        if (headers.size() != 1) {
            return reject(securityContext);
        }

        var header = headers.getFirst();
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Outcome.NOT_ATTEMPTED;
        }
        var token = header.substring(7);
        if (!token.matches("[A-Za-z0-9._~+/-]+=*")) {
            return reject(securityContext);
        }

        var verification = HttpRequest.newBuilder(verificationUrl)
                .timeout(TIMEOUT)
                .header("X-M-Stash-App", appKey)
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        try {
            var result = client.send(verification,
                    info -> HttpResponse.BodySubscribers.limiting(
                            HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8), MAX_RESPONSE_BYTES));
            if (result.statusCode() != 200) {
                if (result.statusCode() != 401 && result.statusCode() != 403) {
                    LOGGER.warn("m-stash token verification returned HTTP {}", result.statusCode());
                }
                return reject(securityContext);
            }

            return authenticateVerifiedResponse(result.body(), securityContext);
        } catch (IOException ex) {
            LOGGER.warn("Could not verify m-stash token: verification service unavailable or response too large");
            return reject(securityContext);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            LOGGER.warn("m-stash token verification was interrupted");
            return reject(securityContext);
        } catch (JsonParseException | IllegalStateException ex) {
            LOGGER.warn("m-stash token verification returned malformed JSON");
            return reject(securityContext);
        }
    }

    private Outcome authenticateVerifiedResponse(String body, SecurityContext securityContext) {
        var data = JsonParser.parseString(body).getAsJsonObject();
        var active = data.get("active");
        var claimsElement = data.get("claims");
        if (active == null || !active.isJsonPrimitive()
                || !active.getAsJsonPrimitive().isBoolean() || !active.getAsBoolean()
                || claimsElement == null || !claimsElement.isJsonObject()) {
            LOGGER.warn("m-stash token verification returned an invalid response");
            return reject(securityContext);
        }

        var claims = claimsElement.getAsJsonObject();
        var uid = stringClaim(claims, "uid");
        var verifiedAppId = stringClaim(claims, "appId");
        if (uid == null || uid.isBlank() || verifiedAppId == null || verifiedAppId.isBlank()
                || (appId != null && !appId.equals(verifiedAppId))) {
            LOGGER.warn("m-stash token verification returned invalid identity or application claims");
            return reject(securityContext);
        }

        var properties = new JsonObject();
        properties.addProperty("uid", uid);
        properties.addProperty("appId", verifiedAppId);
        var account = new JwtAccount(uid, Set.of("mstash-user"), properties.toString());
        securityContext.authenticationComplete(account, mechanismName(), false);
        return Outcome.AUTHENTICATED;
    }

    private static String stringClaim(JsonObject claims, String name) {
        var value = claims.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : null;
    }

    private Outcome reject(SecurityContext securityContext) {
        securityContext.authenticationFailed("m-stash token not verified", mechanismName());
        return Outcome.NOT_AUTHENTICATED;
    }

    @Override
    public Challenge sendChallenge(Request<?> request, Response<?> response, SecurityContext securityContext) {
        var headers = request.http().responseHeaders();
        if (headers == null) {
            throw new IllegalStateException("m-stash authentication challenge requires response headers");
        }
        headers.add("WWW-Authenticate", "Bearer");
        return new Challenge(true, 401);
    }
}
