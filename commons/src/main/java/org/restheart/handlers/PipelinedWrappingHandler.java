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
package org.restheart.handlers;

import org.restheart.http.HttpExchange;
import org.restheart.exchange.ServiceRequest;
import org.restheart.exchange.ServiceResponse;
import org.restheart.logging.RequestPhaseContext;
import org.restheart.logging.RequestPhaseContext.Phase;
import org.restheart.plugins.Service;
import org.restheart.utils.PluginUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/**
 * A specialized PipelinedHandler that wraps PipelinedHandler or Service instances
 * to integrate them into a handler pipeline.
 *
 * <p>This class acts as an adapter, allowing a handler that does not call the next one, or a {@link Service},
 * to be used within a {@link PipelinedHandler} chain. This is particularly useful when:</p>
 * <ul>
 *   <li>Integrating existing handlers into a pipeline</li>
 *   <li>Using RESTHeart services as part of a processing chain</li>
 *   <li>Mixing pipelined and non-pipelined handlers in the same flow</li>
 * </ul>
 *
 * <p>The wrapper ensures that after the wrapped handler completes its processing,
 * the request is automatically forwarded to the next handler in the pipeline
 * (unless the response has already been completed).</p>
 *
 * <p>Example usage:</p>
 * <pre>{@code
 * // Wrap a handler
 * PipelinedHandler standardHandler = new PipelinedHandler() {
 *     public void handleRequest(HttpExchange exchange) {
 *         exchange.responseHeaders().set("Content-Type", "text/plain");
 *         exchange.send(new ByteBuffer[] { StandardCharsets.UTF_8.encode("Hello") });
 *     }
 * };
 *
 * PipelinedHandler pipeline = PipelinedHandler.pipe(
 *     new AuthHandler(),
 *     PipelinedWrappingHandler.wrap(standardHandler),
 *     new LoggingHandler()
 * );
 * }</pre>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @see PipelinedHandler
 * @see Service
 */
public class PipelinedWrappingHandler extends PipelinedHandler {

    /**
     * The wrapped handler that will be executed when this handler processes a request.
     */
    private final PipelinedHandler wrapped;

    /**
     * Creates a new instance of PipelinedWrappingHandler that wraps a Service.
     *
     * <p>This constructor wraps a RESTHeart Service implementation and links it
     * to the next handler in the pipeline chain. The Service is internally
     * wrapped in a ServiceWrapper that adapts it to a handler.</p>
     *
     * @param <R> the type of ServiceRequest the service handles
     * @param <S> the type of ServiceResponse the service produces
     * @param next the next handler in the pipeline to execute after the service
     * @param service the Service to wrap and integrate into the pipeline
     */
    private <R extends ServiceRequest<?>, S extends ServiceResponse<?>> PipelinedWrappingHandler(PipelinedHandler next, Service<R, S> service) {
        super(next);
        wrapped = new ServiceWrapper<>(service);
    }

    private PipelinedWrappingHandler(final PipelinedHandler next, final PipelinedHandler handler, final boolean ofRestHeart) {
        super(next);
        wrapped = handler;
    }

    /**
     * @param handler a handler of RESTHeart to wrap
     * @return the wrapping handler, with no next handler
     */
    public static PipelinedWrappingHandler wrap(final PipelinedHandler handler) {
        return new PipelinedWrappingHandler(null, handler, true);
    }

    /**
     * @param next the next handler
     * @param handler a handler of RESTHeart to wrap
     * @return the wrapping handler
     */
    public static PipelinedWrappingHandler wrap(final PipelinedHandler next, final PipelinedHandler handler) {
        return new PipelinedWrappingHandler(next, handler, true);
    }

    /**
     * Creates a PipelinedWrappingHandler that wraps a Service.
     *
     * <p>This factory method creates a wrapper with no next handler,
     * making it suitable as the last handler in a pipeline. The Service
     * is adapted to work as a handler.</p>
     *
     * @param <R> the type of ServiceRequest the service handles
     * @param <S> the type of ServiceResponse the service produces
     * @param service the Service to wrap
     * @return a new PipelinedWrappingHandler wrapping the provided service
     */
    public static <R extends ServiceRequest<?>, S extends ServiceResponse<?>> PipelinedWrappingHandler wrap(Service<R, S> service) {
        return wrap(null, service);
    }

    /**
     * Creates a PipelinedWrappingHandler that wraps a Service with a specified next handler.
     *
     * <p>This factory method creates a wrapper that will forward requests to the
     * specified next handler after the service completes (unless the response
     * is already complete). The Service is adapted to work within the
     * handler interface.</p>
     *
     * @param <R> the type of ServiceRequest the service handles
     * @param <S> the type of ServiceResponse the service produces
     * @param next the next handler in the pipeline
     * @param service the Service to wrap
     * @return a new PipelinedWrappingHandler wrapping the provided service
     */
    public static <R extends ServiceRequest<?>, S extends ServiceResponse<?>> PipelinedWrappingHandler wrap(PipelinedHandler next, Service<R, S> service) {
        return new PipelinedWrappingHandler(next, service);
    }

    /**
     * Handles the HTTP request by delegating to the wrapped handler.
     *
     * <p>This method executes the wrapped handler and then, if the response
     * is not already complete, forwards the request to the next handler
     * in the pipeline. This allows wrapped handlers to:</p>
     * <ul>
     *   <li>Process and modify the request before it continues down the pipeline</li>
     *   <li>Complete the response entirely, stopping further processing</li>
     *   <li>Add headers or other modifications that subsequent handlers can use</li>
     * </ul>
     *
     * <p>The response is considered complete if the wrapped handler has
     * already sent response data or explicitly marked it as complete.</p>
     *
     * @param exchange the HTTP server exchange to process
     * @throws Exception if the wrapped handler or next handler throws an exception
     */
    /**
     * Handles the request by converting it to the service's expected types.
     *
     * <p>This method:
     * <ol>
     *   <li>Applies the service's request transformer to create a typed request object</li>
     *   <li>Applies the service's response transformer to create a typed response object</li>
     *   <li>Invokes the service's handle method with the typed objects</li>
     * </ol>
     *
     * @param exchange the HTTP server exchange to process
     * @throws Exception if the service or its transformers throw an exception
     */
    @Override
    protected PipelinedHandler inner() {
        return wrapped;
    }

    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        if (wrapped == null) {
            next(httpExchange);
        } else {
            wrapped.handleRequest(httpExchange);

            if (!httpExchange.isResponseComplete()) {
                next(httpExchange);
            }
        }
    }
}

/**
 * Internal adapter class that wraps a RESTHeart Service as a PipelinedHandler.
 *
 * <p>This class bridges the gap between the Service interface (which uses
 * typed request/response objects) and a handler (which uses
 * HttpExchange). It applies the service's request and response
 * transformers to convert between the two models.</p>
 *
 * @param <R> the type of ServiceRequest the service handles
 * @param <S> the type of ServiceResponse the service produces
 */
class ServiceWrapper<R extends ServiceRequest<?>, S extends ServiceResponse<?>> extends PipelinedHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServiceWrapper.class);

    /**
     * The wrapped service instance.
     */
    final Service<R, S> service;

    /**
     * Creates a new ServiceWrapper for the specified service.
     *
     * @param service the service to wrap
     */
    ServiceWrapper(Service<R, S> service) {
        this.service = service;
        this.serviceName = PluginUtils.name(service);
        this.serviceClass = service.getClass().getSimpleName();
    }

    // read once: used only in log messages
    private final String serviceName;
    private final String serviceClass;

    @Override
    protected String name() {
        return "ServiceWrapper[" + serviceClass + "]";
    }

    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        final var debug = LOGGER.isDebugEnabled();
        var startTime = System.currentTimeMillis();

        if (debug) {
            RequestPhaseContext.phase(Phase.PHASE_START);
            LOGGER.debug("SERVICE: {} ({})", serviceName, serviceClass);
        }

        try {
            // Apply service transformers and execute
            var serviceRequest = service.request().apply(httpExchange);
            var serviceResponse = service.response().apply(httpExchange);

            if (debug) {
                RequestPhaseContext.phase(Phase.INFO);
                LOGGER.debug("Request/Response: {} → {}",
                        serviceRequest.getClass().getSimpleName(), serviceResponse.getClass().getSimpleName());
            }

            service.handle(serviceRequest, serviceResponse);

            if (debug) {
                RequestPhaseContext.phase(Phase.PHASE_END);
                LOGGER.debug("✓ SERVICE COMPLETED - Status: {} ({}ms)", serviceResponse.status(), System.currentTimeMillis() - startTime);
            }
            RequestPhaseContext.reset();

        } catch (Exception ex) {
            var duration = System.currentTimeMillis() - startTime;
            RequestPhaseContext.phase(Phase.PHASE_END);
            LOGGER.error("Service execution failed: {} for {} {} after {}ms, error: {}",
                    serviceName, httpExchange.method(), httpExchange.path(), duration, ex.getMessage());
            RequestPhaseContext.reset();
            throw ex;
        }
    }
}
