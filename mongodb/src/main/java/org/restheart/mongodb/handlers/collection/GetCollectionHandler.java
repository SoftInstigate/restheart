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

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.json.JsonParseException;
import org.restheart.exchange.IllegalQueryParameterException;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.MongoResponse;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.mongodb.MongoServiceConfiguration;
import org.restheart.mongodb.db.Databases;
import org.restheart.mongodb.utils.ResponseHelper;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.undertow.util.HttpString;

/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class GetCollectionHandler extends PipelinedHandler {
    private final Databases dbs = Databases.get();
    private final boolean isGetCollectionCacheEnabled = MongoServiceConfiguration.get().isGetCollectionCacheEnabled();

    private static final Logger LOGGER = LoggerFactory.getLogger(GetCollectionHandler.class);


    /**
     *
     */
    public GetCollectionHandler() {
        super();
    }

    /**
     *
     * @param next
     */
    public GetCollectionHandler(PipelinedHandler next) {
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

        long size = -1;

        if (request.isCount()) {
            var filters = request.filtersDocument();
            var estimate = request.isEstimatedCount();
            size = dbs.getCollectionSize(
                    Optional.ofNullable(request.clientSession()),
                    request.rsOps(),
                    request.dbName(),
                    request.collectionName(),
                    filters,
                    estimate);

            var actualStrategy = estimate && (filters == null || filters.isEmpty()) ? "estimated" : "exact";
            exchange.getResponseHeaders().put(new HttpString("X-Count-Strategy"), actualStrategy);
        }

        // ***** get data
        BsonArray data = null;

        if (request.pagesize() > 0) {
            BsonDocument filter, sort;

            try {
                filter = request.filtersDocument();
            } catch (JsonParseException jpe) {
                // invalid filter parameter
                LOGGER.debug("invalid filter parameter {}", request.filter(), jpe);
                MongoResponse.of(httpExchange).error(HttpStatus.SC_BAD_REQUEST, "Invalid filter parameter");
                next(httpExchange);
                return;
            }

            try {
                sort = request.sortByDocument();
            } catch (JsonParseException jpe) {
                // invalid sort parameter
                LOGGER.debug("invalid sort parameter {}", request.filter(), jpe);
                MongoResponse.of(httpExchange).error(HttpStatus.SC_BAD_REQUEST, "Invalid sort parameter");
                next(httpExchange);
                return;
            }

            data = dbs.getCollectionData(
                    Optional.ofNullable(request.clientSession()),
                    request.rsOps(),
                    request.dbName(),
                    request.collectionName(),
                    request.page(),
                    request.pagesize(),
                    sort,
                    filter,
                    request.hintValue(),
                    request.projectionDocument(),
                    request.isCache() && isGetCollectionCacheEnabled);
        }

        if (httpExchange.isComplete()) {
            // if an error occured getting data, the exchange is already closed
            return;
        }

        try {
            response.content(data);
            response.count(size);

            response.contentTypeAsJson();
            response.status(HttpStatus.SC_OK);

            ResponseHelper.injectEtagHeader(httpExchange, request.collectionProps());

            // call the ResponseTransformerMetadataHandler if piped in
            next(httpExchange);
        } catch (IllegalQueryParameterException ex) {
            MongoResponse.of(httpExchange).error(HttpStatus.SC_BAD_REQUEST, ex.getMessage(), ex);
            next(httpExchange);
        }
    }
}
