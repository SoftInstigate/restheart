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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * A handler that rebuilds and encodes the query string from potentially modified query parameters.
 * 
 * <p>This handler serves a critical role in the request processing pipeline by:</p>
 * <ul>
 *   <li>Capturing the original query string before any modifications</li>
 *   <li>Rebuilding the query string after request interceptors may have modified parameters</li>
 *   <li>Properly URL-encoding all parameter values to ensure valid URLs</li>
 *   <li>Preserving the original query string for later reference</li>
 * </ul>
 * 
 * <p>The handler is particularly useful when request interceptors need to modify query
 * parameters, as {@code HttpExchange.queryParameters()} returns
 * a mutable map that can be modified but doesn't automatically update the query string.</p>
 * 
 * <p>Example usage in a pipeline:</p>
 * <pre>{@code
 * PipelinedHandler pipeline = PipelinedHandler.pipe(
 *     new QueryStringRebuilder(),
 *     new ParameterModifyingInterceptor(),
 *     new BusinessLogicHandler()
 * );
 * }</pre>
 * 
 * <p>After this handler processes a request:</p>
 * <ul>
 *   <li>The original query string is stored as an attachment on the exchange</li>
 *   <li>The query string is rebuilt from the current parameter map with proper encoding</li>
 *   <li>Subsequent handlers see the updated, properly encoded query string</li>
 * </ul>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @see #originalQueryString(HttpExchange)
 */
public class QueryStringRebuilder extends PipelinedHandler {

    /**
     * Attachment key for storing the original query string on the exchange.
     * This allows handlers to access the query string as it was before any modifications.
     */
    static final String ORIGINAL_QUERY_STRING = "restheart.commons.QueryStringRebuilder.original-query-string";

    /**
     * Creates a new instance of QueryStringRebuilder with a specified next handler.
     * 
     * <p>The handler will process the request by rebuilding the query string
     * and then forward the request to the next handler in the pipeline.</p>
     *
     * @param next the next handler in the pipeline to execute after rebuilding the query string
     */
    public QueryStringRebuilder(PipelinedHandler next) {
        super(next);
    }

    /**
     * Creates a new instance of QueryStringRebuilder without a next handler.
     * 
     * <p>This constructor creates a terminal handler that rebuilds the query
     * string but doesn't forward the request to any subsequent handler.</p>
     */
    public QueryStringRebuilder() {
        super(null);
    }

    /**
     * Rebuilds the query string from the parameters, that interceptors may have changed: parameters in
     * alphabetical order, values encoded.
     *
     * @param exchange the exchange of the request
     * @throws Exception if the next handler throws it
     */
    @Override
    public void handleRequest(final HttpExchange exchange) throws Exception {
        exchange.attachments().putIfAbsent(ORIGINAL_QUERY_STRING, exchange.queryString());

        final var rebuilt = new StringJoiner("&");
        new TreeMap<>(exchange.queryParameters()).forEach((name, values) -> {
            if (values.isEmpty()) {
                rebuilt.add(name + "=");
            }
            values.forEach(value -> rebuilt.add(name + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)));
        });
        exchange.queryString(rebuilt.toString());

        next(exchange);
    }

    /**
     * @param exchange the exchange of the request
     * @return the query string the client sent
     */
    public static String originalQueryString(final HttpExchange exchange) {
        return (String) exchange.attachments().getOrDefault(ORIGINAL_QUERY_STRING, exchange.queryString());
    }
}
