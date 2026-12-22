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
}
