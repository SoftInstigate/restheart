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

    private static long finds() {
        var status = RHMongoClients.mclient().getDatabase("admin").runCommand(new Document("serverStatus", 1));
        var find = status.get("metrics", Document.class).get("commands", Document.class).get("find", Document.class);
        return find == null ? 0 : ((Number) find.get("total")).longValue();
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

        // what the other requests of a write cost in finds, as the read of the account: a request that writes nothing
        var before = finds();
        for (int i = 0; i < WRITES; i++) {
            assertEquals(200, Unirest.get(HTTP_HOST.toURI() + "/" + DB + "/" + COLL + "/_size").basicAuth("admin", "secret").asString().getStatus());
        }
        var findsOfARequest = finds() - before;

        before = finds();
        for (int i = 0; i < WRITES; i++) {
            assertEquals(200, put("there", "", "{\"a\": " + i + "}"));
        }
        var findsOfAReplacement = finds() - before;

        // with a read before each replacement they would be 20 more
        assertTrue(findsOfAReplacement - findsOfARequest < WRITES / 2,
                "finds during " + WRITES + " replacements: " + findsOfAReplacement + ", during as many requests that write nothing: " + findsOfARequest);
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
