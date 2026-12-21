package org.restheart.plugins.accounts;

import java.util.List;

import org.bson.BsonValue;

/**
 * Represents a single team membership for a user.
 *
 * @param teamId      the team's unique identifier (e.g. an ObjectId or a hex string)
 * @param displayName the human-readable team name
 * @param description the team's description, or {@code null}
 * @param role        the user's role within this team (e.g. {@code "owner"}, {@code "admin"},
 *                    or the configured member role)
 * @param active      {@code true} if this is the user's currently active team
 * @param appRoles    the application roles of the user in this team (since 9.19.0): names the
 *                    application defines and restheart-accounts does not interpret; never
 *                    {@code null}, empty when there are none
 * @param licensed    whether the user holds a seat licence in this team (since 9.20.0): the
 *                    {@code licensed} flag restheart-stripe keeps on the team's {@code members}
 *                    entry; {@code false} when absent, as without restheart-stripe
 */
public record Membership(BsonValue teamId, String displayName, String description, String role, boolean active, List<String> appRoles, boolean licensed) {
    public Membership {
        appRoles = appRoles == null ? List.of() : List.copyOf(appRoles);
    }

    /** A membership without a seat licence, the shape before 9.20.0. */
    public Membership(BsonValue teamId, String displayName, String description, String role, boolean active, List<String> appRoles) {
        this(teamId, displayName, description, role, active, appRoles, false);
    }

    /** A membership without application roles, the shape before 9.19.0. */
    public Membership(BsonValue teamId, String displayName, String description, String role, boolean active) {
        this(teamId, displayName, description, role, active, List.of());
    }
}
