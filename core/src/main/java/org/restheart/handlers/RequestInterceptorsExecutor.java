/*-
 * ========================LICENSE_START=================================
 * restheart-core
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

import java.util.List;

import org.restheart.exchange.ByteArrayProxyRequest;
import org.restheart.exchange.ByteArrayProxyResponse;
import org.restheart.exchange.Exchange;
import org.restheart.exchange.Request;
import org.restheart.exchange.Response;
import org.restheart.exchange.ServiceRequest;
import org.restheart.exchange.ServiceResponse;
import org.restheart.logging.RequestPhaseContext;
import org.restheart.logging.RequestPhaseContext.Phase;
import org.restheart.plugins.InterceptPoint;
import org.restheart.plugins.Interceptor;
import org.restheart.plugins.InterceptorException;
import org.restheart.plugins.PluginsRegistry;
import org.restheart.plugins.PluginsRegistryImpl;
import org.restheart.plugins.Service;
import org.restheart.utils.HttpStatus;
import org.restheart.utils.LambdaUtils;
import org.restheart.utils.PluginUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class RequestInterceptorsExecutor extends PipelinedHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(RequestInterceptorsExecutor.class);

    private final ResponseSender sender = new ResponseSender();

    private final InterceptPoint interceptPoint;

    private final PluginsRegistry pluginsRegistry = PluginsRegistryImpl.getInstance();

    /**
     *
     * @param interceptPoint
     */
    public RequestInterceptorsExecutor(InterceptPoint interceptPoint) {
        super(null);
        this.interceptPoint = interceptPoint;
    }

    /**
     * @param next
     * @param interceptPoint
     */
    public RequestInterceptorsExecutor(PipelinedHandler next, InterceptPoint interceptPoint) {
        super(next);
        this.interceptPoint = interceptPoint;
    }

    /**
     *
     * @param exchange
     * @throws Exception
     */
    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        final var exchange = UndertowHttpExchange.undertow(httpExchange);
        Request<?> request;
        Response<?> response;

        var handlingService = (Service<ServiceRequest<?>, ServiceResponse<?>>) PluginUtils.handlingService(pluginsRegistry, httpExchange);

        RequestPhaseContext.setPhase(Phase.PHASE_START);
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("{} INTERCEPTORS for {} {}", interceptPoint, exchange.getRequestMethod(), httpExchange.path());
        }

        List<Interceptor<?, ?>> interceptors;

        if (handlingService != null) {
            request = ServiceRequest.of(httpExchange, ServiceRequest.class);
            response = ServiceResponse.of(httpExchange, ServiceResponse.class);
            interceptors = pluginsRegistry.serviceInterceptors(handlingService, interceptPoint);
        } else {
            request = ByteArrayProxyRequest.of(httpExchange);
            response = ByteArrayProxyResponse.of(httpExchange);
            interceptors = pluginsRegistry.proxyInterceptors(interceptPoint);
        }

        if (interceptors.isEmpty()) {
            // nothing of this executor's own to resolve/run, but a pending denial from the
            // other invocation of this executor on the same exchange (REQUEST_BEFORE_AUTH's
            // response is the very same request/response pair REQUEST_AFTER_AUTH reads above)
            // must still reach the terminal check below: an empty list here must never bypass it.
            RequestPhaseContext.setPhase(Phase.INFO);
            LOGGER.debug("No interceptors found");
            RequestPhaseContext.setPhase(Phase.PHASE_END);
            LOGGER.debug("{} COMPLETED in 0ms", interceptPoint);
            RequestPhaseContext.reset();
        } else {
            // Each interceptor is resolved right before it is handled, in priority order, so its
            // resolve() sees what the interceptors before it attached to the request: the
            // properties of the db and of the collection, read by their injectors first of all at
            // REQUEST_AFTER_AUTH, are there for whoever decides on them, like the schema and the
            // constraints checkers. Resolving every interceptor up front and only then handling
            // them, as until 9.9.2, hid that state from resolve().
            RequestPhaseContext.setPhase(Phase.INFO);
            LOGGER.debug("Found {} interceptors", interceptors.size());

            // executionStartTime is only ever read by the debug log after the loop, so it's
            // skipped entirely when debug is disabled instead of paying for a clock read that
            // nothing will use. Per-interceptor timing below can't do the same: the error branch
            // needs a duration unconditionally, so nanoTime() is used there for resolution instead
            // (currentTimeMillis() is coarse enough to systematically show 0ms for fast interceptors).
            var executionStartTime = LOGGER.isDebugEnabled() ? System.nanoTime() : 0L;

            for (var ri : interceptors) {
                var interceptor = (Interceptor) ri;

                boolean resolved;
                try {
                    resolved = interceptor.resolve(request, response);
                } catch (Exception ex) {
                    LOGGER.warn("Error resolving interceptor {} for {} on intercept point {}", interceptor.getClass().getSimpleName(), httpExchange.path(), interceptPoint, ex);

                    Exchange.setInError(httpExchange);
                    LambdaUtils.throwsSneakyException(new InterceptorException("Error resolving interceptor " + interceptor.getClass().getSimpleName(), ex));
                    return;
                }

                if (!resolved) {
                    continue;
                }

                var interceptorStartTime = System.nanoTime();

                try {
                    RequestPhaseContext.setPhase(Phase.ITEM);
                    if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("{} (priority: {})", PluginUtils.name(interceptor), PluginUtils.priority(interceptor));
                    }

                    interceptor.handle(request, response);

                    RequestPhaseContext.setPhase(Phase.SUBITEM);
                    if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("✓ {}ms", (System.nanoTime() - interceptorStartTime) / 1_000_000);
                    }
                } catch (Exception ex) {
                    var interceptorDurationMs = (System.nanoTime() - interceptorStartTime) / 1_000_000;
                    RequestPhaseContext.setPhase(Phase.SUBITEM);
                    LOGGER.error("✗ FAILED after {}ms: {}", interceptorDurationMs, ex.getMessage());

                    Exchange.setInError(httpExchange);
                    LambdaUtils.throwsSneakyException(new InterceptorException("Error executing interceptor " + interceptor.getClass().getSimpleName(), ex));
                }
            }

            RequestPhaseContext.setPhase(Phase.PHASE_END);
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("{} COMPLETED in {}ms", interceptPoint, (System.nanoTime() - executionStartTime) / 1_000_000);
            }
            RequestPhaseContext.reset();
        }

        // If an interceptor sets the response as errored, stop processing the request and send
        // the response, at REQUEST_BEFORE_AUTH as at REQUEST_AFTER_AUTH. Until 9.9.2 an error set
        // before authentication was held back and sent after it, so that an unauthenticated
        // request could not learn, from the 404 of CollectionPropsInjector, whether a collection
        // exists. That hid the answer, not the query, and it cost the brute force guard its
        // point: wrong credentials got the 401 of the authentication, right ones the pending 429.
        // Now nothing that runs before authentication reads the database, and an error set there
        // is one a client may see without credentials.
        if (Exchange.isInError(httpExchange)) {
            // if in error but no status code use 400 Bad Request
            if (response.status() < 0) {
                response.status(HttpStatus.SC_BAD_REQUEST);
            }

            // if this is a service, handle OPTIONS
            // otherwise requests with bad content receive CORS errors
            if (handlingService != null && request.isOptions()) {
                handlingService.handleOptions(ServiceRequest.of(httpExchange, ServiceRequest.class));
            }

            sender.handleRequest(httpExchange);
        } else {
            next(httpExchange);
        }
    }
}
