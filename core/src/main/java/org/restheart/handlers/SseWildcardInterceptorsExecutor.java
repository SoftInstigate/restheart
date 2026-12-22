/*-
 * ========================LICENSE_START=================================
 * restheart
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

package org.restheart.handlers;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.restheart.exchange.Exchange;
import org.restheart.exchange.SseHandshakeRequest;
import org.restheart.exchange.SseHandshakeResponse;
import org.restheart.logging.RequestPhaseContext;
import org.restheart.logging.RequestPhaseContext.Phase;
import org.restheart.plugins.InterceptPoint;
import org.restheart.plugins.InterceptorException;
import org.restheart.plugins.PluginRecord;
import org.restheart.plugins.PluginsRegistry;
import org.restheart.plugins.PluginsRegistryImpl;
import org.restheart.plugins.WildcardInterceptor;
import org.restheart.utils.HttpStatus;
import org.restheart.utils.LambdaUtils;
import org.restheart.utils.PluginUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/**
 * Runs the enabled {@link WildcardInterceptor}s for a given {@link InterceptPoint}
 * on the SSE handshake pipeline (see {@code PluginsRegistryImpl#plugSseService}).
 *
 * <p>{@code SseService} is a {@code Plugin}, not an {@code ExchangeTypeResolver}: an
 * SSE service declares no request/response types, so the type-equality check that
 * {@code RequestInterceptorsExecutor} uses to admit interceptors on the SERVICE
 * pipeline has nothing to compare against on this path, and the PROXY-pipeline
 * fallback only admits {@code ByteArrayProxyRequest}/{@code ByteArrayProxyResponse}
 * typed interceptors. {@code WildcardInterceptor} is the only interceptor category
 * that is meaningful here, so this executor admits only those, deliberately mirroring
 * the shape of {@link BeforeExchangeInitInterceptorsExecutor} (which solves the
 * analogous problem for {@code REQUEST_BEFORE_EXCHANGE_INIT}) rather than reusing
 * {@link RequestInterceptorsExecutor}, which several other handlers key off the
 * SERVICE/PROXY {@code PipelineInfo} type and must stay untouched.
 *
 * <p>Interceptors are invoked with {@code SseHandshakeRequest}/{@code SseHandshakeResponse},
 * a minimal concrete {@code ServiceRequest}/{@code ServiceResponse} pair that exposes path,
 * headers, query parameters and the authenticated account, and (on the response side) a
 * working {@code setInError}.
 *
 * <p>The SSE pipeline runs this executor twice for the same exchange: once at
 * {@code REQUEST_BEFORE_AUTH}, once at {@code REQUEST_AFTER_AUTH}. A denial raised via
 * {@code response.error(...)} is sent where it is raised, mirroring
 * {@link RequestInterceptorsExecutor} (see the comment above its terminal check: until 9.9.2 a
 * denial before authentication was held back until after it). The two invocations share a
 * single {@code SseHandshakeRequest}/{@code SseHandshakeResponse} pair for the exchange,
 * attached under an {@link AttachmentKey} owned by this class (deliberately not
 * {@code ServiceRequest}/{@code ServiceResponse}'s own {@code REQUEST_KEY}/{@code RESPONSE_KEY},
 * which other handlers on this pipeline rely on staying unpopulated): whichever invocation runs
 * first creates the pair, the other reuses it.
 *
 * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
 * @see WildcardInterceptor
 * @see SseHandshakeRequest
 * @see SseHandshakeResponse
 */
public class SseWildcardInterceptorsExecutor extends PipelinedHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(SseWildcardInterceptorsExecutor.class);

    /**
     * Attachment key under which the {@code SseHandshakeRequest} shared by the
     * {@code REQUEST_BEFORE_AUTH} and {@code REQUEST_AFTER_AUTH} invocations of this executor
     * is stored, so a denial raised before auth carries its request context to the invocation
     * that sends it.
     */
    private static final String SSE_HANDSHAKE_REQUEST_KEY = "restheart.core.SseWildcardInterceptorsExecutor.sse-handshake-request-key";

    /**
     * Attachment key under which the {@code SseHandshakeResponse} shared by the
     * {@code REQUEST_BEFORE_AUTH} and {@code REQUEST_AFTER_AUTH} invocations of this executor
     * is stored, so a denial raised before auth carries its status code and body to the
     * invocation that sends it.
     */
    private static final String SSE_HANDSHAKE_RESPONSE_KEY = "restheart.core.SseWildcardInterceptorsExecutor.sse-handshake-response-key";

    private final InterceptPoint interceptPoint;

    private final List<WildcardInterceptor> wildcardInterceptors;

    /**
     * Creates a new executor with no next handler.
     *
     * @param interceptPoint the intercept point this executor runs interceptors for
     */
    public SseWildcardInterceptorsExecutor(InterceptPoint interceptPoint) {
        this(null, interceptPoint);
    }

    /**
     * Creates a new executor.
     *
     * @param next the next handler in the pipeline
     * @param interceptPoint the intercept point this executor runs interceptors for
     */
    public SseWildcardInterceptorsExecutor(PipelinedHandler next, InterceptPoint interceptPoint) {
        super(next);
        this.interceptPoint = interceptPoint;

        PluginsRegistry pluginsRegistry = PluginsRegistryImpl.getInstance();

        this.wildcardInterceptors = pluginsRegistry.interceptors().stream()
                .filter(PluginRecord::isEnabled)
                .map(PluginRecord::instance)
                .filter(i -> i instanceof WildcardInterceptor)
                .filter(i -> PluginUtils.interceptPoint(i) == interceptPoint)
                .map(i -> (WildcardInterceptor) i)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        final var exchange = UndertowHttpExchange.undertow(httpExchange);
        var request = ((SseHandshakeRequest) org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().get(SSE_HANDSHAKE_REQUEST_KEY));
        if (request == null) {
            request = SseHandshakeRequest.of(exchange);
            org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().put(SSE_HANDSHAKE_REQUEST_KEY, request);
        }

        var response = ((SseHandshakeResponse) org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().get(SSE_HANDSHAKE_RESPONSE_KEY));
        if (response == null) {
            response = SseHandshakeResponse.of(exchange);
            org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().put(SSE_HANDSHAKE_RESPONSE_KEY, response);
        }

        if (this.wildcardInterceptors.isEmpty()) {
            // nothing of this executor's own to resolve/run, but a pending denial from the
            // other invocation of this executor on the same exchange (see the shared
            // request/response pair above) must still reach the terminal check below:
            // an empty list here must never bypass it.
            LOGGER.debug("{} SSE WILDCARD INTERCEPTORS: none registered", interceptPoint);
        } else {
            RequestPhaseContext.setPhase(Phase.PHASE_START);
            LOGGER.debug("{} SSE WILDCARD INTERCEPTORS for {} {}", interceptPoint, exchange.getRequestMethod(), exchange.getRequestPath());

            // resolved right before handled, in priority order, as RequestInterceptorsExecutor does:
            // resolve() sees what the interceptors before it attached to the request
            RequestPhaseContext.setPhase(Phase.INFO);
            LOGGER.debug("Found {} SSE wildcard interceptors", this.wildcardInterceptors.size());

            for (var ri : this.wildcardInterceptors) {
                boolean resolved;
                try {
                    resolved = ri.resolve(request, response);
                } catch (Exception ex) {
                    LOGGER.warn("Error resolving interceptor {} for {} on intercept point {}", ri.getClass().getSimpleName(), exchange.getRequestPath(), interceptPoint, ex);

                    Exchange.setInError(exchange);
                    LambdaUtils.throwsSneakyException(new InterceptorException("Error resolving interceptor " + ri.getClass().getSimpleName(), ex));
                    return;
                }

                if (!resolved) {
                    continue;
                }

                try {
                    RequestPhaseContext.setPhase(Phase.ITEM);
                    if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("{} (priority: {})", PluginUtils.name(ri), PluginUtils.priority(ri));
                    }

                    ri.handle(request, response);
                } catch (Exception ex) {
                    RequestPhaseContext.setPhase(Phase.SUBITEM);
                    LOGGER.error("✗ FAILED: {}", ex.getMessage());

                    Exchange.setInError(exchange);
                    LambdaUtils.throwsSneakyException(new InterceptorException("Error executing interceptor " + ri.getClass().getSimpleName(), ex));
                }
            }

            RequestPhaseContext.setPhase(Phase.PHASE_END);
            LOGGER.debug("{} SSE WILDCARD INTERCEPTORS COMPLETED", interceptPoint);
            RequestPhaseContext.reset();
        }

        // A denial takes effect where it is raised, mirroring RequestInterceptorsExecutor (see
        // the comment there: until 9.9.2 a denial before auth was held back until after it).
        // Reached unconditionally, not just when this executor has interceptors of its own.
        if (Exchange.isInError(exchange)) {
            if (response.status() < 0) {
                response.status(HttpStatus.SC_BAD_REQUEST);
            }

            exchange.setStatusCode(response.status());

            var body = new org.restheart.exchange.BufferedResponseBody();
            response.sendContent(body);
            if (body.size() > 0) {
                exchange.getResponseSender().send(body.buffers());
            } else {
                exchange.endExchange();
            }
        } else {
            next(exchange);
        }
    }
}
