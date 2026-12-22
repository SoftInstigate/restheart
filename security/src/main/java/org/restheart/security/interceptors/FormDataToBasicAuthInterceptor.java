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
package org.restheart.security.interceptors;

import com.google.common.net.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.ServiceRequest;
import org.restheart.exchange.ServiceResponse;
import org.restheart.exchange.UninitializedRequest;
import org.restheart.plugins.InterceptPoint;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.WildcardInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.undertow.server.handlers.form.FormData;
import io.undertow.server.handlers.form.FormParserFactory;
import io.undertow.util.Headers;

/**
 * Converts OAuth 2.0 form data (application/x-www-form-urlencoded) to Basic Auth header
 * for /token endpoints. This allows RESTHeart to accept both HTTP Basic Auth and
 * OAuth 2.0 Resource Owner Password Credentials Grant format.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
@RegisterPlugin(
        name = "formDataToBasicAuthInterceptor",
        description = "Converts OAuth 2.0 form data to an Authorization header for /token and /authorize",
        interceptPoint = InterceptPoint.REQUEST_BEFORE_EXCHANGE_INIT,
        enabledByDefault = true
)
public class FormDataToBasicAuthInterceptor implements WildcardInterceptor {
    private static final Logger LOGGER = LoggerFactory.getLogger(FormDataToBasicAuthInterceptor.class);

    /** Set on the exchange when credentials for {@code POST /authorize} came from the form body. */
    public static final String FORM_CREDENTIALS_FOR_AUTHORIZE = "restheart.security.FormDataToBasicAuthInterceptor.form-credentials-for-authorize";

    private static final String TOKEN_ENDPOINT = "/token";
    private static final String TOKEN_COOKIE_ENDPOINT = "/token/cookie";
    private static final String AUTHORIZE_ENDPOINT = "/authorize";
    private static final String FORM_CONTENT_TYPE = "application/x-www-form-urlencoded";
    private static final String GRANT_TYPE_PASSWORD = "password";
    private static final String GRANT_TYPE_CLIENT_CREDENTIALS = "client_credentials";
    private static final String GRANT_TYPE_AUTHORIZATION_CODE = "authorization_code";
    private static final String GRANT_TYPE_REFRESH_TOKEN = "refresh_token";
    private static final FormParserFactory FORM_PARSER = FormParserFactory.builder().build();

    @Override
    public void handle(ServiceRequest<?> req, ServiceResponse<?> res) throws Exception {
        // At REQUEST_BEFORE_EXCHANGE_INIT, request is UninitializedRequest
        if (!(req instanceof UninitializedRequest)) {
            return;
        }

        var uninitReq = (UninitializedRequest) req;
        var path = uninitReq.path();
        var contentType = uninitReq.contentType();
        var hasAuthHeader = uninitReq.headers().contains(HttpHeaders.AUTHORIZATION);

        // Only process /token, /token/cookie, or /authorize endpoints with form data
        if ((!TOKEN_ENDPOINT.equals(path) && !TOKEN_COOKIE_ENDPOINT.equals(path) && !AUTHORIZE_ENDPOINT.equals(path)) ||
                contentType == null ||
                !contentType.startsWith(FORM_CONTENT_TYPE)) {
            return;
        }

        // Only process POST requests
        if (!uninitReq.isPost()) {
            return;
        }

        // Set custom request initializer to parse form data
        // This is needed even if auth header exists, to properly consume the form data body
        uninitReq.setCustomRequestInitializer(he -> {
            // the form parser of Undertow still reads the Undertow exchange, until #864 replaces it
            var e = org.restheart.exchange.UndertowHttpExchange.undertow(he);
            try {
                // Parse form data using Undertow's FormParserFactory
                var parser = FORM_PARSER.createParser(e);

                if (parser == null) {
                    LOGGER.debug("Could not create form parser for {}", path);
                    throw new IllegalArgumentException("Invalid form data");
                }

                FormData formData = parser.parseBlocking();

                // POST /authorize: extract username+password, inject Basic Auth, mark attachment
                if (AUTHORIZE_ENDPOINT.equals(path)) {
                    org.restheart.exchange.UndertowHttpExchange.of(e).attachments().put(FORM_CREDENTIALS_FOR_AUTHORIZE, Boolean.TRUE);

                    // A person who signed in with a social provider has a token, not a password:
                    // the callback delivered it to the sign-in page, which puts it in the form
                    // because completing the flow must be a browser navigation (the response is a
                    // 302 the browser has to follow), and a navigation cannot carry a header.
                    var accessToken = getFormValue(formData, "access_token");

                    if (accessToken != null && !accessToken.isEmpty()) {
                        e.getRequestHeaders().put(Headers.AUTHORIZATION, "Bearer " + accessToken);
                        LOGGER.debug("Converted the form's access_token to a Bearer header for /authorize");
                        ByteArrayRequest.init(e);
                        return;
                    }

                    var username = getFormValue(formData, "username");
                    var password = getFormValue(formData, "password");
                    if (username != null && !username.isEmpty() && password != null && !password.isEmpty()) {
                        var encoded = Base64.getEncoder()
                                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
                        e.getRequestHeaders().put(Headers.AUTHORIZATION, "Basic " + encoded);
                        LOGGER.debug("Converted form credentials to Basic Auth for /authorize, user '{}'", username);
                    } else {
                        LOGGER.debug("Missing username or password in form body for /authorize");
                    }
                    ByteArrayRequest.init(e);
                    return;
                }

                // Only convert to Basic Auth if no auth header exists
                if (!hasAuthHeader) {
                    // Extract form parameters
                    var grantType = getFormValue(formData, "grant_type");

                    // Validate grant_type
                    if (grantType == null || (!GRANT_TYPE_PASSWORD.equals(grantType) && !GRANT_TYPE_CLIENT_CREDENTIALS.equals(grantType)
                            && !GRANT_TYPE_AUTHORIZATION_CODE.equals(grantType) && !GRANT_TYPE_REFRESH_TOKEN.equals(grantType))) {
                        LOGGER.debug("Invalid or missing grant_type for {}, expected 'password', 'client_credentials', 'authorization_code' or 'refresh_token', got '{}'",
                                path, grantType);
                        throw new IllegalArgumentException("Invalid grant_type. Must be 'password', 'client_credentials', 'authorization_code' or 'refresh_token'");
                    }

                    // authorization_code grant: no Basic Auth conversion needed.
                    // FormData attachment is already stored by the parser; AuthTokenService will read it.
                    // Neither grant carries user credentials: one presents an authorization code,
                    // the other the token being renewed. Both are read from the form by AuthTokenService.
                    if (GRANT_TYPE_AUTHORIZATION_CODE.equals(grantType) || GRANT_TYPE_REFRESH_TOKEN.equals(grantType)) {
                        LOGGER.debug("{} grant for {}: skipping Basic Auth conversion", grantType, path);
                        ByteArrayRequest.init(e);
                        return;
                    }

                    String username;
                    String password;

                    if (GRANT_TYPE_CLIENT_CREDENTIALS.equals(grantType)) {
                        // client_credentials: use client_id and client_secret
                        username = getFormValue(formData, "client_id");
                        password = getFormValue(formData, "client_secret");

                        if (username == null || username.isEmpty()) {
                            LOGGER.debug("Missing client_id parameter for {} with grant_type=client_credentials", path);
                            throw new IllegalArgumentException("Missing required parameter: client_id");
                        }

                        if (password == null || password.isEmpty()) {
                            LOGGER.debug("Missing client_secret parameter for {} with grant_type=client_credentials", path);
                            throw new IllegalArgumentException("Missing required parameter: client_secret");
                        }
                    } else {
                        // password grant: use username and password
                        username = getFormValue(formData, "username");
                        password = getFormValue(formData, "password");

                        if (username == null || username.isEmpty()) {
                            LOGGER.debug("Missing username parameter for {}", path);
                            throw new IllegalArgumentException("Missing required parameter: username");
                        }

                        if (password == null || password.isEmpty()) {
                            LOGGER.debug("Missing password parameter for {}", path);
                            throw new IllegalArgumentException("Missing required parameter: password");
                        }
                    }

                    // Convert to Basic Auth format
                    var credentials = username + ":" + password;
                    var encodedCredentials = Base64.getEncoder()
                            .encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
                    var authHeader = "Basic " + encodedCredentials;

                    // Inject Authorization header
                    e.getRequestHeaders().put(Headers.AUTHORIZATION, authHeader);

                    LOGGER.debug("Converted OAuth 2.0 form data (grant_type={}) to Basic Auth for user '{}' on {}",
                            grantType, username, path);
                } else {
                    LOGGER.debug("Auth header already present, form data parsed but not used for authentication on {}", path);
                }

            } catch (Exception ex) {
                LOGGER.debug("Invalid OAuth 2.0 form data for {}: {}", path, ex.getMessage());
                var r = ByteArrayRequest.init(e);
                r.inError(true);
                return;
            }
            ByteArrayRequest.init(e);
        });
    }

    /**
     * Get first value from FormData for a given field name
     */
    private String getFormValue(FormData formData, String fieldName) {
        var field = formData.getFirst(fieldName);
        if (field != null && !field.isFileItem()) {
            return field.getValue();
        }
        return null;
    }

    @Override
    public boolean resolve(ServiceRequest<?> req, ServiceResponse<?> res) {
        // At REQUEST_BEFORE_EXCHANGE_INIT, request is UninitializedRequest
        if (!(req instanceof UninitializedRequest)) {
            return false;
        }

        var uninitReq = (UninitializedRequest) req;
        var path = uninitReq.path();
        var contentType = uninitReq.contentType();
        var hasAuthHeader = uninitReq.headers().contains(HttpHeaders.AUTHORIZATION);

        // Only resolve for /token, /token/cookie, or /authorize endpoints with form data and no auth header
        return uninitReq.isPost() &&
                (TOKEN_ENDPOINT.equals(path) || TOKEN_COOKIE_ENDPOINT.equals(path) || AUTHORIZE_ENDPOINT.equals(path)) &&
                contentType != null &&
                contentType.startsWith(FORM_CONTENT_TYPE) &&
                !hasAuthHeader;
    }
}
