/*-
 * ========================LICENSE_START=================================
 * restheart-core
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
package org.restheart.test.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonInt64;
import org.bson.BsonString;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.restheart.mongodb.RHMongoClients;

import com.mongodb.client.MongoCollection;

import kong.unirest.Unirest;

/**
 * The replacement of a document, PUT, sends one command to MongoDB: the document is not read before it is
 * replaced. What is stored and what the client gets do not change.
 */
public class WriteDocumentCommandsIT extends AbstactIT {
    private static final String DB = "test-write-document-commands";
    private static final String COLL = "coll";
    private static final int WRITES = 20;
    private static MongoCollection<BsonDocument> coll;

    @BeforeAll
    public static void collection() {
        coll = RHMongoClients.mclient().getDatabase(DB).getCollection(COLL, BsonDocument.class);
    }

    private static void createDocuments() {
        coll.drop();
        coll.insertOne(new BsonDocument("_id", new BsonString("there")).append("a", new BsonInt32(0)));
        // an _id that is a long: a request for /7 finds it
        coll.insertOne(new BsonDocument("_id", new BsonInt64(7)).append("a", new BsonInt32(0)));
    }

    @AfterAll
    public static void dropDatabase() {
        RHMongoClients.mclient().getDatabase(DB).drop();
    }

    /** @return the queries MongoDB has run on each collection, by namespace */
    private static java.util.Map<String, Long> queries() {
        var totals = RHMongoClients.mclient().getDatabase("admin").runCommand(new Document("top", 1)).get("totals", Document.class);
        var ret = new java.util.TreeMap<String, Long>();
        totals.forEach((namespace, counters) -> {
            if (counters instanceof Document d && d.get("queries") instanceof Document q) {
                ret.put(namespace, ((Number) q.get("count")).longValue());
            }
        });
        return ret;
    }

    /** @return the finds on the collection of the test */
    private static long finds() {
        return queries().getOrDefault(DB + "." + COLL, 0L);
    }

    private static String document(final String id) {
        return HTTP_HOST.toURI() + "/" + DB + "/" + COLL + "/" + id;
    }

    private static int put(final String id, final String query, final String body) {
        return Unirest.put(document(id) + query).basicAuth("admin", "secret").header("Content-Type", "application/json").body(body).asString().getStatus();
    }

    @Test
    public void aReplacedDocument_isNotReadFirst() {
        createDocuments();
        assertEquals(200, put("there", "", "{\"a\": 1}"));

        var all = queries();
        var before = finds();
        for (int i = 0; i < WRITES; i++) {
            assertEquals(200, put("there", "", "{\"a\": " + i + "}"));
        }
        var findsOfTheReplacements = finds() - before;

        var elsewhere = new StringBuilder();
        queries().forEach((namespace, count) -> {
            var delta = count - all.getOrDefault(namespace, 0L);
            if (delta > 0) {
                elsewhere.append(' ').append(namespace).append('=').append(delta);
            }
        });

        // with a read before each replacement they would be 20
        assertTrue(findsOfTheReplacements < WRITES / 2,
                "finds on the collection during " + WRITES + " replacements: " + findsOfTheReplacements + "; by collection:" + elsewhere);
        System.out.println("queries during " + WRITES + " replacements, by collection:" + elsewhere);
    }

    @Test
    public void whatIsStoredAndTheStatusAreTheSame() {
        createDocuments();
        // replaced: 200, the fields that are not in the request are gone
        assertEquals(200, put("there", "", "{\"b\": \"x\"}"));
        var stored = coll.find(new BsonDocument("_id", new BsonString("there"))).first();
        assertEquals(new BsonString("x"), stored.get("b"));
        assertNull(stored.get("a"));
        assertTrue(stored.containsKey("_etag"));
        assertEquals("_id", stored.getFirstKey());

        // not there, write mode update, the default of PUT: 404 and nothing is created
        assertEquals(404, put("missing", "", "{\"b\": 1}"));
        assertNull(coll.find(new BsonDocument("_id", new BsonString("missing"))).first());

        // not there, upsert: created, then replaced
        assertEquals(201, put("new", "?wm=upsert", "{\"b\": 1}"));
        assertEquals(new BsonInt32(1), coll.find(new BsonDocument("_id", new BsonString("new"))).first().get("b"));
        assertEquals(200, put("new", "?wm=upsert", "{\"b\": 2}"));
        assertEquals(new BsonInt32(2), coll.find(new BsonDocument("_id", new BsonString("new"))).first().get("b"));

        // a document whose _id is a number, found by a request for /7
        assertEquals(200, put("7", "?id_type=number", "{\"b\": 3}"));
        assertEquals(1, coll.countDocuments(new BsonDocument("_id", new BsonInt64(7))));
        assertEquals(new BsonInt32(3), coll.find(new BsonDocument("_id", new BsonInt64(7))).first().get("b"));

        // a wrong ETag: 412 and the document is as it was
        var status = Unirest.put(document("there")).basicAuth("admin", "secret").header("Content-Type", "application/json")
                .header("If-Match", "000000000000000000000000").body("{\"b\": \"changed\"}").asString().getStatus();
        assertEquals(412, status);
        assertEquals(new BsonString("x"), coll.find(new BsonDocument("_id", new BsonString("there"))).first().get("b"));
    }
}
