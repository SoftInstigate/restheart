package org.restheart.plugins.accounts;

import java.util.List;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonString;
import org.bson.BsonValue;

/**
 * Builds the {@code team} JWT claim value shared by every restheart-accounts token issuer.
 *
 * <p>The claim mirrors the {@code user.team} document: a {@code { _id, role }} object carrying
 * the active team's id <em>and</em> the caller's role in it. This is what makes the active
 * team role reachable from ACL rules as {@code @user.team.role} (predicate) and the team id
 * as {@code @user.team._id} ({@code readFilter}/{@code writeFilter}), on every token path —
 * including the core {@code POST /token} login, which copies {@code user.team} verbatim via
 * {@code account-properties-claims: [team]}.
 *
 * <p>{@link org.restheart.accounts.util.JwtHelper} renders the {@code _id} as
 * {@code { "$oid": "<hex>" }} (same representation the scalar {@code team} claim had before
 * 9.6.0), so filters migrate from {@code @user.team} to {@code @user.team._id} with no value change.
 */
public final class TeamClaim {

    private TeamClaim() {
        // utility class — no instances
    }

    /**
     * Builds the {@code { _id, role }} team-claim document.
     *
     * @param teamId the active team id (never {@code null})
     * @param role   the caller's role in that team; omitted from the document when {@code null}
     * @return a {@link BsonDocument} usable both as a JWT extra-claim value and as a response body field
     */
    public static BsonDocument of(BsonValue teamId, String role) {
        var doc = new BsonDocument("_id", teamId);
        if (role != null) {
            doc.append("role", new BsonString(role));
        }
        return doc;
    }

    /**
     * Builds the {@code { _id, role, appRoles }} team-claim document (since 9.19.0).
     *
     * @param teamId   the team id (never {@code null})
     * @param role     the caller's role in that team; omitted from the document when {@code null}
     * @param appRoles the caller's application roles in that team; omitted when {@code null},
     *                 an empty array when there are none, so that a rule reading
     *                 {@code @team.appRoles} always finds an array
     * @return a {@link BsonDocument} usable both as a JWT extra-claim value and as a response body field
     */
    public static BsonDocument of(BsonValue teamId, String role, List<String> appRoles) {
        var doc = of(teamId, role);
        if (appRoles != null) {
            var arr = new BsonArray();
            appRoles.forEach(r -> arr.add(new BsonString(r)));
            doc.append("appRoles", arr);
        }
        return doc;
    }

    /**
     * Builds the {@code { _id, role, appRoles, licensed }} document the ACL variables read
     * (since 9.20.0): {@code @team.licensed} says whether the caller holds a seat licence in that
     * team, {@code @teams.licensed} lists the teams where it does. Not a claim: a token and a
     * response carry {@link #withoutLicensed(BsonDocument)}, since a licence changes while a token
     * stays valid.
     *
     * @param licensed whether the caller holds a seat licence in that team
     * @return the document, with {@code licensed}
     */
    public static BsonDocument of(BsonValue teamId, String role, List<String> appRoles, boolean licensed) {
        return of(teamId, role, appRoles).append(LICENSED, org.bson.BsonBoolean.valueOf(licensed));
    }

    /** The field of a team document that says whether the caller holds a seat licence. */
    public static final String LICENSED = "licensed";

    /** The team document as a claim and a response carry it: {@code { _id, role, appRoles }}. */
    public static BsonDocument withoutLicensed(BsonDocument team) {
        var doc = team.clone();
        doc.remove(LICENSED);
        return doc;
    }
}
