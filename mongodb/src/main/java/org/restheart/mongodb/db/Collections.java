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
package org.restheart.mongodb.db;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import com.mongodb.client.model.CountOptions;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonObjectId;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.bson.json.JsonParseException;
import org.bson.types.ObjectId;
import static org.fusesource.jansi.Ansi.Color.YELLOW;
import static org.fusesource.jansi.Ansi.ansi;
import static org.restheart.exchange.ExchangeKeys.COLL_META_DOCID_PREFIX;
import static org.restheart.exchange.ExchangeKeys.META_COLLNAME;
import org.restheart.exchange.ExchangeKeys.METHOD;
import org.restheart.exchange.ExchangeKeys.WRITE_MODE;
import org.restheart.mongodb.MongoServiceConfiguration;
import static org.restheart.mongodb.MongoServiceConfigurationKeys.DEFAULT_CURSOR_BATCH_SIZE;
import org.restheart.mongodb.RHMongoClients;
import org.restheart.mongodb.RSOps;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mongodb.MongoCommandException;
import com.mongodb.client.ClientSession;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.internal.MongoBatchCursorAdapter;
import static com.mongodb.client.model.Filters.eq;

/**
 * The Data Access Object for the mongodb Collection resource. NOTE: this class
 * is package-private and only meant to be used as a delagate within the DbsDAO
 * class.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
class Collections {

    private static final int GET_COLLECTION_CACHE_BATCH_SIZE = MongoServiceConfiguration.get() != null
            ? MongoServiceConfiguration.get().getGetCollectionCacheDocs()
            : DEFAULT_CURSOR_BATCH_SIZE;

    private static final Logger LOGGER = LoggerFactory.getLogger(Collections.class);
    private static final BsonDocument FIELDS_TO_RETURN;

    static {
        FIELDS_TO_RETURN = new BsonDocument();
        FIELDS_TO_RETURN.put("_id", new BsonInt32(1));
        FIELDS_TO_RETURN.put("_etag", new BsonInt32(1));
    }

    private final MongoClient client;

    private Collections() {
        this.client = RHMongoClients.mclient();
    }

    private static final Collections INSTANCE = new Collections();

    public static Collections get() {
        return INSTANCE;
    }

    /**
     * Returns the MongoCollection object for the collection in db dbName.
     *
     * @param rsOps the ReplicaSet connection options
     * @param dbName the name of the db
     * @param collName the collection name
     *
     * @return the MongoCollection for the collection in db dbName
     */
    MongoCollection<BsonDocument> collection(final Optional<RSOps> rsOps, final String dbName, final String collName) {
        return db(rsOps, dbName).getCollection(collName).withDocumentClass(BsonDocument.class);
    }

    /**
     * Returns the number of documents in the given collection (taking into
     * account the filters in case).
     *
     * @param cs the ClientSession
     * @param collName the collection name
     * @param filters the filters to apply. it is a Deque collection of mongodb
     * query conditions.
     * @return the number of documents in the given collection (taking into
     * account the filters in case)
     */
    public long getCollectionSize(final Optional<ClientSession> cs, final Optional<RSOps> rsOps, final String dbName, String collName, final BsonDocument filters) {
        return getCollectionSize(cs, rsOps, dbName, collName, filters, false);
    }

    /**
     * Returns the number of documents in the given collection.
     * When {@code estimate} is true and no filter is provided, uses
     * {@code estimatedDocumentCount()} (metadata-based, O(1)) instead of
     * {@code countDocuments()}. Falls back to exact count when a filter is present.
     *
     * @param cs the ClientSession
     * @param rsOps the ReplicaSet connection options
     * @param dbName the database name
     * @param collName the collection name
     * @param filters the filters to apply
     * @param estimate if true and filters are empty, return an estimated count from collection metadata
     * @return the number of documents in the given collection
     *
     * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
     */
    public long getCollectionSize(final Optional<ClientSession> cs, final Optional<RSOps> rsOps, final String dbName, String collName, final BsonDocument filters, final boolean estimate) {
        return getCollectionSize(cs, collection(rsOps, dbName, collName), filters, estimate);
    }

    /**
     * Returns the number of documents in the given collection (taking into
     * account the filters in case).
     *
     * @param cs the ClientSession
     * @param coll the MongoCollection
     * @param filters the filters to apply. it is a Deque collection of mongodb
     * query conditions.
     * @return the number of documents in the given collection (taking into
     * account the filters in case)
     */
    long getCollectionSize(final Optional<ClientSession> cs, final MongoCollection<BsonDocument> coll, final BsonDocument filters) {
        return getCollectionSize(cs, coll, filters, false);
    }

    /**
     * Returns the number of documents in the given collection.
     * When {@code estimate} is true and no filter is provided, uses
     * {@code estimatedDocumentCount()} (metadata-based, O(1)) — note this
     * does not honor a client session. With a non-empty filter, falls back
     * to {@code countDocuments()} since estimatedDocumentCount cannot be filtered.
     *
     * @param cs the ClientSession
     * @param coll the MongoCollection
     * @param filters the filters to apply
     * @param estimate if true and filters are empty, return an estimated count from collection metadata
     * @return the number of documents in the given collection
     *
     * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
     */
    long getCollectionSize(final Optional<ClientSession> cs, final MongoCollection<BsonDocument> coll, final BsonDocument filters, final boolean estimate) {
        if (estimate && (filters == null || filters.isEmpty())) {
            return coll.estimatedDocumentCount();
        }
        // the same bound a find has (restheart#783): a count with a filter no index serves scans
        // the collection like a find does
        var options = new CountOptions().maxTime(MongoServiceConfiguration.get().getQueryTimeLimit(), TimeUnit.MILLISECONDS);
        return cs.isPresent() ? coll.countDocuments(cs.get(), filters, options) : coll.countDocuments(filters, options);
    }

    /**
     *
     * @param rsOps the ReplicaSet connection options
     * @param dbName the name of the db
     * @return the MongoDatabase
     */
    private MongoDatabase db(Optional<RSOps> rsOps, String dbName) {
        return rsOps.isPresent() ? rsOps.get().apply(client.getDatabase(dbName)) : client.getDatabase(dbName);
    }

    /**
     * Returs the FindIterable<BsonDocument> of the collection applying sorting,
     * filtering and projection.
     *
     * @param cs the ClientSession
     * @param coll the MongoCollection
     * @param sortBy the sort expression to use for sorting (prepend field name
     * with - for descending sorting)
     * @param filters the filters to apply.
     * @param keys the keys to return (projection)
     * @return
     * @throws JsonParseException
     */
    <T extends BsonDocument> FindIterable<T> findIterable(
            final Optional<ClientSession> cs,
            final MongoCollection<T> coll,
            final BsonDocument sortBy,
            final BsonDocument filters,
            final BsonArray hints,
            final BsonDocument keys,
            final int batchSize) throws JsonParseException {
        var ret = cs.isPresent()
                ? coll.find(cs.get(), filters)
                : coll.find(filters);

        var find = ret.projection(keys)
                .sort(sortBy)
                .batchSize(batchSize)
                .maxTime(MongoServiceConfiguration.get().getQueryTimeLimit(), TimeUnit.MILLISECONDS);

        if (hints != null) {
            for (var hint : hints) {
                find = switch(hint) {
                    case BsonString hintStr -> find.hintString(hintStr.getValue());
                    case BsonDocument hintDoc -> find.hint(hintDoc);
                    default -> find;
                };
            }
        }

        return find;
    }

    /**
     *
     * @param cs the client session
     * @param rsOps the ReplicaSet connection options
     * @param dbName the database name
     * @param collName the collection name
     * @param page
     * @param pagesize
     * @param sortBy
     * @param hints
     * @param keys
     * @param useCache
     * @return the documents in the collection as a BsonArray
     */
    BsonArray getCollectionData(
            final Optional<ClientSession> cs,
            final Optional<RSOps> rsOps,
            final String dbName,
            final String collName,
            final int page,
            final int pagesize,
            final BsonDocument sortBy,
            final BsonDocument filters,
            final BsonArray hints,
            final BsonDocument keys,
            final boolean useCache)
            throws JsonParseException {
        var coll = collection(rsOps, dbName, collName);
        var ret = new BsonArray();

        if (!useCache) {
            return getCollectionDataFromDb(cs, coll, rsOps, dbName, collName, page, pagesize, sortBy, filters, hints, keys, useCache);
        } else {
            var from = pagesize * (page - 1);
            var to = from + pagesize;

            var match = GetCollectionCache.getInstance().find(new GetCollectionCacheKey(cs, coll, sortBy, filters, keys, hints, from, to, 0, false));

            if (match == null) {
                return getCollectionDataFromDb(cs, coll, rsOps, dbName, collName, page, pagesize, sortBy, filters, hints, keys, useCache);
            } else {

                var maxToIndex = match.getKey().to() - match.getKey().from();
                var fromIndex = from - match.getKey().from();

                if (fromIndex >= maxToIndex) {
                    return ret;
                } else {
                    var toIndex = Math.min(fromIndex + pagesize, maxToIndex);
                    ret.addAll(match.getValue().subList(fromIndex, toIndex));
                    return ret;
                }
            }
        }
    }

    /**
     * The documents of the current batch of a cursor that it has not handed out yet. The driver keeps the
     * batch in a list and sets to null the place of each document it hands out.
     *
     * @param cursor the cursor
     * @return the documents still in the batch, empty if the batch was handed out to the end; null if the
     * batch cannot be read, because the driver has changed
     */
    @SuppressWarnings("unchecked")
    private List<BsonDocument> cursorDocs(MongoCursor<?> cursor) {
        try {
            var _batchCursor = MongoBatchCursorAdapter.class.getDeclaredField("curBatch");
            _batchCursor.setAccessible(true);
            var curBatch = (List<BsonDocument>) _batchCursor.get(cursor);

            // a copy: the driver goes on changing its list
            return curBatch == null
                    ? new ArrayList<>()
                    : curBatch.stream().filter(Objects::nonNull).collect(Collectors.toCollection(ArrayList::new));
        } catch (NoSuchFieldException | IllegalAccessException | ClassCastException | IllegalArgumentException ex) {
            LOGGER.warn("cannot access field Cursor.curBatch ", ex);
            return null;
        }
    }

    private static volatile org.bson.codecs.configuration.CodecRegistry bytesRegistry;

    /** @return the collection, read with its documents left in bytes */
    private static MongoCollection<org.restheart.utils.LazyBsonDocument> asBytes(final MongoCollection<BsonDocument> coll) {
        var registry = bytesRegistry;
        if (registry == null) {
            registry = org.bson.codecs.configuration.CodecRegistries.fromRegistries(
                    org.bson.codecs.configuration.CodecRegistries.fromCodecs(new org.restheart.utils.LazyBsonDocument.LazyCodec()),
                    coll.getCodecRegistry());
            bytesRegistry = registry;
        }
        return coll.withDocumentClass(org.restheart.utils.LazyBsonDocument.class).withCodecRegistry(registry);
    }

    private BsonArray getCollectionDataFromDb(final Optional<ClientSession> cs,
                                              final MongoCollection<BsonDocument> coll,
                                              final Optional<RSOps> rsOps,
                                              final String dbName,
                                              final String collName,
                                              final int page,
                                              final int pagesize,
                                              final BsonDocument sortBy,
                                              final BsonDocument filters,
                                              final BsonArray hints,
                                              final BsonDocument keys,
                                              final boolean useCache) {
        var ret = new BsonArray();
        int from = pagesize * (page - 1);

        var batchSize = useCache ? GET_COLLECTION_CACHE_BATCH_SIZE : pagesize;

        // The documents of a page that is not cached are kept as the bytes MongoDB sent: most of them are only
        // written to the response, and the map of each is built only if someone looks inside it.
        final MongoCollection<? extends BsonDocument> source = useCache ? coll : asBytes(coll);

        var find = findIterable(cs, source, sortBy, filters, hints, keys, batchSize).skip(from);

        if (!useCache && pagesize > 0) {
            // Without the limit MongoDB keeps the cursor open when the page is full, and closing it takes a
            // second command, killCursors, at each request. For MongoDB a limit of 0 is no limit.
            find = find.limit(pagesize);
        }

        try (var cursor = find.cursor()) {
            int added = 0;
            while (added < pagesize) {
                var next = cursor.tryNext();
                if (next == null) {
                    break;
                } else {
                    ret.add(next);
                    added++;
                }
            }

            // cache the page and the documents that MongoDB sent with it
            if (useCache) {
                var remaining = cursorDocs(cursor);

                if (remaining == null) {
                    LOGGER.debug("cannot cache data, the documents of the cursor cannot be read");
                } else {
                    // The entry starts at the first document of the page: the page, that the cursor has
                    // already handed out, then the documents of the batch that follow it.
                    var docs = new ArrayList<BsonDocument>(ret.size() + remaining.size());
                    ret.forEach(doc -> docs.add(doc.asDocument()));
                    docs.addAll(remaining);

                    // with no cursor left on the server, these are all the documents from the page on
                    var exhausted = cursor.getServerCursor() == null;
                    var newkey = new GetCollectionCacheKey(cs, coll, sortBy, filters, keys, hints, from, from + docs.size(), System.nanoTime(), exhausted);
                    LOGGER.debug("{} entry in collection cache: {}", ansi().fg(YELLOW).bold().a("new").reset().toString(), newkey);
                    GetCollectionCache.getInstance().put(newkey, docs);
                }
            }
        }

        return ret;
    }

    /**
     * Returns the collection properties document.
     *
     * @param cs the client session
     * @param rsOps the ReplicaSet connection options
     * @param dbName the database name
     * @param collName the collection name
     * @return the collection properties document
     */
    public BsonDocument getCollectionProps(final Optional<ClientSession> cs,
                                           final Optional<RSOps> rsOps,
                                           final String dbName,
                                           final String collName) {
        var propsColl = collection(rsOps, dbName, META_COLLNAME);

        var query = new BsonDocument("_id", new BsonString("_properties.".concat(collName)));

        var props = cs.isPresent()
                ? propsColl.find(cs.get(), query).limit(1).first()
                : propsColl.find(query).limit(1).first();

        if (props != null) {
            props.append("_id", new BsonString(collName));
        } else if (doesCollectionExist(cs, rsOps, dbName, collName)) {
            return new BsonDocument("_id", new BsonString(collName));
        }

        return props;
    }

    /**
     * Returns true if the collection exists
     *
     * @param cs the client session
     * @param rsOps the ReplicaSet connection options
     * @param dbName the database name
     * @param collName the collection name
     * @return true if the collection exists
     */
    public boolean doesCollectionExist(final Optional<ClientSession> cs,
                                       final Optional<RSOps> rsOps,
                                       final String dbName,
                                       final String collName) {
        var db = db(rsOps, dbName);
        var dbCollections = cs.isPresent()
                ? db.listCollectionNames(cs.get())
                : db.listCollectionNames();

        return StreamSupport.stream(dbCollections.spliterator(), false).anyMatch(dbCollection -> collName.equals(dbCollection));
    }

    /**
     * Upsert the collection properties.
     *
     * @param cs the client session
     * @param rsOps the ReplicaSet connection options
     * @param dbName the database name
     * @param collName the collection name
     * @param method the request method
     * @param updating true if updating existing document
     * @param properties the new collection properties
     * @param requestEtag the entity tag. must match to allow actual write if checkEtag is true (otherwise http error code is returned)
     * @param checkEtag true if etag must be checked
     * @return the HttpStatus code to set in the http response
     */
    OperationResult upsertCollection(
            final Optional<ClientSession> cs,
            final Optional<RSOps> rsOps,
            final String dbName,
            final String collName,
            final METHOD method,
            final boolean updating,
            final BsonDocument properties,
            final String requestEtag,
            final boolean checkEtag) {
        var db = db(rsOps, dbName);
        var _updating = updating;

        if (METHOD.PATCH.equals(method) && !updating) {
            return new OperationResult(HttpStatus.SC_NOT_FOUND);
        }

        if (!updating) {
            try {
                if (cs.isPresent()) {
                    db.createCollection(cs.get(), collName);
                } else {
                    db.createCollection(collName);
                }
            } catch (MongoCommandException ex) {
                // error 48 is NamespaceExists
                // this can happen when a request A creates a collection
                // and a concurrent request B checks if it exists before A
                // completes (updating = false) and try to create it after A
                // actually created it.
                // see https://github.com/SoftInstigate/restheart/issues/297
                if (ex.getErrorCode() != 48) {
                    throw ex;
                } else {
                    _updating = true;
                }
            }
        }

        var newEtag = new ObjectId();

        final var content = DbUtils.validContent(properties);

        content.put("_etag", new BsonObjectId(newEtag));
        content.remove("_id"); // make sure we don't change this field

        var mcoll = collection(rsOps, dbName, META_COLLNAME);

        if (checkEtag && _updating) {
            var query = eq("_id", COLL_META_DOCID_PREFIX.concat(collName));

            var oldProperties = cs.isPresent()
                    ? mcoll.find(cs.get(), query).projection(FIELDS_TO_RETURN).first()
                    : mcoll.find(query).projection(FIELDS_TO_RETURN).first();

            if (oldProperties != null) {
                var oldEtag = oldProperties.get("_etag");

                if (oldEtag != null && requestEtag == null) {
                    return new OperationResult(HttpStatus.SC_CONFLICT, oldEtag);
                }

                BsonValue _requestEtag;

                if (ObjectId.isValid(requestEtag)) {
                    _requestEtag = new BsonObjectId(new ObjectId(requestEtag));
                } else {
                    // restheart generates ObjectId etags, but here we support
                    // strings as well
                    _requestEtag = new BsonString(requestEtag);
                }

                if (Objects.equals(_requestEtag, oldEtag)) {
                    return doCollPropsUpdate(cs, method, _updating, collName, mcoll, content, newEtag);
                } else {
                    return new OperationResult(HttpStatus.SC_PRECONDITION_FAILED, oldEtag);
                }
            } else {
                // this is the case when the coll does not have properties
                // e.g. it has not been created by restheart
                return doCollPropsUpdate(cs, method, _updating, collName, mcoll, content, newEtag);
            }
        } else {
            return doCollPropsUpdate(cs, method, _updating, collName, mcoll, content, newEtag);
        }
    }

    private OperationResult doCollPropsUpdate(
            final Optional<ClientSession> cs,
            final METHOD method,
            final boolean updating,
            final String collName,
            final MongoCollection<BsonDocument> mcoll,
            final BsonDocument dcontent,
            final ObjectId newEtag) {
        return switch(method) {
            case PATCH -> {
                var ret = DbUtils.writeDocument(
                        cs,
                        METHOD.PATCH,
                        WRITE_MODE.UPSERT,
                        mcoll,
                        Optional.of(new BsonString("_properties.".concat(collName))),
                        Optional.empty(),
                        Optional.empty(),
                        dcontent);

                yield new OperationResult(ret.httpCode() > 0 ? ret.httpCode() : HttpStatus.SC_OK, newEtag);
            }

            case PUT -> {
                var ret = DbUtils.writeDocument(
                        cs,
                        METHOD.PUT,
                        WRITE_MODE.UPSERT,
                        mcoll,
                        Optional.of(new BsonString("_properties.".concat(collName))),
                        Optional.empty(),
                        Optional.empty(),
                        dcontent);
                yield new OperationResult(ret.httpCode() > 0 ? ret.httpCode() : updating ? HttpStatus.SC_OK : HttpStatus.SC_CREATED, newEtag, ret.oldData(), ret.newData());
            }

            default -> throw new UnsupportedOperationException("unsupported method: " + method);
        };
    }

    /**
     * Deletes a collection.
     *
     * @param cs the client session
     * @param rsOps the ReplicaSet connection options
     * @param dbName the database name
     * @param collName the collection name
     * @param requestEtag the entity tag. must match to allow actual write
     * (otherwise http error code is returned)
     * @return the HttpStatus code to set in the http response
     */
    OperationResult deleteCollection(
            final Optional<ClientSession> cs,
            final Optional<RSOps> rsOps,
            final String dbName,
            final String collName,
            final BsonObjectId requestEtag,
            final boolean checkEtag) {
        var mcoll = collection(rsOps, dbName, META_COLLNAME);

        var query = eq("_id", COLL_META_DOCID_PREFIX.concat(collName));

        var properties = cs.isPresent()
                ? mcoll.find(cs.get(), query).projection(FIELDS_TO_RETURN).first()
                : mcoll.find(query).projection(FIELDS_TO_RETURN).first();

        if (checkEtag) {
            if (properties != null) {
                var oldEtag = properties.get("_etag");

                if (oldEtag != null) {
                    if (requestEtag == null) {
                        return new OperationResult(HttpStatus.SC_CONFLICT, oldEtag, properties, properties);
                    } else if (!requestEtag.equals(oldEtag)) {
                        return new OperationResult(HttpStatus.SC_PRECONDITION_FAILED, oldEtag, properties, properties);
                    }
                }
            }
        }

        var collToDelete = collection(rsOps, dbName, collName);

        if (cs.isPresent()) {
            collToDelete.drop(cs.get());
            mcoll.deleteOne(cs.get(), query);
        } else {
            collToDelete.drop();
            mcoll.deleteOne(query);
        }

        return new OperationResult(HttpStatus.SC_NO_CONTENT, null, properties, null);
    }
}
