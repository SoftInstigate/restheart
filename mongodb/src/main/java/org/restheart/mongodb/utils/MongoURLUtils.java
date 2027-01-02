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
package org.restheart.mongodb.utils;

import static org.restheart.exchange.ExchangeKeys.FALSE_KEY_ID;
import static org.restheart.exchange.ExchangeKeys.MAX_KEY_ID;
import static org.restheart.exchange.ExchangeKeys.MIN_KEY_ID;
import static org.restheart.exchange.ExchangeKeys.NULL_KEY_ID;
import static org.restheart.exchange.ExchangeKeys.TRUE_KEY_ID;
import static org.restheart.mongodb.MongoServiceConfigurationKeys.INSTANCE_BASE_URL_OVERRIDE;

import java.util.Arrays;
import java.util.Objects;

import org.bson.*;
import org.bson.json.JsonParseException;
import org.bson.types.ObjectId;
import org.restheart.exchange.ExchangeKeys.DOC_ID_TYPE;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.Request;
import org.restheart.exchange.UnsupportedDocumentIdException;
import org.restheart.mongodb.MongoServiceConfiguration;
import org.restheart.mongodb.MongoServiceConfigurationKeys;
import org.restheart.utils.BsonUtils;
import org.restheart.utils.URLUtils;

import io.undertow.server.HttpServerExchange;

/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class MongoURLUtils extends URLUtils {

    /**
     *
     * @param id
     * @return
     * @throws UnsupportedDocumentIdException
     */
    public static DOC_ID_TYPE checkId(final BsonValue id) throws UnsupportedDocumentIdException {
        Objects.requireNonNull(id);

        final var type = id.getBsonType();

        return switch (type) {
            case STRING -> DOC_ID_TYPE.STRING;
            case OBJECT_ID -> DOC_ID_TYPE.OID;
            case BOOLEAN -> DOC_ID_TYPE.BOOLEAN;
            case NULL -> DOC_ID_TYPE.NULL;
            case INT32 -> DOC_ID_TYPE.NUMBER;
            case INT64 -> DOC_ID_TYPE.NUMBER;
            case DOUBLE -> DOC_ID_TYPE.NUMBER;
            case MAX_KEY -> DOC_ID_TYPE.MAXKEY;
            case MIN_KEY -> DOC_ID_TYPE.MINKEY;
            case DATE_TIME -> DOC_ID_TYPE.DATE;
            case TIMESTAMP -> DOC_ID_TYPE.DATE;
            default -> throw new UnsupportedDocumentIdException("unknown _id type: " + id.getClass().getSimpleName());
        };
    }

    /**
     * Gets the id as object from its string representation in the document URI
     * NOTE: for POST the special string id are checked by
     * BodyInjectorHandler.checkSpecialStringId()
     *
     * @param id
     * @param type
     * @return
     * @throws UnsupportedDocumentIdException
     */
    public static BsonValue getDocumentIdFromURI(final String id, DOC_ID_TYPE type)
            throws UnsupportedDocumentIdException {
        if (id == null) {
            return null;
        }

        if (type == null) {
            type = DOC_ID_TYPE.STRING_OID;
        }

        // MaxKey can be also determined from the _id
        if (MAX_KEY_ID.equalsIgnoreCase(id)) {
            return new BsonMaxKey();
        }

        // MaxKey can be also determined from the _id
        if (MIN_KEY_ID.equalsIgnoreCase(id)) {
            return new BsonMinKey();
        }

        // null can be also determined from the _id
        if (NULL_KEY_ID.equalsIgnoreCase(id)) {
            return new BsonNull();
        }

        // true can be also determined from the _id
        if (TRUE_KEY_ID.equalsIgnoreCase(id)) {
            return new BsonBoolean(true);
        }

        // false can be also determined from the _id
        if (FALSE_KEY_ID.equalsIgnoreCase(id)) {
            return new BsonBoolean(false);
        }

        try {
            return switch (type) {
                case STRING_OID -> getIdAsStringOrObjectId(id);
                case OID -> getIdAsObjectId(id);
                case STRING -> new BsonString(id);
                case NUMBER -> getIdAsNumber(id);
                case MINKEY -> new BsonMinKey();
                case MAXKEY -> new BsonMaxKey();
                case DATE -> getIdAsDate(id);
                case BOOLEAN -> getIdAsBoolean(id);
                case NULL -> new BsonNull();
                default -> new BsonString(id);
            };
        } catch (final IllegalArgumentException iar) {
            throw new UnsupportedDocumentIdException(iar);
        }
    }

    /**
     * The URL a client reaches this request at, for a {@code Location} header: see
     * {@link #remappedRequestURL(String, HttpServerExchange)}.
     *
     * @param exchange the request being served
     * @return the request URL as a client outside the proxy would write it
     */
    public static String getRemappedRequestURL(final HttpServerExchange exchange) {
        return remappedRequestURL(MongoServiceConfiguration.get().getInstanceBaseURL(), exchange);
    }

    /**
     * The URL a client reaches this request at, for a {@code Location} header.
     *
     * <p>Not the exchange's own URL: behind a proxy that terminates TLS the exchange is plain
     * {@code http}, and a {@code Location} saying so sends the client to a scheme the service is
     * not published on — found in production, on the URI an MCP agent is told to read a created
     * document back from (#749). In order:
     * <ol>
     *   <li>{@code instance-base-url} as attached to this request under
     *       {@link MongoServiceConfigurationKeys#INSTANCE_BASE_URL_OVERRIDE}, by a multi-tenant
     *       deployment that knows which tenant the request is for — no configured value can be
     *       right for every tenant of a shared node;</li>
     *   <li>{@code instance-base-url} as configured;</li>
     *   <li>the forwarded scheme and host, each when present, else the request's own — the same
     *       resolution the OAuth metadata and the MCP catalogue use, through
     *       {@link URLUtils#externalBaseUrl(String, HttpServerExchange)}.</li>
     * </ol>
     *
     * <p>An {@code instance-base-url}, attached or configured, names this service's own mount, so
     * the path relative to it follows; otherwise the whole request path does.
     *
     * @param instanceBaseUrl the configured {@code instance-base-url}, or {@code null}
     * @param exchange the request being served
     * @return the request URL as a client outside the proxy would write it, without the query
     */
    public static String remappedRequestURL(final String instanceBaseUrl, final HttpServerExchange exchange) {
        var attached = exchange.getAttachment(Request.ATTACHED_PARAMS_KEY);

        var ibu = attached != null && attached.get(INSTANCE_BASE_URL_OVERRIDE) instanceof String override && !override.isBlank()
                ? override
                : instanceBaseUrl;

        if (ibu != null) {
            return removeTrailingSlashes(ibu).concat(exchange.getRelativePath());
        }

        var base = externalBaseUrl(null, exchange);

        // no Host at all: the exchange still knows the address it was reached on
        return base.isEmpty() ? exchange.getRequestURL() : base.concat(exchange.getRequestURI());
    }

    /**
     *
     * @param request
     * @param dbName
     * @param collName
     * @param id
     * @return
     * @throws org.restheart.exchange.UnsupportedDocumentIdException
     */
    public static String getUriWithDocId(
            final MongoRequest request,
            final String dbName,
            final String collName,
            final BsonValue id) throws UnsupportedDocumentIdException {
        final var docIdType = MongoURLUtils.checkId(id);

        final var sb = new StringBuilder();

        sb.append("/")
                .append(dbName)
                .append("/")
                .append(collName)
                .append("/")
                .append(getIdAsStringNoBrachets(id));

        if (docIdType == DOC_ID_TYPE.STRING && ObjectId.isValid(id.asString().getValue())) {
            sb.append("?id_type=STRING");
        } else if (docIdType != DOC_ID_TYPE.STRING && docIdType != DOC_ID_TYPE.OID) {
            sb.append("?id_type=").append(docIdType.name());
        }

        return request.requestPathFromMongoUri(sb.toString());
    }

    /**
     *
     * @param request
     * @param dbName
     * @param collName
     * @param ids
     * @return
     * @throws org.restheart.exchange.UnsupportedDocumentIdException
     */
    public static String getUriWithFilterMany(
            final MongoRequest request,
            final String dbName,
            final String collName,
            final BsonValue[] ids) throws UnsupportedDocumentIdException {
        final var sb = new StringBuilder();

        ///db/coll/?filter={"ref":{"$in":{"a","b","c"}}
        sb.append("/").append(dbName).append("/").append(collName).append("?")
                .append("filter={").append("'")
                .append("_id").append("'").append(":")
                .append("{'$in'").append(":")
                .append(getIdsString(ids)).append("}}");

        return request.requestPathFromMongoUri(sb.toString());
    }

    /**
     *
     * @param request
     * @param dbName
     * @param collName
     * @param referenceField
     * @param id
     * @return
     * @throws org.restheart.exchange.UnsupportedDocumentIdException
     */
    public static String getUriWithFilterOne(
            final MongoRequest request,
            final String dbName,
            final String collName,
            final String referenceField,
            final BsonValue id) throws UnsupportedDocumentIdException {
        final var sb = new StringBuilder();

        ///db/coll/?filter={"ref":{"$in":{"a","b","c"}}
        sb.append("/").append(dbName).append("/").append(collName).append("?")
                .append("filter={").append("'")
                .append(referenceField).append("'")
                .append(":")
                .append(getIdString(id))
                .append("}");

        return request.requestPathFromMongoUri(sb.toString());
    }

    /**
     *
     * @param request
     * @param dbName
     * @param collName
     * @param referenceField
     * @param id
     * @return
     * @throws org.restheart.exchange.UnsupportedDocumentIdException
     */
    public static String getUriWithFilterManyInverse(
            final MongoRequest request,
            final String dbName,
            final String collName,
            final String referenceField,
            final BsonValue id) throws UnsupportedDocumentIdException {
        final var sb = new StringBuilder();

        ///db/coll/?filter={'referenceField':{"$elemMatch":{'ids'}}}
        sb.append("/").append(dbName).append("/").append(collName).append("?")
                .append("filter={'").append(referenceField)
                .append("':{").append("'$elemMatch':{'$eq':")
                .append(getIdString(id)).append("}}}");

        return BsonUtils.minify(request.requestPathFromMongoUri(sb.toString())).toString();
    }

    private static BsonNumber getIdAsNumber(final String id) throws IllegalArgumentException {
        final var ret = parseId(id, "number");

        if (ret.isNumber()) {
            return ret.asNumber();
        } else {
            throw new IllegalArgumentException("The id is not a valid number " + id);
        }
    }

    private static BsonDateTime getIdAsDate(final String id) throws IllegalArgumentException {
        final var ret = parseId(id, "date");

        if (ret.isDateTime()) {
            return ret.asDateTime();
        } else if (ret.isInt32()) {
            return new BsonDateTime(0l + ret.asInt32().getValue());
        } else if (ret.isInt64()) {
            return new BsonDateTime(ret.asInt64().getValue());
        } else {
            throw new IllegalArgumentException("The id is not a valid date " + id);
        }

    }

    /**
     * Parses an id, reporting one that is blank or not valid JSON as an IllegalArgumentException
     */
    private static BsonValue parseId(final String id, final String type) throws IllegalArgumentException {
        final BsonValue ret;

        try {
            ret = BsonUtils.parse(id);
        } catch (final JsonParseException jpe) {
            throw new IllegalArgumentException("The id is not a valid " + type + " " + id, jpe);
        }

        if (ret == null) {
            throw new IllegalArgumentException("The id is not a valid " + type + " " + id);
        }

        return ret;
    }

    private static BsonBoolean getIdAsBoolean(final String id) throws IllegalArgumentException {
        if (id.equals(TRUE_KEY_ID)) {
            return new BsonBoolean(true);
        }

        if (id.equals(FALSE_KEY_ID)) {
            return new BsonBoolean(false);
        }

        throw new IllegalArgumentException("The id is not a valid boolean " + id);
    }

    private static BsonObjectId getIdAsObjectId(final String id) throws IllegalArgumentException {
        if (!ObjectId.isValid(id)) {
            throw new IllegalArgumentException("The id is not a valid ObjectId " + id);
        }

        return new BsonObjectId(new ObjectId(id));
    }

    private static BsonValue getIdAsStringOrObjectId(final String id) {
        if (ObjectId.isValid(id)) {
            return getIdAsObjectId(id);
        }

        return new BsonString(id);
    }

    private static String getIdAsStringNoBrachets(final BsonValue id) throws UnsupportedDocumentIdException {
        if (id == null) {
            return null;
        } else if (id.isString()) {
            return id.asString().getValue();
        } else if (id.isObjectId()) {
            return id.asObjectId().getValue().toHexString();
        } else {
            return BsonUtils.minify(BsonUtils.toJson(id)).toString();
        }
    }

    private static String getIdsString(final BsonValue[] ids) throws UnsupportedDocumentIdException {
        if (ids == null) {
            return null;
        }

        var cont = 0;
        final var idsArray = new String[ids.length];

        for (BsonValue id : ids) {
            idsArray[cont] = getIdString(id);
            cont++;
        }

        return BsonUtils.minify(Arrays.toString(idsArray)).toString();
    }
}
