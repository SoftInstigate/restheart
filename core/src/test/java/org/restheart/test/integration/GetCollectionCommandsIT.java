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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;

import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.restheart.mongodb.RHMongoClients;

import kong.unirest.Unirest;

/**
 * The commands that the read of a page of a collection sends to MongoDB: one find, and no killCursors
 * to close a cursor that MongoDB was left to keep open.
 */
public class GetCollectionCommandsIT extends AbstactIT {
    private static final String DB = "test-get-collection-commands";
    private static final String COLL = "coll";
    private static final int READS = 20;

    @BeforeAll
    public static void insertDocuments() {
        var coll = RHMongoClients.mclient().getDatabase(DB).getCollection(COLL, BsonDocument.class);
        coll.drop();
        var docs = new ArrayList<BsonDocument>();
        for (int i = 0; i < 30; i++) {
            docs.add(new BsonDocument("_id", new BsonInt32(i)));
        }
        coll.insertMany(docs);
    }

    @AfterAll
    public static void dropDatabase() {
        RHMongoClients.mclient().getDatabase(DB).drop();
    }

    private static long killCursors() {
        var status = RHMongoClients.mclient().getDatabase("admin").runCommand(new Document("serverStatus", 1));
        var commands = status.get("metrics", Document.class).get("commands", Document.class);
        var killCursors = commands.get("killCursors", Document.class);
        return killCursors == null ? 0 : ((Number) killCursors.get("total")).longValue();
    }

    private static String page(final String query) {
        return HTTP_HOST.toURI() + "/" + DB + "/" + COLL + "?" + query;
    }

    @Test
    public void theReadOfAFullPage_doesNotLeaveACursorToClose() {
        // warm up: the first request reads the properties of the database and of the collection
        assertEquals(200, Unirest.get(page("pagesize=10")).basicAuth("admin", "secret").asString().getStatus());

        var before = killCursors();
        for (int i = 0; i < READS; i++) {
            // 10 documents of 30, then all the 30: both pages are full
            var response = Unirest.get(page(i % 2 == 0 ? "pagesize=10&page=2" : "pagesize=30")).basicAuth("admin", "secret").asString();
            assertEquals(200, response.getStatus());
        }
        var sent = killCursors() - before;

        // other tests may close cursors of their own meanwhile: with a killCursors for each read they would be 20 or more
        assertTrue(sent < READS / 2, "killCursors sent during " + READS + " reads of a full page: " + sent);
    }
}
