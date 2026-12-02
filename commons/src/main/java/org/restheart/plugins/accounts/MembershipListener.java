package org.restheart.plugins.accounts;

import org.bson.BsonValue;
import org.restheart.exchange.ServiceRequest;

/**
 * Told by restheart-accounts when a user joins a team, after the membership is written.
 *
 * <p>Registered with {@link MembershipProviderRegistry#registerMembershipListener}. It runs in the
 * request that added the member, so it sees that request's per-tenant settings. A listener that
 * throws is logged and does not undo the membership nor fail the request.
 */
@FunctionalInterface
public interface MembershipListener {
    /**
     * @param req    the request that added the member (invitation accepted, activation, OAuth)
     * @param userId the id of the user who joined
     * @param teamId the {@code _id} of the team they joined
     */
    void memberAdded(ServiceRequest<?> req, String userId, BsonValue teamId);
}
