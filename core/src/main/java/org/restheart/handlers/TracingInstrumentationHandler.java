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

import org.restheart.http.HttpExchange;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import org.restheart.Bootstrapper;
import org.restheart.exchange.ByteArrayProxyResponse;
import org.slf4j.MDC;

public class TracingInstrumentationHandler extends PipelinedHandler {

    private final List<String> traceHeaders;
    private final boolean emptyTraceHeaders;

    public TracingInstrumentationHandler() {
        var _th = Bootstrapper.getConfiguration().logging().tracingHeaders();
        this.traceHeaders = _th == null ? new ArrayList<>() : _th;
        this.emptyTraceHeaders = this.traceHeaders.isEmpty();
    }

    public TracingInstrumentationHandler(final PipelinedHandler next) {
        super(next);
        var _th = Bootstrapper.getConfiguration().logging().tracingHeaders();
        this.traceHeaders = _th == null ? new ArrayList<>() : _th;
        this.emptyTraceHeaders = this.traceHeaders.isEmpty();
    }

    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        // Set trace ID: use first configured tracing header if available, otherwise use auto-generated ID
        if (emptyTraceHeaders) {
            // No tracing headers configured - use auto-generated trace ID (last 4 chars of requestId)
            var requestId = httpExchange.requestId();
            final var traceId = requestId.substring(Math.max(0, requestId.length() - 4));
            MDC.put("traceId", traceId);

            // Save the MDC context (including traceId) for async operations. The map is built here with what
            // this handler has just set: MDC.getCopyOfContextMap() copies the context twice at each request,
            // and would also save what a previous request left in the context of this thread.
            final var context = new HashMap<String, String>(4);
            context.put("traceId", traceId);
            ByteArrayProxyResponse.of(httpExchange).mdcContext(context);
            next(httpExchange);
        } else {
            var requestHeaders = httpExchange.requestHeaders();
            var responseHeaders = httpExchange.responseHeaders();

            // Tracing headers configured - try to use first header's value as trace ID
            var firstHeaderKey = traceHeaders.get(0);
            var traceIdFromHeader = requestHeaders.first(firstHeaderKey);

            final var context = new HashMap<String, String>(8);

            if (traceIdFromHeader != null) {
                // Use the first tracing header's value as the trace ID
                MDC.put("traceId", traceIdFromHeader);
                context.put("traceId", traceIdFromHeader);
                // Also add it with its actual header name so it shows in logs
                MDC.put(firstHeaderKey, traceIdFromHeader);
                context.put(firstHeaderKey, traceIdFromHeader);
                // Echo it back in response
                responseHeaders.set(firstHeaderKey, traceIdFromHeader);
            } else {
                // Fallback to auto-generated trace ID if header not present
                var requestId = httpExchange.requestId();
                final var traceId = requestId.substring(Math.max(0, requestId.length() - 4));
                MDC.put("traceId", traceId);
                context.put("traceId", traceId);
            }

            // Process remaining tracing headers (if any)
            for (int i = 1;i < traceHeaders.size();i++) {
                var headerKey = traceHeaders.get(i);
                var value = requestHeaders.first(headerKey);
                if (value != null) {
                    MDC.put(headerKey, value);
                    context.put(headerKey, value);
                    responseHeaders.set(headerKey, value);
                }
            }

            // Save the MDC context (including traceId and custom headers) for async operations
            ByteArrayProxyResponse.of(httpExchange).mdcContext(context);

            if (!httpExchange.isResponseComplete() && nextHandler() != null) {
                next(httpExchange);
            }

            this.traceHeaders.forEach(MDC::remove);
        }
    }
}
