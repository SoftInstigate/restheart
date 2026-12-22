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
package org.restheart.utils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import org.restheart.http.Headers;
import org.restheart.http.HttpExchange;
import org.restheart.security.Account;

/**
 * Sends a request to this same RESTHeart, through its whole handler chain, without a socket: the MCP
 * tools and the document chunking act as the user through it. It is provided by the HTTP server, see
 * {@link org.restheart.http.HttpServer#inProcessDispatcher()}, and injected with
 * {@code @Inject("in-process-dispatcher")}.
 *
 * <p>
 * The request carries no credential. {@link #dispatchAs} attaches the {@link Account} of the caller to
 * the exchange under {@link #PRINCIPAL}, and an authentication mechanism that accepts it only on an
 * exchange marked with {@link #IN_PROCESS} signs the request in. The dispatcher sets the marker and the
 * account on the exchange, so they cannot arrive from the wire.
 * </p>
 */
public abstract class InProcessDispatcher {
    /** what came back: status code, response headers and the whole body */
    public record Response(int status, Headers headers, byte[] body) {
        public String bodyAsString() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    /**
     * Marks an exchange that entered the handler chain through this dispatcher rather
     * than through a listener. Handlers whose work only makes sense for an external
     * client (request logging, CORS, metering) can step aside for such an exchange;
     * authentication, authorization, interceptors and services must not look at it.
     * Read it with {@code Exchange.isInProcess(exchange)}.
     */
    public static final String IN_PROCESS = "restheart.commons.InProcessDispatcher.in-process";

    /**
     * The identity an in-process request runs with, attached by {@link #dispatchAs} before the
     * chain runs. Meaningful only together with {@link #IN_PROCESS}: an authentication mechanism
     * must accept it on a marked exchange and ignore it everywhere else.
     */
    public static final String PRINCIPAL = "restheart.commons.InProcessDispatcher.principal";

    /**
     * How long a dispatch waits for its response unless configured otherwise. Long on purpose:
     * the caller parks a virtual thread, so waiting costs nothing, and a dispatch may run a
     * write that calls an external service, such as an embedding provider, for every document.
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(10);

    private volatile Duration timeout = DEFAULT_TIMEOUT;

    /** @return how long a dispatch waits for its response */
    public final Duration timeout() {
        return timeout;
    }

    /**
     * Sets how long a dispatch waits for its response, from the next dispatch on.
     *
     * @param timeout a positive duration
     * @throws IllegalArgumentException if {@code timeout} is null, zero or negative
     */
    public final void setTimeout(final Duration timeout) {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("the in-process dispatch timeout must be positive, got " + timeout);
        }
        this.timeout = timeout;
    }

    /**
     * Dispatches one request and waits for the whole response.
     *
     * @param method  the HTTP method
     * @param target  the request target, path plus optional query string, as it would appear on the request line
     * @param headers the request headers; {@code Host} defaults to {@code localhost}; framing and connection headers are replaced
     * @param body    the request body, or {@code null}
     * @return the response
     * @throws IOException      if the exchange fails
     * @throws TimeoutException if the response does not complete within the timeout
     */
    public final Response dispatch(final String method, final String target, final Headers headers, final byte[] body) throws IOException, TimeoutException {
        return dispatch(method, target, headers, body, null);
    }

    /**
     * Dispatches one request as {@code principal}: the account is attached to the exchange under
     * {@link #PRINCIPAL} for the in-process authentication mechanism to sign the request in.
     *
     * @see #dispatch(String, String, Headers, byte[])
     */
    public final Response dispatchAs(final Account principal, final String method, final String target, final Headers headers, final byte[] body) throws IOException, TimeoutException {
        return dispatch(method, target, headers, body, principal == null ? null : exchange -> exchange.attachments().put(PRINCIPAL, principal));
    }

    /**
     * Dispatches one request, letting {@code onExchange} customize the exchange right before the
     * handler chain runs, when the {@link #IN_PROCESS} marker is already set.
     *
     * @param onExchange what to do on the exchange, such as attaching something to it, or null
     * @see #dispatch(String, String, Headers, byte[])
     */
    public abstract Response dispatch(String method, String target, Headers headers, byte[] body, Consumer<HttpExchange> onExchange) throws IOException, TimeoutException;
}
