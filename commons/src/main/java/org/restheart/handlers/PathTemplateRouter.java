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

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import java.util.Objects;

import org.restheart.path.PathTemplateMatch;
import org.restheart.path.PathTemplateMatcher;

import io.undertow.util.AttachmentKey;
import io.undertow.util.StatusCodes;

/**
 * Routes a request to the handler bound to the path template its relative path matches, such as
 * {@code /{tenant}/coll}. A request that matches no template gets a 404.
 *
 * <p>It leaves the match in the exchange, for the handler to know the template that matched
 * and the values of its parameters: {@link org.restheart.exchange.Request#getPathTemplateMatch()}
 * reads it.</p>
 *
 * <p>It takes the place of Undertow's PathTemplateHandler, used without rewriting the query
 * parameters.</p>
 */
public class PathTemplateRouter extends PipelinedHandler {
    /** Where the match of the template is left in the exchange. */
    public static final AttachmentKey<PathTemplateMatch> PATH_TEMPLATE_MATCH = AttachmentKey.create(PathTemplateMatch.class);

    private final PathTemplateMatcher<PipelinedHandler> matcher = new PathTemplateMatcher<>();

    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        final var exchange = UndertowHttpExchange.undertow(httpExchange);
        final var match = matcher.match(exchange.getRelativePath());

        if (match == null) {
            exchange.setStatusCode(StatusCodes.NOT_FOUND);
            return;
        }

        exchange.putAttachment(PATH_TEMPLATE_MATCH, new PathTemplateMatch(match.getMatchedTemplate(), match.getParameters()));

        match.getValue().handleRequest(httpExchange);
    }

    /**
     * @param template the path template
     * @param handler the handler of the requests whose path matches it
     * @return this router
     */
    public PathTemplateRouter add(final String template, final PipelinedHandler handler) {
        Objects.requireNonNull(handler, "handler");
        matcher.add(template, handler);
        return this;
    }

    public PathTemplateRouter remove(final String template) {
        matcher.remove(template);
        return this;
    }
}
