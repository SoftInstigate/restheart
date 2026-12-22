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
package org.restheart.mongodb.handlers.files;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.MongoResponse;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.mongodb.db.GridFs;
import org.restheart.mongodb.db.OperationResult;
import org.restheart.mongodb.utils.MongoURLUtils;
import org.restheart.utils.HttpStatus;
import org.restheart.utils.RepresentationUtils;


/**
 *
 * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
 */
public class PostBucketHandler extends PipelinedHandler {

    private final GridFs gridFs = GridFs.get();

    /**
     *
     */
    public PostBucketHandler() {
        this(null);
    }

    /**
     *
     * @param next
     */
    public PostBucketHandler(PipelinedHandler next) {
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

        // must be an object
        if (!request.content().isDocument()) {
            response.error(HttpStatus.SC_BAD_REQUEST, "data cannot be an array");
            next(httpExchange);
            return;
        }

        var metadata = request.content().asDocument();

        OperationResult result;

        if (request.fileInputStream() != null) {
            result = gridFs.createFile(
                    request.rsOps(),
                    request.dbName(),
                    request.collectionName(),
                    metadata,
                    request.fileInputStream());
        } else {
            response.error(HttpStatus.SC_BAD_REQUEST, "POST file request is in a bad format");
            next(httpExchange);
            return;
        }

        response.dbOperationResult(result);

        // insert the Location handler
        response.headers().add("Location",
                RepresentationUtils.getReferenceLink(MongoURLUtils.getRemappedRequestURL(exchange), result.getNewId()));

        response.status(result.getHttpCode());

        next(httpExchange);
    }
}
