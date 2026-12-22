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
package org.restheart.exchange;

import org.restheart.http.RequestBody;
import com.google.common.net.HttpHeaders;
import static org.restheart.exchange.ExchangeKeys.*;
import org.restheart.utils.BsonUtils;

import static org.restheart.utils.BsonUtils.array;
import static org.restheart.utils.BsonUtils.document;
import static org.restheart.utils.URLUtils.removeTrailingSlashes;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonInvalidOperationException;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.bson.json.JsonMode;
import org.bson.json.JsonParseException;
import org.restheart.exchange.ExchangeKeys.DOC_ID_TYPE;
import org.restheart.exchange.ExchangeKeys.HAL_MODE;
import org.restheart.exchange.ExchangeKeys.REPRESENTATION_FORMAT;
import org.restheart.exchange.ExchangeKeys.TYPE;
import org.restheart.exchange.ExchangeKeys.WRITE_MODE;
import org.restheart.mongodb.RSOps;
import org.restheart.mongodb.db.sessions.ClientSessionImpl;
import org.restheart.mongodb.utils.MongoMountResolver;
import org.restheart.mongodb.utils.MongoMountResolver.ResolvedContext;
import org.restheart.utils.MongoServiceAttachments;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.undertow.server.HttpServerExchange;
import org.restheart.handlers.PathTemplateRouter;
import org.restheart.path.PathTemplateMatch;

/**
 * Request implementation specialized for MongoDB operations through RESTHeart.
 * <p>
 * This class extends BsonRequest to provide comprehensive support for MongoDB-specific
 * HTTP requests, including database, collection, and document operations. It handles
 * the parsing and validation of MongoDB-specific query parameters, path parsing,
 * and provides convenient access methods for MongoDB resource operations.
 * </p>
 * <p>
 * MongoRequest supports all MongoDB resource types including:
 * <ul>
 *   <li>Databases and collections</li>
 *   <li>Documents and bulk operations</li>
 *   <li>Indexes and aggregations</li>
 *   <li>GridFS files and buckets</li>
 *   <li>Schemas and metadata</li>
 *   <li>Sessions and transactions</li>
 *   <li>Change streams</li>
 * </ul>
 * </p>
 * <p>
 * The class automatically parses request paths to determine the MongoDB resource
 * type and extracts relevant parameters such as database names, collection names,
 * document IDs, and operation-specific parameters. It also handles query parameter
 * parsing for pagination, filtering, sorting, and other MongoDB operations.
 * </p>
 * <p>
 * Key features:
 * <ul>
 *   <li>Automatic MongoDB resource type detection from request paths</li>
 *   <li>Query parameter parsing for MongoDB operations (filter, sort, page, etc.)</li>
 *   <li>Support for MongoDB-specific headers and content types</li>
 *   <li>Integration with MongoDB sessions and transactions</li>
 *   <li>GridFS file upload and download support</li>
 *   <li>HAL (Hypertext Application Language) formatting options</li>
 *   <li>Comprehensive validation for MongoDB resource names and parameters</li>
 * </ul>
 * </p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class MongoRequest extends BsonRequest {
    private static final Logger LOGGER = LoggerFactory.getLogger(MongoRequest.class);

    /**
     * Name of the request attached param that an interceptor sets when it has already written
     * the result of an aggregation: the aggregation handler then leaves the response as it is,
     * and the RESPONSE interceptors run on it as on any other aggregation. Setting the request
     * in error instead would skip them too.
     */
    public static final String AGGREGATION_ANSWERED = "aggregation-answered";

    /** The URI pattern that matches this request (from path template matching). */
    private final String whereUri;

    /** The specific resource URI that this request targets. */
    private final String whatUri;

    /** Array of path segments extracted from the MongoDB resource URI. */
    private final String[] pathTokens;

    /** Database properties/metadata document. */
    private BsonDocument dbProps;

    /** Collection properties/metadata document. */
    private BsonDocument collectionProps;

    /** Input stream for GridFS file uploads. */
    private InputStream fileInputStream;

    /** Current page number for paginated results (1-based). */
    private int page = 1;

    /** Number of items per page for paginated results. */
    private int pagesize = 100;

    /** Whether to include count information in the response. */
    private boolean count = false;

    /** Whether the count should be computed via estimatedDocumentCount (metadata-based, fast) instead of the exact countDocuments. Falls back to exact when a filter is present. */
    private boolean estimatedCount = false;

    /** Whether ETag validation is required for this request. */
    private boolean etagCheckRequired = false;

    /** The write mode for document operations (insert, update, upsert). */
    private WRITE_MODE writeMode = null;

    /** Whether response caching is enabled. */
    private boolean cache;

    /** Filter criteria for MongoDB queries. */
    private Deque<String> filter = null;

    /** Variables for aggregation pipeline operations. */
    private BsonDocument aggregationVars = null;

    /** Field projection keys for limiting returned document fields. */
    private Deque<String> keys = null;

    /** Sort criteria for MongoDB queries. */
    private Deque<String> sortBy = null;

    /** Query optimization hints for MongoDB operations. */
    private Deque<String> hint = null;

    /** Expected document ID type for validation and parsing. */
    private DOC_ID_TYPE docIdType = DOC_ID_TYPE.STRING_OID;

    /** The MongoDB resource type determined from the request path. */
    private final TYPE type;

    /** The response representation format (HAL, Standard, etc.). */
    private REPRESENTATION_FORMAT representationFormat;

    /** The parsed document ID for document-level operations. */
    private BsonValue documentId;

    /** The MongoDB resource URI extracted from the request path. */
    private String mongoResourceUri = null;

    /** The ETag value from the If-Match header for optimistic concurrency control. */
    private final String etag;

    /** Whether to force ETag checking regardless of policy. */
    private boolean forceEtagCheck = false;

    /** Shard key document for sharded collection operations. */
    private BsonDocument shardKey = null;

    /** Whether to exclude properties from the response. */
    private boolean noProps = false;

    /** Client session for multi-document transactions. */
    private ClientSessionImpl clientSession = null;

    /**
     * Set by {@link #startTxn()}. Read by the MongoDB service before the write, to decide whether
     * this request needs a session with a transaction on it.
     */
    private boolean txnRequested = false;

    /** The HAL (Hypertext Application Language) formatting mode. */
    private HAL_MODE halMode = HAL_MODE.FULL;

    /** Timestamp when request processing started. */
    private final long requestStartTime = System.currentTimeMillis();

    /** Path template match information for parameterized routes. */
    private final PathTemplateMatch pathTemplateMatch;

    /** JSON parsing mode for MongoDB extended JSON support. */
    private final JsonMode jsonMode;

    /** Whether to disable caching for this specific request. */
    final boolean noCache;

    /** Optional MongoDB resource operations helper. */
    private final Optional<RSOps> rsOps;

    /** Resolved MongoDB context (database, collection, permissions). Lazily initialized. */
    private ResolvedContext resolvedContext;

    /** Flag to track if resolved context has been calculated (for lazy initialization). */
    private boolean resolvedContextCalculated = false;

    /** Resolver instance for lazy calculation of context. Set by setter. */
    private MongoMountResolver resolver;

    protected MongoRequest(org.restheart.http.HttpExchange exchange, String whereUri, String whatUri) {
        super(exchange);

        this.whereUri = removeTrailingSlashes(whereUri == null
                ? null
                : whereUri.startsWith("/") ? whereUri
                : "/" + whereUri);

        this.whatUri = removeTrailingSlashes(whatUri == null ? null
                : whatUri.startsWith("/") || "*".equals(whatUri) ? whatUri
                : "/" + whatUri);

        if (UndertowHttpExchange.undertow(exchange).getAttachment(PathTemplateRouter.PATH_TEMPLATE_MATCH) != null) {
            this.pathTemplateMatch = UndertowHttpExchange.undertow(exchange).getAttachment(PathTemplateRouter.PATH_TEMPLATE_MATCH);

            // add the host variables
            var params = this.pathTemplateMatch.getParameters();
            var hostname = this.wrapped.getHostName();
            if (hostname != null) {
                params.put("host", hostname);
                final var parts = hostname.split("\\.");
                IntStream.range(0, parts.length)
                        .forEach(idx -> params.put("host[".concat(String.valueOf(idx)).concat("]"), parts[idx]));
            }
        } else {
            this.pathTemplateMatch = null;
        }

        this.mongoResourceUri = mongoUriFromRequestPath(exchange.path());

        // "/db/collection/document" --> { "", "mappedDbName", "collection", "document"
        // }
        this.pathTokens = this.mongoResourceUri.split(SLASH);

        this.type = selectRequestType(pathTokens);

        // etag
        var etagHvs = headers() == null ? null : headers().all(HttpHeaders.IF_MATCH);

        this.etag = etagHvs == null || etagHvs.getFirst() == null ? null : etagHvs.getFirst();

        this.forceEtagCheck = exchange.queryParameters().get(ETAG_CHECK_QPARAM_KEY) != null;

        this.cache = exchange.queryParameters().get(CACHE_QPARAM_KEY) != null;

        this.noProps = exchange.queryParameters().get(NO_PROPS_KEY) != null;

        var _jsonMode = exchange.queryParameters().containsKey(JSON_MODE_QPARAM_KEY)
                ? exchange.queryParameters().get(JSON_MODE_QPARAM_KEY).getFirst().toUpperCase()
                : null;

        if (_jsonMode != null) {
            JsonMode mode;

            try {
                mode = JsonMode.valueOf(_jsonMode.toUpperCase());
            } catch (IllegalArgumentException iae) {
                mode = null;
            }

            this.jsonMode = mode;
        } else {
            this.jsonMode = null;
        }

        this.noCache = exchange.queryParameters().get(NO_CACHE_QPARAM_KEY) != null;

        // writeMode
        var _writeMode = exchange.queryParameters().containsKey(WRITE_MODE_QPARAM_KEY)
                ? exchange.queryParameters().get(WRITE_MODE_QPARAM_KEY).getFirst().toUpperCase()
                : exchange.queryParameters().containsKey(WRITE_MODE_SHORT_QPARAM_KEY)
                ? exchange.queryParameters().get(WRITE_MODE_SHORT_QPARAM_KEY).getFirst().toUpperCase()
                : defaultWriteMode();

        WRITE_MODE mode;

        try {
            mode = WRITE_MODE.valueOf(_writeMode.toUpperCase());
        } catch (IllegalArgumentException iae) {
            mode = WRITE_MODE.valueOf(defaultWriteMode());
        }

        this.writeMode = mode;

        var anyRsSet = false;
        var _rsOps = new RSOps();

        // readConcern
        if (exchange.queryParameters().containsKey(READ_CONCERN_QPARAM_KEY)) {
            try {
                _rsOps = _rsOps.withReadConcern(exchange.queryParameters().get(READ_CONCERN_QPARAM_KEY).getFirst());
                anyRsSet = true;
            } catch (IllegalArgumentException iae) {
                // nothing to do
            }
        }

        // readPreference
        if (exchange.queryParameters().containsKey(READ_PREFERENCE_QPARAM_KEY)) {
            try {
                _rsOps = _rsOps
                        .withReadPreference(exchange.queryParameters().get(READ_PREFERENCE_QPARAM_KEY).getFirst());
                anyRsSet = true;
            } catch (IllegalArgumentException iae) {
                // nothing to do
            }
        }

        // writeConcern
        if (exchange.queryParameters().containsKey(WRITE_CONCERN_QPARAM_KEY)) {
            _rsOps = _rsOps.withWriteConcern(exchange.queryParameters().get(WRITE_CONCERN_QPARAM_KEY).getFirst());
            anyRsSet = true;
        }

        this.rsOps = anyRsSet ? Optional.of(_rsOps) : Optional.empty();
        LOGGER.trace("ReplicaSet connection options: {}", _rsOps);
    }

    private String defaultWriteMode() {
        if (isPost()) {
            return WRITE_MODE.INSERT.name();
        } else if (isPatch() || isPut()) {
            return WRITE_MODE.UPDATE.name();
        } else {
            return WRITE_MODE.UPSERT.name();
        }
    }

    /**
     * @param exchange the exchange of the request
     * @return the same as {@link #init(io.undertow.server.HttpServerExchange, String, String)}
     */
    public static MongoRequest init(final org.restheart.http.HttpExchange exchange, String whereUri, String whatUri) {
        return init(UndertowHttpExchange.undertow(exchange), whereUri, whatUri);
    }

    /**
     *
     * @param exchange
     *
     *                 the exchange request path (mapped resolvedTemplate) is
     *                 rewritten replacing the
     *                 whereUri with the whatUri
     *                 the special whatUri value * means any resource
     *
     *                 example 1
     *
     *                 whatUri=/db/mycollection whereUri=/
     *
     *                 then the requestPath / is rewritten as /db/mycollection
     *
     *                 example 2
     *
     *                 whatUri=*, whereUri=/data
     *
     *                 then the requestPath /data is rewritten as /
     *
     * @param whereUri the where URI
     * @param whatUri  the what URI idenitifying a MongoDB resource, as
     *                 /db/collection
     * @return the MongoRequest
     */
    public static MongoRequest init(HttpServerExchange exchange, String whereUri, String whatUri) {
        return new MongoRequest(UndertowHttpExchange.of(exchange), whereUri, whatUri);
    }

    /**
     * @param exchange the exchange of the request
     * @return the same as {@link #of(io.undertow.server.HttpServerExchange)}
     */
    public static MongoRequest of(final org.restheart.http.HttpExchange exchange) {
        return of(UndertowHttpExchange.undertow(exchange));
    }

    public static MongoRequest of(HttpServerExchange exchange) {
        return of(exchange, MongoRequest.class);
    }

    /**
     *
     * @param dbName
     * @return true if the dbName is a reserved resource
     */
    public static boolean isReservedDbName(String dbName) {
        return dbName == null
                ? false
                : dbName.isEmpty()
                || dbName.equalsIgnoreCase(ADMIN)
                || dbName.equalsIgnoreCase(CONFIG)
                || dbName.equalsIgnoreCase(LOCAL)
                || dbName.startsWith(SYSTEM);
    }

    /**
     *
     * @param collectionName
     * @return true if the collectionName is a reserved resource
     */
    public static boolean isReservedCollectionName(String collectionName) {
        return collectionName == null
                ? false
                : collectionName.isEmpty()
                || collectionName.startsWith(SYSTEM)
                || collectionName.endsWith(FS_CHUNKS_SUFFIX)
                || collectionName.equals(META_COLLNAME);
    }

    /**
     *
     * @param type
     * @param documentId
     * @return true if the documentIdRaw is a reserved resource
     */
    public static boolean isReservedDocumentId(TYPE type, BsonValue documentId) {
        if (documentId == null || !documentId.isString()) {
            return false;
        }

        var sdi = documentId.asString().getValue();

        if ((type == TYPE.COLLECTION_META && sdi.startsWith(COLL_META_DOCID_PREFIX))
                || (type == TYPE.DB_META && sdi.startsWith(DB_META_DOCID))
                || (type == TYPE.BULK_DOCUMENTS && RESOURCES_WILDCARD_KEY.equals(sdi))
                || (type == TYPE.COLLECTION_SIZE && _SIZE.equalsIgnoreCase(sdi))
                || (type == TYPE.INDEX && _INDEXES.equalsIgnoreCase(sdi))
                || (type == TYPE.COLLECTION_META && _META.equalsIgnoreCase(sdi))
                || (type == TYPE.INVALID && _AGGREGATIONS.equalsIgnoreCase(sdi))
                || (type == TYPE.INVALID && _STREAMS.equalsIgnoreCase(sdi))) {
            return false;
        } else {
            return DB_META_DOCID.equalsIgnoreCase(sdi) || sdi.startsWith(COLL_META_DOCID_PREFIX);
        }
    }

    /**
     *
     * @return type
     */
    public TYPE type() {
        return type;
    }

    private static volatile String schemaStore = _SCHEMAS;

    /**
     * Sets the name of the schema store, the collection holding the JSON schemas. Called once,
     * from the MongoDB service's {@code schema-store} configuration.
     *
     * @param name the collection name
     */
    public static void schemaStore(String name) {
        schemaStore = name;
    }

    /**
     * @return the name of the schema store, the collection holding the JSON schemas
     */
    public static String schemaStore() {
        return schemaStore;
    }

    static TYPE selectRequestType(String[] pathTokens) {
        TYPE type;

        if (pathTokens.length > 0 && pathTokens[pathTokens.length - 1].equalsIgnoreCase(_SIZE)) {
            if (pathTokens.length == 2) {
                type = TYPE.ROOT_SIZE;
            } else if (pathTokens.length == 3) {
                type = TYPE.DB_SIZE;
            } else if (pathTokens.length == 4 && pathTokens[2].endsWith(FS_FILES_SUFFIX)) {
                type = TYPE.FILES_BUCKET_SIZE;
            } else if (pathTokens.length == 4 && pathTokens[2].equalsIgnoreCase(schemaStore)) {
                type = TYPE.SCHEMA_STORE_SIZE;
            } else if (pathTokens.length == 4) {
                type = TYPE.COLLECTION_SIZE;
            } else {
                type = TYPE.INVALID;
            }
        } else if (pathTokens.length > 2 && pathTokens[pathTokens.length - 1].equalsIgnoreCase(_META)) {
            if (pathTokens.length == 3) {
                type = TYPE.DB_META;
            } else if (pathTokens.length == 4 && pathTokens[2].endsWith(FS_FILES_SUFFIX)) {
                type = TYPE.FILES_BUCKET_META;
            } else if (pathTokens.length == 4 && pathTokens[2].equalsIgnoreCase(schemaStore)) {
                type = TYPE.SCHEMA_STORE_META;
            } else if (pathTokens.length == 4) {
                type = TYPE.COLLECTION_META;
            } else {
                type = TYPE.INVALID;
            }
        } else if (pathTokens.length < 2) {
            type = TYPE.ROOT;
        } else if (pathTokens.length == 2 && pathTokens[pathTokens.length - 1].equalsIgnoreCase(_SESSIONS)) {
            type = TYPE.SESSIONS;
        } else if (pathTokens.length == 3 && pathTokens[pathTokens.length - 2].equalsIgnoreCase(_SESSIONS)) {
            type = TYPE.SESSION;
        } else if (pathTokens.length == 4 && pathTokens[pathTokens.length - 3].equalsIgnoreCase(_SESSIONS)
                && pathTokens[pathTokens.length - 1].equalsIgnoreCase(_TRANSACTIONS)) {
            type = TYPE.TRANSACTIONS;
        } else if (pathTokens.length == 5 && pathTokens[pathTokens.length - 4].equalsIgnoreCase(_SESSIONS)
                && pathTokens[pathTokens.length - 2].equalsIgnoreCase(_TRANSACTIONS)) {
            type = TYPE.TRANSACTION;
        } else if (pathTokens.length < 3) {
            type = TYPE.DB;
        } else if (pathTokens.length >= 3 && pathTokens[2].endsWith(FS_FILES_SUFFIX)) {
            if (pathTokens.length == 3) {
                type = TYPE.FILES_BUCKET;
            } else if (pathTokens.length == 4 && pathTokens[3].equalsIgnoreCase(_INDEXES)) {
                type = TYPE.COLLECTION_INDEXES;
            } else if (pathTokens.length == 4 && pathTokens[3].equals(RESOURCES_WILDCARD_KEY)) {
                type = TYPE.BULK_FILES;
            } else if (pathTokens.length == 4 && !pathTokens[3].equalsIgnoreCase(_INDEXES)
                    && !pathTokens[3].equals(RESOURCES_WILDCARD_KEY)) {
                type = TYPE.FILE;
            } else if (pathTokens.length > 4 && pathTokens[3].equalsIgnoreCase(_INDEXES)) {
                type = TYPE.INDEX;
            } else if (pathTokens.length > 4 && pathTokens[3].equalsIgnoreCase(_AGGREGATIONS)) {
                type = TYPE.AGGREGATION;
            } else if (pathTokens.length > 4 && !pathTokens[3].equalsIgnoreCase(_INDEXES)
                    && !pathTokens[4].equalsIgnoreCase(BINARY_CONTENT)) {
                type = TYPE.FILE;
            } else if (pathTokens.length == 5 && pathTokens[4].equalsIgnoreCase(BINARY_CONTENT)) {
                // URL: <host>/db/bucket.filePath/xxx/binary
                type = TYPE.FILE_BINARY;
            } else {
                type = TYPE.DOCUMENT;
            }
        } else if (pathTokens.length >= 3 && pathTokens[2].equalsIgnoreCase(schemaStore)) {
            if (pathTokens.length == 3) {
                type = TYPE.SCHEMA_STORE;
            } else if (pathTokens[3].equals(RESOURCES_WILDCARD_KEY)) {
                type = TYPE.BULK_DOCUMENTS;
            } else {
                type = TYPE.SCHEMA;
            }
        } else if (pathTokens.length < 4) {
            type = TYPE.COLLECTION;
        } else if (pathTokens.length == 4 && pathTokens[3].equalsIgnoreCase(_INDEXES)) {
            type = TYPE.COLLECTION_INDEXES;
        } else if (pathTokens.length == 4 && pathTokens[3].equals(RESOURCES_WILDCARD_KEY)) {
            type = TYPE.BULK_DOCUMENTS;
        } else if (pathTokens.length > 4 && pathTokens[3].equalsIgnoreCase(_INDEXES)) {
            type = TYPE.INDEX;
        } else if (pathTokens.length == 4 && pathTokens[3].equalsIgnoreCase(_AGGREGATIONS)) {
            type = TYPE.INVALID;
        } else if (pathTokens.length > 4 && pathTokens[3].equalsIgnoreCase(_AGGREGATIONS)) {
            type = TYPE.AGGREGATION;
        } else if (pathTokens.length == 4 && pathTokens[3].equalsIgnoreCase(_STREAMS)) {
            type = TYPE.INVALID;
        } else if (pathTokens.length > 4 && pathTokens[3].equalsIgnoreCase(_STREAMS)) {
            type = TYPE.CHANGE_STREAM;
        } else {
            type = TYPE.DOCUMENT;
        }

        return type;
    }

    /**
     * given a request path (eg. /some/mapped/coll) returns the mongo resource uri
     * (eg. /db/coll); request paths are mapped to mongodb resources by mongo-mounts
     * configuration properties. note that the mapped uri can make use of path
     * templates (/some/{path}/template/{*})
     *
     * @param path the request path
     * @return the mongo resource uri
     */
    private String mongoUriFromRequestPath(String path) {
        // don't unmap URIs starting with /_sessions
        if (path.startsWith("/".concat(_SESSIONS))) {
            return path;
        }

        if (this.pathTemplateMatch == null) {
            return mongoUriFromPathMatch(path);
        } else {
            return mongoUriFromPathTemplateMatch(path);
        }
    }

    private String mongoUriFromPathMatch(String requestPath) {
        var mongoUri = removeTrailingSlashes(requestPath);

        if (this.whatUri.equals("*")) {
            if (!this.whereUri.equals(SLASH)) {
                mongoUri = mongoUri.replaceFirst("^" + Pattern.quote(this.whereUri), "");
            }
        } else if (!this.whereUri.equals(SLASH)) {
            // whereUri can contain regex special chars such as *
            mongoUri = removeTrailingSlashes(mongoUri.replaceFirst("^" + Pattern.quote(this.whereUri), this.whatUri));
        } else {
            mongoUri = removeTrailingSlashes(removeTrailingSlashes(this.whatUri) + mongoUri);
        }

        return mongoUri.isEmpty() ? SLASH : mongoUri;
    }

    private String mongoUriFromPathTemplateMatch(String requestPath) {
        // requestPath=/api/a/b
        // what=*
        // where=/api/{*} -> /api/a/b
        // -> /a/b
        var mongoUri = removeTrailingSlashes(requestPath);

        final var _whatUri = resolveTemplate(this.whatUri);
        final var _whereUri = resolveTemplate(this.whereUri);

        if (_whatUri.equals("*")) {
            mongoUri = mongoUri.replaceFirst("^" + Pattern.quote(_whereUri), "");
        } else if (!_whereUri.equals(SLASH)) {
            mongoUri = removeTrailingSlashes(mongoUri.replaceFirst("^" + Pattern.quote(_whereUri), _whatUri));
        } else {
            mongoUri = removeTrailingSlashes(removeTrailingSlashes(_whatUri) + mongoUri);
        }

        return mongoUri.isEmpty() ? SLASH : removeTrailingSlashes(mongoUri);
    }

    /**
     * given a canonical uri (/db/coll) returns the mapped uri
     * (/some/mapping/uri) relative to this context. URLs are mapped to mongodb
     * resources via the mongo-mounts configuration properties
     *
     * @param mongoResourceUri
     * @return the mapped uri relative to this context.
     */
    public String requestPathFromMongoUri(String mongoResourceUri) {
        if (this.pathTemplateMatch == null) {
            return requestPathFromPathMatch(mongoResourceUri);
        } else {
            return requestPathFromPathTemplateMatch(mongoResourceUri);
        }
    }

    private String requestPathFromPathMatch(String mongoUri) {
        var requestPath = removeTrailingSlashes(mongoUri);

        if (whatUri.equals("*")) {
            if (!this.whereUri.equals(SLASH)) {
                return this.whereUri + mongoUri;
            }
        } else {
            requestPath = removeTrailingSlashes(
                    requestPath.replaceFirst("^" + Pattern.quote(this.whatUri), this.whereUri));
        }

        if (requestPath.isEmpty()) {
            requestPath = SLASH;
        } else {
            requestPath = requestPath.replaceAll("//", "/");
        }

        return requestPath;
    }

    private String requestPathFromPathTemplateMatch(String mongoUri) {
        var requestPath = removeTrailingSlashes(mongoUri);
        var resolvedWhere = resolveTemplate(this.whereUri);
        var resolvedWhat = resolveTemplate(this.whatUri);

        // now replace mappedUri with resolved path template
        if (resolvedWhat.equals("*")) {
            if (!this.whereUri.equals(SLASH)) {
                return resolvedWhere + mongoUri;
            }
        } else {
            requestPath = removeTrailingSlashes(
                    requestPath.replaceFirst("^" + Pattern.quote(resolvedWhat), resolvedWhere));
        }

        return requestPath.isEmpty() ? SLASH : requestPath;
    }

    /**
     * @return the resolved template with actual parameters
     */
    private String resolveTemplate(String template) {
        String resolvedTemplate = template;
        // replace params within whatUri
        // eg _whatUri: /{prefix}_db, _whereUri: /{prefix}/*
        for (var key : this.pathTemplateMatch.getParameters().keySet()) {
            resolvedTemplate = resolvedTemplate.replace("{".concat(key).concat("}"),
                    this.pathTemplateMatch.getParameters().get(key));
        }
        return removeTrailingSlashes(resolvedTemplate);
    }

    /**
     * check if the parent of the requested resource is accessible in this
     * request context
     *
     * for instance if /db/mycollection is mapped to /coll then:
     *
     * the db is accessible from the collection the root is not accessible from
     * the collection (since / is actually mapped to the db)
     *
     * @return true if parent of the requested resource is accessible
     */
    public boolean isParentAccessible() {
        return type() == TYPE.DB
                ? getExchange().getRequestPath().split(SLASH).length > 1
                : getExchange().getRequestPath().split(SLASH).length > 2;
    }

    /**
     *
     * @return DB Name
     */
    public String dbName() {
        return getPathTokenAt(1);
    }

    /**
     *
     * @return collection name
     */
    public String collectionName() {
        return getPathTokenAt(2);
    }

    /**
     *
     * @return document id
     */
    public String documentIdRaw() {
        String _docId = getPathTokenAt(3);

        if (_docId == null) {
            return null;
        }

        // Decode encoded slashes (%2F / %2f) in document ID
        // Do NOT use URI decoding here — the document ID is already decoded except for slashes
        _docId = _docId.replace("%2F", "/").replace("%2f", "/");

        return _docId;
    }

    /**
     *
     * @return index id
     */
    public String indexId() {
        return getPathTokenAt(4);
    }

    /**
     *
     * @return the txn id or null if request type is not SESSIONS, TRANSACTIONS
     *         or TRANSACTION
     */
    public String sid() {
        return isTxn() || isTxns() || isSessions() ? getPathTokenAt(2) : null;
    }

    /**
     *
     * @return the txn id or null if request type is not TRANSACTION
     */
    public Long txnId() {
        return isTxn() ? Long.valueOf(getPathTokenAt(4)) : null;
    }

    /**
     *
     * @return collection name
     */
    public String aggregationOperation() {
        return getPathTokenAt(4);
    }

    /**
     * @return change stream operation name
     */
    public String changeStreamOperation() {
        return getPathTokenAt(4);
    }

    /**
     *
     * @return URI
     * @throws URISyntaxException
     */
    public URI mongoUri() throws URISyntaxException {
        return new URI(Arrays.asList(pathTokens)
                .stream()
                .reduce(SLASH, (t1, t2) -> t1 + SLASH + t2));
    }

    /**
     *
     * @return isReservedResource
     */
    public boolean isReservedResource() {
        if (type() == TYPE.ROOT) {
            return false;
        }

        return isReservedDbName(dbName()) || isReservedCollectionName(collectionName())
                || isReservedDocumentId(type(), documentId());
    }

    /**
     * @return the whereUri
     */
    public String whereUri() {
        return whereUri;
    }

    /**
     * @return the whatUri
     */
    public String whatUri() {
        return whatUri;
    }

    /**
     * @return the page
     */
    public int page() {
        return page;
    }

    /**
     * @param page the page to set
     */
    public void page(int page) {
        this.page = page;
    }

    /**
     * @return the pagesize
     */
    public int pagesize() {
        return pagesize;
    }

    /**
     * @param pagesize the pagesize to set
     */
    public void pagesize(int pagesize) {
        this.pagesize = pagesize;
    }

    /**
     * @return the representationFormat
     */
    public REPRESENTATION_FORMAT representationFormat() {
        return representationFormat;
    }

    /**
     * sets representationFormat
     *
     * @param representationFormat
     */
    public void representationFormat(REPRESENTATION_FORMAT representationFormat) {
        this.representationFormat = representationFormat;
    }

    /**
     * @return the count
     */
    public boolean isCount() {
        return count
                || type() == TYPE.ROOT_SIZE
                || type() == TYPE.COLLECTION_SIZE
                || type() == TYPE.FILES_BUCKET_SIZE
                || type() == TYPE.SCHEMA_STORE_SIZE;
    }

    /**
     * @param count the count to set
     */
    public void count(boolean count) {
        this.count = count;
    }

    /**
     * @return true if the caller opted-in for an estimated count (count=estimated query param)
     *
     * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
     */
    public boolean isEstimatedCount() {
        return estimatedCount;
    }

    /**
     * @param estimatedCount whether to compute the count using estimatedDocumentCount when no filter is provided
     *
     * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
     */
    public void estimatedCount(boolean estimatedCount) {
        this.estimatedCount = estimatedCount;
    }

    /**
     * @return the filter
     */
    public Deque<String> filter() {
        return filter;
    }

    /**
     * @param filter the filter to set
     */
    public void filter(Deque<String> filter) {
        this.filter = filter;
    }

    /**
     * @return the hint
     */
    public Deque<String> hint() {
        return hint;
    }

    /**
     * @param hint the hint to set
     */
    public void hint(Deque<String> hint) {
        this.hint = hint;
    }

    /**
     *
     * @return the $and composed filter qparam values
     */
    public BsonDocument filtersDocument() throws JsonParseException {
        if (filter == null) {
            return new BsonDocument();
        }

        // parse can throw JsonParseException for an invalid filter parameter — the caller's
        // problem to report, so it is not caught here
        return BsonUtils.and(filter.stream().map(BsonDocument::parse).toList());
    }

    /**
     *
     * @return @throws JsonParseException
     */
    public BsonDocument sortByDocument() throws JsonParseException {
        if (sortBy == null) {
            return document().put("_id", -1).get();
        } else {
            var ret = document();

            sortBy.stream().map(String::trim).forEach((s) -> {
                // manage the case where sort_by is a json object
                try {
                    var _s = BsonDocument.parse(s);
                    ret.putAll(_s.asDocument());
                } catch (JsonParseException e) {
                    // if we cannot parse it as a document,
                    // assume it as a string property name unless it starts with "{"
                    if (s.startsWith("{")) {
                        throw new JsonParseException("Invalid sort parameter", e);
                    } else if (s.startsWith("-")) {
                        ret.put(s.substring(1), -1);
                    } else if (s.startsWith("+")) {
                        ret.put(s.substring(1), 1);
                    } else {
                        ret.put(s, 1);
                    }
                } catch (BsonInvalidOperationException biop) {
                    throw new JsonParseException("Invalid sort parameter", biop);
                }
            });

            return ret.get();
        }
    }

    /**
     * hints can be either an index document as {"key":1} or an index name
     * the compact format is allowed, eg. +key means {"key":1}
     * if the value is a string (not starting with + or -) than it is taken into account as an index name
     * @return an array of hints, either documents or strings (index names)
     */
    public BsonArray hintValue() {
        if (hint == null || hint.isEmpty()) {
            return null;
        } else {
            var ret = array();

            hint.stream().forEach(s -> {
                var _s = s.strip(); // the + sign is decoded into a space, in case remove it

                // manage the case where hint is a json object
                try {
                    ret.add(BsonDocument.parse(_s));
                } catch (JsonParseException e) {
                    // ret is just a string, i.e. an index name
                    if (_s.startsWith("-")) {
                        ret.add(document().put(_s.substring(1), -1));
                    } else if (_s.startsWith("+")) {
                        ret.add(document().put(_s.substring(1), 1));
                    } else {
                        ret.add(_s);
                    }
                }
            });

            return ret.get();
        }
    }

    /**
     *
     * @return @throws JsonParseException
     */
    public BsonDocument projectionDocument() throws JsonParseException {
        if (keys == null || keys.isEmpty()) {
            return null;
        } else {
            final var projection = new BsonDocument();
            // this can throw JsonParseException for invalid keys parameters
            keys.stream().forEach(f -> projection.putAll(BsonDocument.parse(f)));
            return projection;
        }
    }

    /**
     * @return the aggregationVars
     */
    public BsonDocument aggregationVars() {
        return aggregationVars;
    }

    /**
     * @param aggregationVars the aggregationVars to set
     */
    public void aggregationVars(BsonDocument aggregationVars) {
        this.aggregationVars = aggregationVars;
    }

    /**
     * @return the sortBy
     */
    public Deque<String> sortBy() {
        return sortBy;
    }

    /**
     * @param sortBy the sortBy to set
     */
    public void sortBy(Deque<String> sortBy) {
        this.sortBy = sortBy;
    }

    /**
     * @return the collectionProps
     */
    public BsonDocument collectionProps() {
        return collectionProps;
    }

    /**
     * @param collectionProps the collectionProps to set
     */
    public void collectionProps(BsonDocument collectionProps) {
        this.collectionProps = collectionProps;
    }

    /**
     * @return the dbProps
     */
    public BsonDocument dbProps() {
        return dbProps;
    }

    /**
     * @param dbProps the dbProps to set
     */
    public void dbProps(BsonDocument dbProps) {
        this.dbProps = dbProps;
    }

    /**
     *
     * Return the uri of the mongodb resource ass /db/coll or /db/coll/docid.
     *
     * @return the mongoResourceUri
     */
    public String mongoResourceUri() {
        return mongoResourceUri;
    }

    /**
     * if mongo-mounts specifies a path template (i.e. /{foo}/*) this returns
     * the request template parameters {@literal (/x/y => foo=x, *=y) }
     *
     * @return
     */
    public Map<String, String> pathTemplateParameters() {
        if (this.pathTemplateMatch == null) {
            return null;
        } else {
            return this.pathTemplateMatch.getParameters();
        }
    }

    /**
     *
     * @param index
     * @return pathTokens[index] if pathTokens.length > index, else null
     */
    private String getPathTokenAt(int index) {
        return pathTokens.length > index ? pathTokens[index] : null;
    }

    /**
     *
     * @return the cache
     */
    public boolean isCache() {
        return cache;
    }

    /**
     * @param cache true to use caching
     */
    public void cache(boolean cache) {
        this.cache = cache;
    }

    /**
     * @return the docIdType
     */
    public DOC_ID_TYPE docIdType() {
        return docIdType;
    }

    /**
     * @param docIdType the docIdType to set
     */
    public void docIdType(DOC_ID_TYPE docIdType) {
        this.docIdType = docIdType;
    }

    /**
     * @param documentId the documentId to set
     */
    public void documentId(BsonValue documentId) {
        this.documentId = documentId;
    }

    /**
     * @return the documentId
     */
    public BsonValue documentId() {
        if (isDbMeta()) {
            return new BsonString(DB_META_DOCID);
        } else if (isCollectionMeta()) {
            return new BsonString(COLL_META_DOCID_PREFIX.concat(getPathTokenAt(2)));
        } else {
            return documentId;
        }
    }

    /**
     * Declares that this request may need to be undone after it has been written, i.e. that a
     * {@code RESPONSE} interceptor may call {@link MongoResponse#rollback(com.mongodb.client.MongoClient)}.
     *
     * <p>Call it at request time, before the write: a transaction cannot be opened around a write
     * that already happened. The decision is therefore taken on what the request looks like rather
     * than on its outcome, and is necessarily conservative — a transaction is opened whenever an
     * undo <em>might</em> be needed, and most of them commit with nothing to undo.
     *
     * <p>Where the deployment supports transactions the write runs in one, and the undo is its
     * abort: nothing is ever written, no change stream event is emitted, and the undo cannot fail
     * halfway. Where it does not — no replica set — this is a no-op and {@code rollback()} falls
     * back to a compensating write, with the limits documented there.
     *
     * <p>Idempotent. The caller never commits: the transaction is committed for it once every
     * {@code RESPONSE} interceptor has run, unless one of them asked for the rollback.
     */
    public void startTxn() {
        this.txnRequested = true;
    }

    /**
     * @return true if an interceptor asked, with {@link #startTxn()}, to be able to undo this
     * request's write
     */
    public boolean isTxnRequested() {
        return this.txnRequested;
    }

    /**
     * @return the clientSession
     */
    public ClientSessionImpl clientSession() {
        return this.clientSession;
    }

    /**
     * @param clientSession the clientSession to set
     */
    public void clientSession(ClientSessionImpl clientSession) {
        this.clientSession = clientSession;
    }

    /**
     * @return the jsonMode as specified by jsonMode query parameter
     */
    public JsonMode jsonMode() {
        return jsonMode;
    }

    @Override
    public BsonValue parseContent(final RequestBody body) throws BadRequestException, IOException {
        // the MongoRequest content can have been already attached to the exchange
        // with MongoServiceAttachments.attachBsonContent()
        // for instance, by an Interceptor at interceptPoint=BEFORE_EXCHANGE_INIT
        var attacheBsonContent = MongoServiceAttachments.attachedBsonContent(wrapped);
        return attacheBsonContent == null
                ? MongoRequestContentInjector.inject(wrapped)
                : attacheBsonContent;
    }

    /**
     *
     * @return the fileInputStream in case of a file resouces the fileInputStream,
     *         null othewise
     * @throws org.restheart.exchange.BadRequestException
     * @throws java.io.IOException
     */
    public InputStream fileInputStream() throws BadRequestException, IOException {
        if (!isContentInjected()) {
            LOGGER.debug("fileInputStream() called but content has not been injected yet. Let's inject it.");
            MongoRequestContentInjector.inject(wrapped); // inject calls request.setFileInputStream(fileInputStream);
        }

        return fileInputStream;
    }

    /**
     * @param fileInputStream the fileInputStream to set
     */
    public void fileInputStream(InputStream fileInputStream) {
        this.fileInputStream = fileInputStream;
        contentInjected(true);
    }

    /**
     * @return keys
     */
    public Deque<String> keys() {
        return keys;
    }

    /**
     * @param keys keys to set
     */
    public void keys(Deque<String> keys) {
        this.keys = keys;
    }

    /**
     * @return the halMode
     */
    public HAL_MODE halMode() {
        return halMode;
    }

    /**
     *
     * @return
     */
    public boolean isFullHalMode() {
        return halMode == HAL_MODE.FULL || halMode == HAL_MODE.F;
    }

    /**
     * @param halMode the halMode to set
     */
    public void halMode(HAL_MODE halMode) {
        this.halMode = halMode;
    }

    /**
     * Seehttps://docs.mongodb.org/v3.2/reference/limits/#naming-restrictions
     *
     * @return
     */
    public boolean isDbNameInvalid() {
        return isDbNameInvalid(dbName());
    }

    /**
     *
     * @return
     */
    public long requestStartTime() {
        return requestStartTime;
    }

    /**
     * @param dbName
     *              See <a href="https://www.mongodb.com/docs/manual/reference/limits/#naming-restrictions">mongodb naming restrictions</a>
     * @return
     */
    public boolean isDbNameInvalid(String dbName) {
        return (dbName == null
                || dbName.contains(NUL)
                || dbName.contains(" ")
                || dbName.contains("/")
                || dbName.contains("\\")
                || dbName.contains(".")
                || dbName.contains("\"")
                || dbName.contains("$")
                || dbName.length() > 64
                || dbName.isEmpty());
    }

    /**
     * Seehttps://docs.mongodb.org/v3.2/reference/limits/#naming-restrictions
     *
     * @return
     */
    public boolean isDbNameInvalidOnWindows() {
        return isDbNameInvalidOnWindows(dbName());
    }

    /**
     * @param dbName
     *               See <a href="https://www.mongodb.com/docs/manual/reference/limits/#naming-restrictions">mongodb naming restrictions</a>
     * @return
     */
    public boolean isDbNameInvalidOnWindows(String dbName) {
        return (isDbNameInvalid()
                || dbName.contains("*")
                || dbName.contains("<")
                || dbName.contains(">")
                || dbName.contains(":")
                || dbName.contains(".")
                || dbName.contains("|")
                || dbName.contains("?"));
    }

    /**
     * See <a href="https://www.mongodb.com/docs/manual/reference/limits/#naming-restrictions">mongodb naming restrictions</a>
     *
     * @return
     */
    public boolean isCollectionNameInvalid() {
        return isCollectionNameInvalid(collectionName());
    }

    /**
     * @param collectionName
     *                       See <a href="https://www.mongodb.com/docs/manual/reference/limits/#naming-restrictions">mongodb naming restrictions</a>
     * @return
     */
    public boolean isCollectionNameInvalid(String collectionName) {
        // collection starting with system. will return FORBIDDEN
        return (collectionName == null || collectionName.contains(NUL) || collectionName.contains("$"));
    }

    /**
     *
     * @return
     */
    public String etag() {
        return etag;
    }

    /**
     * @return the shardKey
     */
    public BsonDocument shardKey() {
        return shardKey;
    }

    /**
     * @param shardKey the shardKey to set
     */
    public void shardKey(BsonDocument shardKey) {
        this.shardKey = shardKey;
    }

    /**
     * @return the noProps
     */
    public boolean isNoProps() {
        return noProps;
    }

    /**
     * @param noProps the noProps to set
     */
    public void noProps(boolean noProps) {
        this.noProps = noProps;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.AGGREGATION
     */
    public boolean isAggregation() {
        return type() == TYPE.AGGREGATION;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.BULK_DOCUMENTS
     */
    public boolean isBulkDocuments() {
        return type() == TYPE.BULK_DOCUMENTS;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.COLLECTION
     */
    public boolean isCollection() {
        return type() == TYPE.COLLECTION;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.COLLECTION_INDEXES
     */
    public boolean isCollectionIndexes() {
        return type() == TYPE.COLLECTION_INDEXES;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.DB
     */
    public boolean isDb() {
        return type() == TYPE.DB;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.DOCUMENT
     */
    public boolean isDocument() {
        return type() == TYPE.DOCUMENT;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.FILE
     */
    public boolean isFile() {
        return type() == TYPE.FILE;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.FILES_BUCKET
     */
    public boolean isFilesBucket() {
        return type() == TYPE.FILES_BUCKET;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.FILE_BINARY
     */
    public boolean isFileBinary() {
        return type() == TYPE.FILE_BINARY;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.INDEX
     */
    public boolean isIndex() {
        return type() == TYPE.INDEX;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.ROOT
     */
    public boolean isRoot() {
        return type() == TYPE.ROOT;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.SESSIONS
     */
    public boolean isSessions() {
        return type() == TYPE.SESSIONS;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.SESSION
     */
    public boolean isSession() {
        return type() == TYPE.SESSION;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.TRANSACTIONS
     */
    public boolean isTxns() {
        return type() == TYPE.TRANSACTIONS;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.TRANSACTION
     */
    public boolean isTxn() {
        return type() == TYPE.TRANSACTION;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.SCHEMA
     */
    public boolean isSchema() {
        return type() == TYPE.SCHEMA;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.SCHEMA_STORE
     */
    public boolean isSchemaStore() {
        return type() == TYPE.SCHEMA_STORE;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.ROOT_SIZE
     */
    public boolean isRootSize() {
        return type() == TYPE.ROOT_SIZE;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.DB_SIZE
     */
    public boolean isDbSize() {
        return type() == TYPE.DB_SIZE;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.DB_META
     */
    public boolean isDbMeta() {
        return type() == TYPE.DB_META;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.COLLECTION_SIZE
     */
    public boolean isCollectionSize() {
        return type() == TYPE.COLLECTION_SIZE;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.COLLECTION_META
     */
    public boolean isCollectionMeta() {
        return type() == TYPE.COLLECTION_META;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.FILES_BUCKET_SIZE
     */
    public boolean isFilesBucketSize() {
        return type() == TYPE.FILES_BUCKET_SIZE;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.FILES_BUCKET_META
     */
    public boolean isFilesBucketMeta() {
        return type() == TYPE.FILES_BUCKET_META;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.SCHEMA_STORE_SIZE
     */
    public boolean isSchemaStoreSize() {
        return type() == TYPE.SCHEMA_STORE_SIZE;
    }

    /**
     * helper method to check request resource type
     *
     * @return true if type is TYPE.SCHEMA_STORE_SIZE
     */
    public boolean isSchemaStoreMeta() {
        return type() == TYPE.SCHEMA_STORE_META;
    }

    /**
     * helper method to check if a request writes a document or a file or a
     * schema
     *
     * @return true if the request writes a document or a file or a schema
     */
    public boolean isWriteDocument() {
        return (((isPut() || isPatch())
                && (isFile() || isDocument() || isSchema()))
                || isPost()
                && (isCollection() || isFilesBucket() || isSchemaStore()));
    }

    /**
     * @return the isETagCheckRequired
     */
    public boolean isETagCheckRequired() {
        return etagCheckRequired;
    }

    /**
     * @param etagCheckRequired
     */
    public void etagCheckRequired(boolean etagCheckRequired) {
        this.etagCheckRequired = etagCheckRequired;
    }

    /**
     * @return the write mode
     */
    public WRITE_MODE writeMode() {
        return writeMode;
    }

    /**
     * @param writeMode the write mode to set
     */
    public void writeMode(WRITE_MODE writeMode) {
        this.writeMode = writeMode;
    }

    /**
     * @return the forceEtagCheck
     */
    public boolean isForceEtagCheck() {
        return forceEtagCheck;
    }

    /**
     * @return the noCache
     */
    public boolean isNoCache() {
        return noCache;
    }

    /**
     * ReplicaSet connection otpions
     *
     * @return the _rsOps
     */
    public Optional<RSOps> rsOps() {
        return rsOps;
    }

    /**
     * Gets the resolved MongoDB context for this request.
     * Lazily initializes the context on first access if resolver is available.
     * This is set during request processing by MongoService and contains
     * information about the target database, collection, and permissions.
     *
     * @return the resolved context, or null if not yet resolved or resolver not available
     */
    public ResolvedContext resolvedContext() {
        if (!resolvedContextCalculated && resolver != null) {
            synchronized (this) {
                if (!resolvedContextCalculated) {
                    this.resolvedContext = resolver.resolve(this);
                    this.resolvedContextCalculated = true;
                }
            }
        }
        return this.resolvedContext;
    }

    /**
     * Sets the resolver for lazy resolution of MongoDB context.
     * Called internally by MongoService during request initialization.
     * The context will be resolved on first call to resolvedContext().
     *
     * @param resolver the resolver instance
     */
    public void resolver(MongoMountResolver resolver) {
        this.resolver = resolver;
    }

    /**
     * Sets the resolved MongoDB context for this request directly.
     * Called internally if context is pre-calculated.
     *
     * @param context the resolved context
     */
    public void resolvedContext(ResolvedContext context) {
        this.resolvedContext = context;
        this.resolvedContextCalculated = true;
    }
}
