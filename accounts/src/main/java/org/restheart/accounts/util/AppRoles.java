package org.restheart.accounts.util;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import org.bson.BsonDocument;

import com.google.gson.JsonElement;

/**
 * The application roles of a team membership, {@code appRoles} (since 9.19.0, #833): names the
 * application defines, kept next to the membership {@code role}. restheart-accounts stores them
 * and gives them to ACL rules as {@code @team.appRoles} and {@code @teams.<appRole>}; it does not
 * interpret them.
 *
 * <p>A name is free, with the few exceptions that keep {@code @teams.<name>} unambiguous: it is
 * not blank, has no {@code .} (the variable takes one segment) and does not start with {@code $};
 * it is not {@code _id}, nor the ownership role or the member role, which {@code @teams.<role>}
 * already names. Names are trimmed and kept in their case; duplicates are dropped.
 */
public final class AppRoles {
    public static final String FIELD = "appRoles";

    private AppRoles() {
        // utility class — no instances
    }

    /**
     * Reads and validates {@code appRoles} from a request body field.
     *
     * @param value         the JSON value of the field
     * @param ownershipRole the configured ownership role, which is not a valid name
     * @param memberRole    the configured member role, which is not a valid name
     * @return the names, in their order, without duplicates
     * @throws IllegalArgumentException with a message for the client when the value is invalid
     */
    public static List<String> parse(JsonElement value, String ownershipRole, String memberRole) {
        if (value == null || !value.isJsonArray()) {
            throw new IllegalArgumentException(FIELD + " must be an array of strings");
        }

        var ret = new LinkedHashSet<String>();

        for (var e : value.getAsJsonArray()) {
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(FIELD + " must be an array of strings");
            }

            var name = e.getAsString().trim();

            if (name.isEmpty()) {
                throw new IllegalArgumentException(FIELD + " cannot contain a blank name");
            }

            if (name.contains(".") || name.startsWith("$")) {
                throw new IllegalArgumentException(FIELD + " name '" + name + "' cannot contain '.' or start with '$'");
            }

            // licensed: @teams.licensed lists the teams with a seat licence (since 9.20.0)
            if ("_id".equals(name) || "licensed".equals(name) || name.equals(ownershipRole) || name.equals(memberRole)) {
                throw new IllegalArgumentException(FIELD + " name '" + name + "' is reserved: it is '_id', 'licensed' or a membership role");
            }

            ret.add(name);
        }

        return List.copyOf(ret);
    }

    /**
     * The application roles stored in a document, a team's {@code members} entry or an
     * invitation: empty when the field is missing or not an array; non-string items are skipped.
     */
    public static List<String> of(BsonDocument doc) {
        if (doc == null || !doc.containsKey(FIELD) || !doc.get(FIELD).isArray()) {
            return List.of();
        }

        var ret = new ArrayList<String>();

        for (var v : doc.getArray(FIELD)) {
            if (v.isString()) {
                ret.add(v.asString().getValue());
            }
        }

        return List.copyOf(ret);
    }
}
