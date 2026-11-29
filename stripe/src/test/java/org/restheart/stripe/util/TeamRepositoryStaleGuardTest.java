package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;

import org.bson.BsonDateTime;
import org.bson.BsonDocument;
import org.bson.BsonObjectId;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

import com.mongodb.MongoClientSettings;

/**
 * Events with the same timestamp as the last applied one are not stale: Stripe dates its events to
 * the second, and a trial without a card raises the invoice and the subscription in the same second.
 */
class TeamRepositoryStaleGuardTest {

    @Test
    void anEventOfTheSameSecondStillApplies() {
        var teamId = new BsonObjectId(new ObjectId());
        var at = Instant.parse("2026-11-29T09:25:27Z");

        var filter = TeamRepository.staleGuard(teamId, at)
                .toBsonDocument(BsonDocument.class, MongoClientSettings.getDefaultCodecRegistry());

        var bound = filter.getArray("$and").get(1).asDocument()
                .getArray("$or").get(1).asDocument()
                .values().iterator().next().asDocument();

        assertEquals(new BsonDateTime(at.toEpochMilli()), bound.get("$lte"));
    }
}
