/*-
 * ========================LICENSE_START=================================
 * restheart-graphql
 * %%
 * Copyright (C) 2020 - 2026 SoftInstigate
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

package org.restheart.graphql.predicates;

import org.apache.commons.jxpath.JXPathContext;
import org.bson.BsonValue;

import org.restheart.exchange.Request;
import org.restheart.exchange.UninitializedRequest;

import io.undertow.server.HttpServerExchange;
import io.undertow.server.ServerConnection;

/**
 * Helper class to create a void HttpServerExchange with a BsonValue attachment
 * and retrieve the document from it
 *
 * Needed to make the undertow's predicates work with BsonValue
 */
public class ExchangeWithBsonValue {
    public static HttpServerExchange exchange(BsonValue value) {
        var e = new HttpServerExchange((ServerConnection) null);
        org.restheart.exchange.UndertowHttpExchange.of(e).attachments().put(DOC_KEY, value);
        return e;
    }

    /**
     * @param value the value the predicates decide on
     * @return a request that carries the value, for a predicate to be resolved on
     */
    public static Request<?> request(BsonValue value) {
        return UninitializedRequest.of(exchange(value));
    }

    public static BsonValue value(HttpServerExchange exchange) {
        return ((BsonValue) org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().get(DOC_KEY));
    }

    /**
     * To enhance the performance of XPath expression evaluations, this method caches the
     * JXPathContext object. This cached context facilitates quicker lookups and reduces the
     * overhead associated with creating new contexts for each query.
     *
     * For more information, refer to {@link org.restheart.utils.BsonUtils#get(JXPathContext docCtx, String path)}
     *
     * @param exchange The exchange containing the BsonValue from which the JXPathContext is constructed.
     * @return The JXPathContext built from the BsonValue attached to the exchange.
     */
    public static JXPathContext jxPathCtx(HttpServerExchange exchange) {
        var ctx = ((JXPathContext) org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().get(JX_PATH_CTX_KEY));

        if (ctx == null) {
            ctx = JXPathContext.newContext(value(exchange));
            org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().put(JX_PATH_CTX_KEY, ctx);
        }

        return ctx;
    }

    private static final String DOC_KEY = "restheart.graphql.ExchangeWithBsonValue.doc-key";
    private static final String JX_PATH_CTX_KEY = "restheart.graphql.ExchangeWithBsonValue.jx-path-ctx-key";
}
