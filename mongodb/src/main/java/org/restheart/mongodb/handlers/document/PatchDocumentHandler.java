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
package org.restheart.mongodb.handlers.document;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import java.util.Optional;

import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.MongoResponse;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.mongodb.db.Documents;
import org.restheart.mongodb.utils.RequestHelper;
import org.restheart.utils.BsonUtils;
import org.restheart.utils.HttpStatus;


/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class PatchDocumentHandler extends PipelinedHandler {

    private final Documents documents = Documents.get();

    /**
     * Creates a new instance of PatchDocumentHandler
     */
    public PatchDocumentHandler() {
        this(null);
    }

    public PatchDocumentHandler(PipelinedHandler next) {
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

        var _content = request.content();

        if (RequestHelper.isNotAcceptableContentForPatch(_content, exchange)) {
            next(httpExchange);
            return;
        }

        if (_content.isDocument()) {
            var content = _content.asDocument();
            var id = request.documentId();

            if (content.get("_id") == null) {
                content.put("_id", id);
            } else if (!content.get("_id").equals(id)) {
                response.error(HttpStatus.SC_BAD_REQUEST, "_id in json data cannot be different than id in URL");
                next(httpExchange);
                return;
            }
        }

        var result = documents.writeDocument(
                Optional.ofNullable(request.clientSession()),
                request.rsOps(),
                request.dbName(),
                request.collectionName(),
                request.method(),
                request.writeMode(),
                Optional.of(request.documentId()),
                Optional.ofNullable(request.filtersDocument()),
                Optional.ofNullable(request.shardKey()),
                _content,
                request.etag(),
                request.isETagCheckRequired());

        response.dbOperationResult(result);

        if (RequestHelper.isResponseInConflict(result, exchange)) {
            next(httpExchange);
            return;
        }

        // handle the case of error result with exception
        if (result.getCause() != null) {
            response.error(result.getHttpCode(), result.getCause().getMessage());
            next(httpExchange);
            return;
        }

        // a write mode that does not create answers 404 for a missing document; say which one, as a
        // GET does, rather than an empty body an agent reads as nothing at all
        if (result.getHttpCode() == HttpStatus.SC_NOT_FOUND) {
            response.error(HttpStatus.SC_NOT_FOUND,
                    "document " + BsonUtils.getIdAsString(request.documentId(), true) + " does not exist");
            next(httpExchange);
            return;
        }

        response.status(result.getHttpCode());

        next(httpExchange);
    }

}
