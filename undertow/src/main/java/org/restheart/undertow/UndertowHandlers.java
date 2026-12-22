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
package org.restheart.undertow;

import org.restheart.handlers.PipelinedHandler;
import org.restheart.http.HttpExchange;

import io.undertow.server.HttpHandler;

/** Handlers of RESTHeart where Undertow needs its own, and the other way round. */
public final class UndertowHandlers {
    private UndertowHandlers() {
    }

    /**
     * @param handler an Undertow handler, such as the ones of static resources or of the proxy
     * @return the same handler as a handler of RESTHeart, that calls the next one if the response is not complete
     */
    public static PipelinedHandler of(final HttpHandler handler) {
        return new PipelinedHandler() {
            @Override
            public void handleRequest(final HttpExchange exchange) throws Exception {
                handler.handleRequest(UndertowHttpExchange.undertow(exchange));
                if (!exchange.isResponseComplete()) {
                    next(exchange);
                }
            }
        };
    }

    /**
     * @param handler a handler of RESTHeart
     * @return the same handler as an Undertow handler
     */
    public static HttpHandler undertow(final PipelinedHandler handler) {
        return exchange -> handler.handleRequest(UndertowHttpExchange.of(exchange));
    }
}
