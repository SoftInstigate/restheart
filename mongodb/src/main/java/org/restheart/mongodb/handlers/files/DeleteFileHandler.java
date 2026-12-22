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
import io.undertow.util.Headers;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.MongoResponse;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.mongodb.db.GridFs;
import org.restheart.mongodb.utils.ResponseHelper;
import org.restheart.utils.HttpStatus;

/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class DeleteFileHandler extends PipelinedHandler {

    private final GridFs gridFs = GridFs.get();

    /**
     * Creates a new instance of DeleteFileHandler
     *
     */
    public DeleteFileHandler() {
        this(null);
    }

    /**
     * Creates a new instance of DeleteFileHandler
     *
     * @param next
     */
    public DeleteFileHandler(PipelinedHandler next) {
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

        var result = this.gridFs.deleteFile(
                request.rsOps(),
                request.dbName(),
                request.collectionName(),
                request.documentId(),
                request.filtersDocument(),
                request.etag(),
                request.isETagCheckRequired());

        response.dbOperationResult(result);

        // inject the etag
        if (result.getEtag() != null) {
            ResponseHelper.injectEtagHeader(exchange, result.getEtag());
        }

        if (result.getHttpCode() == HttpStatus.SC_CONFLICT) {
            response.error(HttpStatus.SC_CONFLICT, "The file's ETag must be provided using the '" + Headers.IF_MATCH + "' header");
            next(httpExchange);
            return;
        }

        response.status(result.getHttpCode());

        next(httpExchange);
    }
}
