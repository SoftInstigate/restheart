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
package org.restheart.http;

import org.restheart.configuration.Configuration;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.plugins.ConfigurablePlugin;

/**
 * An HTTP server that runs RESTHeart: it listens, and hands every request to the pipeline of
 * RESTHeart as an {@link HttpExchange}.
 *
 * <p>A server is a plugin, registered with {@code @RegisterPlugin}. Exactly one must be enabled:
 * with none or with more than one, RESTHeart stops at startup and says which ones it found.</p>
 */
public interface HttpServer extends ConfigurablePlugin {
    /**
     * Starts listening.
     *
     * @param root the root handler of the pipeline of RESTHeart
     * @param configuration the configuration of RESTHeart: listeners, TLS, buffers, threads
     * @throws Exception if the server cannot start
     */
    void start(PipelinedHandler root, Configuration configuration) throws Exception;

    /**
     * Stops accepting requests and waits for those in progress.
     *
     * @param timeoutMillis how long to wait, at most
     * @throws InterruptedException if the wait is interrupted
     */
    void shutdown(long timeoutMillis) throws InterruptedException;

    /** Stops the server and releases its resources. */
    void stop();

    /**
     * The handlers the server puts at the start of the pipeline of a service, before those of
     * RESTHeart: for instance, reading the body without blocking and moving a blocking service to
     * a virtual thread, on a server whose connections are served by IO threads.
     *
     * @param blocking true if the service may block
     * @param configuration the configuration of RESTHeart
     * @return the handlers, in order; none by default
     */
    default java.util.List<PipelinedHandler> serviceEntry(final boolean blocking, final Configuration configuration) {
        return java.util.List.of();
    }

    /**
     * Wraps the call to a service, for instance to compress its response.
     *
     * <p>The handler returned takes the place of {@code service} in the pipeline: after calling it, it
     * calls {@code next}, unless the response is complete, or nothing is sent to the client.</p>
     *
     * @param service the handler that calls the service
     * @param sender sends the response RESTHeart prepared, for a request the wrapper refuses
     * @param configuration the configuration of RESTHeart
     * @return the wrapped handler; the same handler by default
     */
    default PipelinedHandler aroundService(final PipelinedHandler service, final PipelinedHandler sender, final Configuration configuration) {
        return service;
    }

    /**
     * Passes requests on to a backend: RESTHeart binds the handler to the location of the resource,
     * after authentication, authorization and the interceptors of the request.
     *
     * <p>When {@link org.restheart.exchange.ProxyRequest#content(HttpExchange) the content of the
     * request} is in memory, that is what goes to the backend. When the backend answers,
     * {@code onResponse} runs, once, before the client gets anything: it may change the headers
     * and, if {@code needsContent}, the content, which the server reads whole and sets with
     * {@link org.restheart.exchange.ProxyResponse#content(HttpExchange, byte[])} before, and sends
     * after. It may change the status too, but a server is allowed to ignore that when
     * {@code needsContent}, as Undertow does.</p>
     *
     * @param resource the settings of the proxy
     * @param targets the addresses of the backend, at least one, among which requests are spread
     * @param onResponse runs on the response of the backend
     * @param needsContent whether {@code onResponse} may need the content
     * @param sender sends the response RESTHeart prepared, for a request the handler refuses
     * @param configuration the configuration of RESTHeart
     * @return the handler
     * @throws java.security.GeneralSecurityException if TLS towards the backend cannot be set up
     * @throws UnsupportedOperationException if this server has no proxy: RESTHeart stops at startup and says so
     */
    default PipelinedHandler proxy(org.restheart.configuration.ProxiedResource resource, java.util.List<java.net.URI> targets, PipelinedHandler onResponse,
                                   boolean needsContent, PipelinedHandler sender, Configuration configuration) throws java.security.GeneralSecurityException {
        throw new UnsupportedOperationException("this HTTP server has no reverse proxy");
    }

    /**
     * Serves the files of a directory, without listing it.
     *
     * @param directory the directory
     * @param welcomeFile the file served for the directory itself
     * @return the handler, called on a thread that can block
     * @throws UnsupportedOperationException if this server does not serve files: RESTHeart stops at startup and says so
     */
    default PipelinedHandler staticResources(final java.nio.file.Path directory, final String welcomeFile) {
        throw new UnsupportedOperationException("this HTTP server does not serve static files");
    }

    /**
     * Asked for before the server starts, because plugins are given it when they are created; it is
     * used after.
     *
     * @return what sends a request to this server without a socket, always the same
     */
    org.restheart.utils.InProcessDispatcher inProcessDispatcher();
}
