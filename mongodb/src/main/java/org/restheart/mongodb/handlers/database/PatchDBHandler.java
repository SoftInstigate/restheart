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
package org.restheart.mongodb.handlers.database;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import java.util.Optional;

import org.bson.BsonValue;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.MongoResponse;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.mongodb.db.Databases;
import org.restheart.mongodb.interceptors.MetadataCachesSingleton;
import org.restheart.mongodb.utils.ResponseHelper;
import org.restheart.utils.HttpStatus;

import io.undertow.util.Headers;

/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class PatchDBHandler extends PipelinedHandler {
    private final Databases dbs = Databases.get();

    /**
     * Creates a new instance of PatchDBHandler
     */
    public PatchDBHandler() {
        super();
    }

    /**
     * Creates a new instance of PatchDBHandler
     *
     * @param next
     */
    public PatchDBHandler(PipelinedHandler next) {
        super(next);
    }

    /**
     * partial update db properties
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

        BsonValue _content = request.content();

        if (_content == null) {
            response.error(HttpStatus.SC_BAD_REQUEST, "no data provided");
            next(httpExchange);
            return;
        }

        // cannot PATCH an array
        if (!_content.isDocument()) {
            response.error(HttpStatus.SC_BAD_REQUEST, "data must be a json object");
            next(httpExchange);
            return;
        }

        var content = _content.asDocument();

        var result = dbs.upsertDB(
                Optional.ofNullable(request.clientSession()),
                request.rsOps(),
                request.dbName(),
                request.method(),
                request.dbProps() != null, // true if updating
                content,
                request.etag(),
                request.isETagCheckRequired());

        response.dbOperationResult(result);

        // inject the etag
        if (result.getEtag() != null) {
            ResponseHelper.injectEtagHeader(exchange, result.getEtag());
        }

        if (result.getHttpCode() == HttpStatus.SC_CONFLICT) {
            response.error(HttpStatus.SC_CONFLICT, "The database's ETag must be provided using the '" + Headers.IF_MATCH + "' header.");
            next(httpExchange);
            return;
        }

        response.status(result.getHttpCode());

        MetadataCachesSingleton.getInstance().invalidateDb(request.dbName());

        next(httpExchange);
    }
}
