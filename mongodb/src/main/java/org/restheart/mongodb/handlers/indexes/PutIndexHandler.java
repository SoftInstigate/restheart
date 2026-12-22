/*-
 * ========================LICENSE_START=================================
 * restheart-mongodb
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
package org.restheart.mongodb.handlers.indexes;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import java.util.Optional;

import org.bson.BsonDocument;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.MongoResponse;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.mongodb.db.Databases;
import org.restheart.utils.HttpStatus;


/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class PutIndexHandler extends PipelinedHandler {
    private final Databases dbs = Databases.get();

    /**
     * Creates a new instance of PutIndexHandler
     */
    public PutIndexHandler() {
        super();
    }

    /**
     * Creates a new instance of PutIndexHandler
     * @param next
     */
    public PutIndexHandler(PipelinedHandler next) {
        super(next);
    }

    /**
     *
     * @param exchange
     * @throws Exception
     */
    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        final var exchange = UndertowHttpExchange.undertow(httpExchange);
        var request = MongoRequest.of(exchange);
        var response = MongoResponse.of(exchange);

        if (request.isInError()) {
            next(exchange);
            return;
        }

        final String id = request.indexId();

        if (id.startsWith("_")) {
            response.error(HttpStatus.SC_BAD_REQUEST, "index name cannot start with _");
            next(exchange);
            return;
        }

        final BsonValue _content = request.content();

        // must be an object
        if (!_content.isDocument()) {
            response.error(HttpStatus.SC_BAD_REQUEST, "data cannot be an array");
            next(exchange);
            return;
        }

        var content = _content.asDocument();

        var _keys = content.get("keys");
        var _ops = content.get("ops");

        // must be an object, mandatory
        if (_keys == null || !_keys.isDocument()) {
            response.error(HttpStatus.SC_BAD_REQUEST, "keys must be a json object");
            next(exchange);
            return;
        }

        // must be an object, optional
        if (_ops != null && !_ops.isDocument()) {
            response.error(HttpStatus.SC_BAD_REQUEST, "ops must be a json object");
            next(exchange);
            return;
        }

        var ops = _ops == null ? new BsonDocument() : _ops.asDocument();
        ops.put("name", new BsonString(id));

        var keys = _keys.asDocument();

        if (keys == null) {
            response.error(HttpStatus.SC_BAD_REQUEST, "wrong request, content must include 'keys' object", null);
            next(exchange);
            return;
        }

        try {
            dbs.createIndex(
                    Optional.ofNullable(request.clientSession()),
                    request.rsOps(),
                    request.dbName(),
                    request.collectionName(),
                    keys,
                    Optional.of(ops));
        } catch (Throwable t) {
            response.error(HttpStatus.SC_BAD_REQUEST, "error creating the index", t);
            next(exchange);
            return;
        }

        response.status(HttpStatus.SC_CREATED);

        next(exchange);
    }
}
