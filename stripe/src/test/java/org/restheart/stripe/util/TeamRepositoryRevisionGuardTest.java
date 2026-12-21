package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;

import org.bson.BsonDocument;
import org.bson.BsonInt64;
import org.bson.BsonObjectId;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.restheart.plugins.stripe.SubscriptionState;

import com.mongodb.MongoClientSettings;

/**
 * The subscription state is written only at the revision a sync read before reading Stripe, and
 * each write stamps the next one. No event timestamp takes part (#853).
 */
class TeamRepositoryRevisionGuardTest {

    private static BsonDocument bson(org.bson.conversions.Bson b) {
        return b.toBsonDocument(BsonDocument.class, MongoClientSettings.getDefaultCodecRegistry());
    }

    @Test
    void aStateNoSyncHasWrittenIsAtRevisionZero() {
        var guard = bson(TeamRepository.revisionGuard(new BsonObjectId(new ObjectId()), 0)).getArray("$and").get(1).asDocument();

        // no revision at all (a state stored before revisions, or no state), or an explicit 0
        var either = guard.getArray("$or");
        assertEquals(BsonDocument.parse("{'subscription.sync_rev': {'$exists': false}}"), either.get(0).asDocument());
        assertEquals(new BsonInt64(0), either.get(1).asDocument().get("subscription.sync_rev"));
    }

    @Test
    void aLaterWriteMatchesItsRevisionOnly() {
        var guard = bson(TeamRepository.revisionGuard(new BsonObjectId(new ObjectId()), 7)).getArray("$and").get(1).asDocument();

        assertEquals(new BsonInt64(7), guard.get("subscription.sync_rev"));
    }

    @Test
    void theRevisionOfAStoredState() {
        assertEquals(0, TeamRepository.revision(null));
        assertEquals(0, TeamRepository.revision(BsonDocument.parse("{}")));
        assertEquals(0, TeamRepository.revision(BsonDocument.parse("{subscription: {plan: 'gold', last_applied_event_at: {$date: 1}}}")));
        assertEquals(3, TeamRepository.revision(BsonDocument.parse("{subscription: {plan: 'gold', sync_rev: {$numberLong: '3'}}}")));
    }

    @Test
    void aWriteStampsTheNextRevisionAndKeepsWhatIsBesideTheState() {
        var trialing = new SubscriptionState("pro", "price_m", "trialing", "sub_1", Instant.parse("2027-01-02T09:44:00Z"),
                Instant.parse("2027-01-02T09:44:00Z"), 3, false, null);

        var update = bson(TeamRepository.stateUpdate(trialing, 4));
        var set = update.getDocument("$set");
        var unset = update.getDocument("$unset");

        assertEquals(new BsonInt64(4), set.get("subscription.sync_rev"));
        assertEquals("trialing", set.getString("subscription.status").getValue());
        assertEquals(3, set.getInt32("subscription.seats").getValue());
        assertTrue(set.containsKey("subscription.trial_end"));
        // a field the state does not have is removed, the timestamp of the old ordering too
        assertTrue(unset.containsKey("subscription.over_limit_since"));
        assertTrue(unset.containsKey("subscription.last_applied_event_at"));
        // the record of the trial notice is not part of the state: no write touches it
        assertFalse(set.containsKey("subscription.trial_will_end_notified_for"));
        assertFalse(unset.containsKey("subscription.trial_will_end_notified_for"));
    }
}
