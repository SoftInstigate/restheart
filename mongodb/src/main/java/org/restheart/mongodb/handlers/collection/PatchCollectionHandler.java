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
package org.restheart.mongodb.handlers.collection;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import java.util.Optional;

import org.bson.BsonValue;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.MongoResponse;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.mongodb.db.Databases;
import org.restheart.mongodb.interceptors.MetadataCachesSingleton;
import org.restheart.mongodb.utils.RequestHelper;
import org.restheart.utils.HttpStatus;


/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class PatchCollectionHandler extends PipelinedHandler {
    private final Databases dbs = Databases.get();

    /**
     * Creates a new instance of PatchCollectionHandler
     */
    public PatchCollectionHandler() {
        super();
    }

    /**
     * Creates a new instance of PatchCollectionHandler
     *
     * @param next
     */
    public PatchCollectionHandler(PipelinedHandler next) {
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
        var request = MongoRequest.of(httpExchange);
        var response = MongoResponse.of(httpExchange);

        if (request.isInError()) {
            next(httpExchange);
            return;
        }

        if (request.dbName().isEmpty()) {
            response.error(HttpStatus.SC_BAD_REQUEST, "wrong request, db name cannot be empty");
            next(httpExchange);
            return;
        }

        if (request.collectionName().isEmpty() || (request.collectionName().startsWith("_") && !request.collectionName().equals(MongoRequest.schemaStore()))) {
            response.error(HttpStatus.SC_BAD_REQUEST, "wrong request, collection name cannot be empty or start with _");
            next(httpExchange);
            return;
        }

        BsonValue _content = request.content();

        if (_content == null) {
            response.error(HttpStatus.SC_BAD_REQUEST, "no data provided");
            next(httpExchange);
            return;
        }

        // cannot PATCH with an array
        if (!_content.isDocument()) {
            response.error(HttpStatus.SC_BAD_REQUEST, "data must be a json object");
            next(httpExchange);
            return;
        }

        if (_content.asDocument().isEmpty()) {
            response.error(HttpStatus.SC_BAD_REQUEST, "no data provided");
            next(httpExchange);
            return;
        }

        final var content = _content.asDocument();

        var result = dbs.upsertCollection(
                Optional.ofNullable(request.clientSession()),
                request.rsOps(),
                request.dbName(),
                request.collectionName(),
                request.method(),
                request.collectionProps() != null, // true if updating
                content,
                request.etag(),
                request.isETagCheckRequired());

        if (RequestHelper.isResponseInConflict(result, exchange)) {
            next(httpExchange);
            return;
        }

        response.status(result.getHttpCode());

        MetadataCachesSingleton.getInstance().invalidateCollection(request.dbName(), request.collectionName());

        next(httpExchange);
    }

}
