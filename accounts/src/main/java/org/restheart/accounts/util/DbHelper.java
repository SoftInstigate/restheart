package org.restheart.accounts.util;

import com.mongodb.MongoException;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonDateTime;
import org.bson.BsonInt32;
import org.bson.BsonNull;
import org.bson.BsonObjectId;
import org.bson.BsonString;
import org.bson.BsonValue;

import org.restheart.exchange.BadRequestException;
import org.restheart.plugins.schema.JsonSchemaNotFoundException;
import org.restheart.plugins.schema.JsonSchemas;
import org.restheart.plugins.schema.SchemaValidationException;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.mongodb.client.model.Filters.eq;
import static org.restheart.exchange.ExchangeKeys.META_COLLNAME;

/**
 * Low-level MongoDB helper for the restheart-accounts plugin.
 * Not a RESTHeart plugin itself — instantiated directly by services that
 * receive a {@link MongoClient} via injection.
 */
public class DbHelper {

    private static final Logger LOGGER = LoggerFactory.getLogger(DbHelper.class);

    private static final String DEFAULT_USERS_COLLECTION = "users";
    private static final String TEAMS_COLLECTION = "teams";
    private static final String INVITATIONS_COLLECTION = "auth_invitations";

    /** Duplicate-key error code returned by MongoDB. */
    private static final int DUPLICATE_KEY_CODE = 11000;

    /** keys of the 'jsonSchema' collection metadata; mirror restheart-mongodb's checker */
    private static final String JSON_SCHEMA_PROPERTY = "jsonSchema";
    private static final String SCHEMA_ID_PROPERTY = "schemaId";
    private static final String SCHEMA_STORE_DB_PROPERTY = "schemaStoreDb";

    private final MongoClient mclient;
    private final String db;
    private final String usersCollection;
    private final JsonSchemas jsonSchemas;

    public DbHelper(MongoClient mclient, String db) {
        this(mclient, db, DEFAULT_USERS_COLLECTION, null);
    }

    public DbHelper(MongoClient mclient, String db, String usersCollection) {
        this(mclient, db, usersCollection, null);
    }

    public DbHelper(MongoClient mclient, String db, String usersCollection, JsonSchemas jsonSchemas) {
        this.mclient = mclient;
        this.db = db;
        this.usersCollection = usersCollection != null ? usersCollection : DEFAULT_USERS_COLLECTION;
        this.jsonSchemas = jsonSchemas;
    }

    // -------------------------------------------------------------------------
    // Users
    // -------------------------------------------------------------------------

    /**
     * Finds a user document by email address (stored as {@code _id}).
     *
     * @param email the user's email
     * @return the user document, or {@link Optional#empty()} if not found
     */
    public Optional<BsonDocument> findUser(String email) {
        if (email == null) {
            return Optional.empty();
        }
        var normalized = Emails.normalize(email);
        // the id is the lowercase email; a user stored with capitals before 9.20.0 is still found
        // by the email as given
        var filter = normalized.equals(email)
                ? eq("_id", new BsonString(email))
                : Filters.in("_id", new BsonString(normalized), new BsonString(email));
        var found = new java.util.ArrayList<BsonDocument>();
        users().find(filter).into(found);
        return found.stream()
                .filter(u -> normalized.equals(u.getString("_id", new BsonString("")).getValue()))
                .findFirst()
                .or(() -> found.stream().findFirst());
    }

    /**
     * Finds a user document by a token stored in the given field.
     *
     * @param tokenField the field name, e.g. {@code "inviteToken"},
     *                   {@code "passwordResetToken"}, or
     *                   {@code "emailVerificationToken"}
     * @param token      the token value to look up
     * @return the matching user document, or {@link Optional#empty()}
     */
    public Optional<BsonDocument> findUserByToken(String tokenField, String token) {
        return Optional.ofNullable(
                users()
                        .find(Filters.eq(tokenField, token))
                        .first()
        );
    }

    /**
     * Batch-fetches user documents by email address (stored as {@code _id}).
     *
     * @param emails the emails to look up
     * @return a map of email to user document, containing only the emails that were found
     */
    public Map<String, BsonDocument> findUsers(List<String> emails) {
        if (emails == null || emails.isEmpty()) {
            return Map.of();
        }
        var result = new HashMap<String, BsonDocument>();
        var idsFilter = new java.util.ArrayList<BsonString>();
        // the lowercase id, and the email as given for a user stored with capitals before 9.20.0
        emails.forEach(e -> {
            idsFilter.add(new BsonString(e));
            var normalized = Emails.normalize(e);
            if (!normalized.equals(e)) {
                idsFilter.add(new BsonString(normalized));
            }
        });
        users().find(Filters.in("_id", idsFilter))
                .forEach(u -> result.put(u.getString("_id").getValue(), u));
        return result;
    }

    /**
     * Inserts a new user document.
     * If a JSON Schema is configured on the users collection, the document
     * is validated before inserting.
     *
     * @param user the document to insert (must have {@code _id} = email)
     * @return {@code true} on success, {@code false} if the email already exists
     *         (duplicate-key error)
     */
    public boolean insertUser(BsonDocument user) {
        var schemaMeta = resolveSchemaMeta();
        if (schemaMeta != null) {
            validateOrThrow(user, schemaMeta);
        }
        try {
            users().insertOne(user);
            return true;
        } catch (MongoWriteException ex) {
            if (ex.getError().getCode() == DUPLICATE_KEY_CODE) {
                return false;
            }
            throw ex;
        }
    }

    /**
     * Applies a {@code $set} patch to the user identified by {@code email}.
     * If a JSON Schema is configured on the users collection, the candidate
     * document is validated before writing, and the write is made conditional
     * on the touched fields being unchanged since validation (see
     * {@link #touchedFieldsFilter}) — a concurrent write past the read is
     * turned into a failed update rather than a lost one.
     *
     * @param email   the user's email (_id)
     * @param updates a document whose fields will be {@code $set} on the user
     * @return {@code true} if a document was matched and modified
     * @throws BadRequestException if the candidate document violates the schema,
     *         or if another writer raced the touched fields between read and write
     */
    public boolean updateUser(String email, BsonDocument updates) {
        var schemaMeta = resolveSchemaMeta();
        if (schemaMeta == null) {
            var result = users().updateOne(
                    eq("_id", new BsonString(email)),
                    new BsonDocument("$set", updates)
            );
            return result.getMatchedCount() > 0;
        }

        var current = findUser(email);
        if (current.isEmpty()) {
            return false;
        }
        var stored = current.get();
        validateOrThrow(applyUpdates(stored, updates), schemaMeta);

        var result = users().updateOne(
                touchedFieldsFilter(email, stored, updates.keySet()),
                new BsonDocument("$set", updates)
        );
        if (result.getMatchedCount() == 0) {
            throw new BadRequestException(
                    "Concurrent update of the user document, please retry", HttpStatus.SC_CONFLICT);
        }
        return true;
    }

    /**
     * Removes the specified fields from the user document using {@code $unset}.
     * If a JSON Schema is configured on the users collection, the candidate
     * document is validated before writing, and the write is made conditional
     * on the touched fields being unchanged since validation (see
     * {@link #touchedFieldsFilter}).
     *
     * @param email  the user's email (_id)
     * @param fields list of field names to remove
     * @return {@code true} if a document was matched
     * @throws BadRequestException if the candidate document violates the schema,
     *         or if another writer raced the touched fields between read and write
     */
    public boolean unsetUserFields(String email, List<String> fields) {
        if (fields == null || fields.isEmpty()) {
            return false;
        }

        // Build $unset document: { field1: "", field2: "", ... }
        var unsetDoc = new BsonDocument();
        fields.forEach(f -> unsetDoc.put(f, new BsonString("")));

        var schemaMeta = resolveSchemaMeta();
        if (schemaMeta == null) {
            var result = users().updateOne(
                    eq("_id", new BsonString(email)),
                    new BsonDocument("$unset", unsetDoc)
            );
            return result.getMatchedCount() > 0;
        }

        var current = findUser(email);
        if (current.isEmpty()) {
            return false;
        }
        var stored = current.get();
        var candidate = stored.clone();
        for (var field : fields) {
            removeField(candidate, field);
        }
        validateOrThrow(candidate, schemaMeta);

        var result = users().updateOne(
                touchedFieldsFilter(email, stored, fields),
                new BsonDocument("$unset", unsetDoc)
        );
        if (result.getMatchedCount() == 0) {
            throw new BadRequestException(
                    "Concurrent update of the user document, please retry", HttpStatus.SC_CONFLICT);
        }
        return true;
    }

    /**
     * Sets the user's active team, {@code team: { _id }}. Which team is active is the user's own
     * choice, so it lives on the user; who belongs to a team, and as what, lives on the team only,
     * in {@code members} (9.12.0, #766).
     */
    public boolean setActiveTeam(String email, BsonValue teamId) {
        return updateUser(email, new BsonDocument("team", activeTeamDoc(teamId)));
    }

    /** Sets the active team only when the user has none yet. */
    public boolean setActiveTeamIfAbsent(String email, BsonValue teamId) {
        var result = users().updateOne(
                Filters.and(
                        eq("_id", new BsonString(email)),
                        Filters.or(
                                Filters.exists("team", false),
                                Filters.eq("team", null)
                        )
                ),
                Updates.set("team", activeTeamDoc(teamId))
        );
        return result.getModifiedCount() > 0;
    }

    /**
     * Clears the active team when it is {@code teamId}, whether stored as {@code { _id }} or as the
     * pre-9.6.0 bare id: once removed from a team, nothing stays active.
     */
    public boolean unsetActiveTeamIf(String email, BsonValue teamId) {
        var result = users().updateOne(
                Filters.and(
                        eq("_id", new BsonString(email)),
                        Filters.or(
                                Filters.eq("team._id", teamId),
                                Filters.eq("team", teamId)
                        )
                ),
                Updates.unset("team")
        );
        return result.getModifiedCount() > 0;
    }

    private static BsonDocument activeTeamDoc(BsonValue teamId) {
        return new BsonDocument("_id", teamId);
    }

    // -------------------------------------------------------------------------
    // Teams
    // -------------------------------------------------------------------------

    /**
     * Inserts a new team document into the {@code teams} collection.
     *
     * @param team the document to insert (without {@code _id}; one will be generated)
     * @return the newly generated {@code _id} as a hex string
     */
    public String insertTeam(BsonDocument team) {
        var result = teams().insertOne(team);
        return result.getInsertedId().asObjectId().getValue().toHexString();
    }

    /**
     * Finds a team document by its {@code _id}.
     *
     * @param teamId the team identifier
     * @return the team document, or {@link Optional#empty()} if not found
     */
    public Optional<BsonDocument> findTeam(BsonValue teamId) {
        return Optional.ofNullable(
                teams()
                        .find(eq("_id", teamId))
                        .first()
        );
    }

    /** The teams {@code userId} belongs to: those whose {@code members} name it. */
    public List<BsonDocument> findTeamsOf(String userId) {
        return teams().find(eq("members.userId", new BsonString(userId))).into(new ArrayList<>());
    }

    /**
     * Adds a {@code {userId, role, joinedAt}} entry to the team's {@code members}
     * array, unless an entry for {@code userId} already exists (idempotent —
     * a plain {@code $addToSet} would not be, since {@code joinedAt} makes every
     * call produce a distinct subdocument).
     *
     * @param teamId the team's {@code _id}
     * @param userId the member's user id (email address)
     * @param role   the role to assign (e.g. {@code "owner"} or {@code "member"})
     * @return {@code true} if the member entry was added
     */
    public boolean addMemberToTeam(BsonValue teamId, String userId, String role) {
        return addMemberToTeam(teamId, userId, role, List.of());
    }

    /**
     * As {@link #addMemberToTeam(BsonValue, String, String)}, with the member's application
     * roles, written in {@code appRoles} when there are any (since 9.19.0).
     *
     * @param appRoles the application roles; {@code null} or empty for none
     * @return {@code true} if the member entry was added
     */
    public boolean addMemberToTeam(BsonValue teamId, String userId, String role, List<String> appRoles) {
        var memberDoc = new BsonDocument()
                .append("userId", new BsonString(userId))
                .append("role", new BsonString(role))
                .append("joinedAt", new BsonDateTime(System.currentTimeMillis()));
        if (appRoles != null && !appRoles.isEmpty()) {
            memberDoc.append("appRoles", strings(appRoles));
        }
        var result = teams().updateOne(
                Filters.and(
                        eq("_id", teamId),
                        Filters.not(Filters.eq("members.userId", new BsonString(userId)))
                ),
                Updates.push("members", memberDoc)
        );
        return result.getModifiedCount() > 0;
    }

    /**
     * Applies a {@code $set} patch to the team identified by {@code teamId}.
     *
     * @param teamId  the team's {@code _id}
     * @param updates a document whose fields will be {@code $set} on the team
     * @return {@code true} if a document was matched
     */
    public boolean updateTeam(BsonValue teamId, BsonDocument updates) {
        var result = teams().updateOne(
                eq("_id", teamId),
                new BsonDocument("$set", updates)
        );
        return result.getMatchedCount() > 0;
    }

    /**
     * Atomically deletes the team identified by {@code teamId}, but only if its
     * {@code members} array has at most one entry (i.e. no members other than the
     * caller). Safe against concurrent invite-acceptance races, since the emptiness
     * check and the delete happen in a single {@code findOneAndDelete} operation.
     *
     * @param teamId the team's {@code _id}
     * @return {@code true} if the team was deleted; {@code false} if it still has
     *         other members, or no longer exists
     */
    public boolean deleteTeamIfEmpty(BsonValue teamId) {
        var sizeExpr = List.<BsonValue>of(
                new BsonDocument("$size", new BsonString("$members")),
                new BsonInt32(1));
        var filter = new BsonDocument("_id", teamId)
                .append("$expr", new BsonDocument("$lte", new BsonArray(sizeExpr)));
        return teams().findOneAndDelete(filter) != null;
    }

    /**
     * Removes a member entry from the team's {@code members} array.
     *
     * @param teamId the team's {@code _id}
     * @param userId the user to remove
     * @return {@code true} if the team document was matched
     */
    public boolean removeMemberFromTeam(BsonValue teamId, String userId) {
        var result = teams().updateOne(
                eq("_id", teamId),
                Updates.pull("members", new BsonDocument("userId", new BsonString(userId)))
        );
        return result.getMatchedCount() > 0;
    }

    /**
     * Updates the role for a member in the team's {@code members} array.
     *
     * @param teamId  the team's {@code _id}
     * @param userId  the member's user id
     * @param newRole the new role string
     * @return {@code true} if the member entry was found and modified
     */
    public boolean updateMemberRoleInTeam(BsonValue teamId, String userId, String newRole) {
        var result = teams().updateOne(
                Filters.and(
                        eq("_id", teamId),
                        Filters.eq("members.userId", new BsonString(userId))
                ),
                Updates.set("members.$.role", new BsonString(newRole))
        );
        return result.getModifiedCount() > 0;
    }

    /**
     * Replaces the application roles of a member in the team's {@code members} array (since
     * 9.19.0); an empty list removes the {@code appRoles} field.
     *
     * @param teamId   the team's {@code _id}
     * @param userId   the member's user id
     * @param appRoles the new application roles
     * @return {@code true} if the member entry was found
     */
    public boolean updateMemberAppRolesInTeam(BsonValue teamId, String userId, List<String> appRoles) {
        var update = appRoles == null || appRoles.isEmpty()
                ? Updates.unset("members.$.appRoles")
                : Updates.set("members.$.appRoles", strings(appRoles));
        var result = teams().updateOne(
                Filters.and(
                        eq("_id", teamId),
                        Filters.eq("members.userId", new BsonString(userId))
                ),
                update
        );
        return result.getMatchedCount() > 0;
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private static BsonArray strings(List<String> values) {
        var arr = new BsonArray();
        values.forEach(v -> arr.add(new BsonString(v)));
        return arr;
    }

    private MongoCollection<BsonDocument> users() {
        return mclient.getDatabase(db)
                .getCollection(usersCollection, BsonDocument.class);
    }

    private MongoCollection<BsonDocument> teams() {
        return mclient.getDatabase(db)
                .getCollection(TEAMS_COLLECTION, BsonDocument.class);
    }

    private MongoCollection<BsonDocument> invitations() {
        return mclient.getDatabase(db)
                .getCollection(INVITATIONS_COLLECTION, BsonDocument.class);
    }

    /**
     * Applies a {@code $set} update document to a base document, handling
     * dotted paths (e.g. {@code "profile.name"} → nested merge).
     */
    private static BsonDocument applyUpdates(BsonDocument base, BsonDocument updates) {
        var candidate = base.clone();
        for (var entry : updates.entrySet()) {
            setDotted(candidate, entry.getKey(), entry.getValue());
        }
        return candidate;
    }

    /**
     * Sets a value on a document using a dotted path key.
     * {@code "profile.name"} → {@code candidate.profile.name = value}.
     */
    private static void setDotted(BsonDocument doc, String path, BsonValue value) {
        var parts = path.split("\\.");
        BsonDocument current = doc;
        for (int i = 0;i < parts.length - 1;i++) {
            var next = current.containsKey(parts[i]) && current.get(parts[i]).isDocument()
                    ? current.getDocument(parts[i])
                    : new BsonDocument();
            current.put(parts[i], next);
            current = next;
        }
        current.put(parts[parts.length - 1], value);
    }

    /**
     * Removes a field from a document using a dotted path.
     */
    private static void removeField(BsonDocument doc, String path) {
        var parts = path.split("\\.");
        BsonDocument current = doc;
        for (int i = 0;i < parts.length - 1;i++) {
            if (!current.containsKey(parts[i]) || !current.get(parts[i]).isDocument()) {
                return;
            }
            current = current.getDocument(parts[i]);
        }
        current.remove(parts[parts.length - 1]);
    }

    /**
     * Reads a value from a document using a dotted path.
     *
     * @return the value at {@code path}, or {@code null} if any segment is absent
     */
    private static BsonValue getDotted(BsonDocument doc, String path) {
        BsonValue current = doc;
        for (var part : path.split("\\.")) {
            if (current == null || !current.isDocument() || !current.asDocument().containsKey(part)) {
                return null;
            }
            current = current.asDocument().get(part);
        }
        return current;
    }

    /**
     * Builds a filter that matches the user only if the fields the caller is about
     * to write still have the values they had in {@code stored} — the values the
     * candidate document was validated against. Used to turn a lost update (another
     * writer changes a validated field between read and write) into a failed one,
     * since a manual rollback outside a transaction would not be safe (see #658).
     */
    private static BsonDocument touchedFieldsFilter(String email, BsonDocument stored, Iterable<String> paths) {
        var filter = new BsonDocument("_id", new BsonString(email));
        for (var path : paths) {
            var original = getDotted(stored, path);
            filter.append(path, original != null ? original : BsonNull.VALUE);
        }
        return filter;
    }

    /**
     * Reads the {@code jsonSchema} metadata of the users collection, if configured.
     * Mirrors {@code JsonSchemaBeforeWriteChecker.resolve()}: a {@code jsonSchema}
     * property that isn't a document — including a PATCH-ed {@code { "jsonSchema": null } }
     * — means validation is not configured, not that the configuration is broken.
     *
     * @return the {@code jsonSchema} metadata document, or {@code null} if not configured
     * @throws BadRequestException if the collection metadata cannot be read
     */
    private BsonDocument resolveSchemaMeta() {
        var collProps = META_COLLNAME + "." + usersCollection;
        BsonDocument propsDoc;
        try {
            propsDoc = mclient.getDatabase(db)
                    .getCollection(META_COLLNAME, BsonDocument.class)
                    .find(Filters.eq("_id", collProps))
                    .first();
        } catch (MongoException me) {
            LOGGER.error("Cannot read {}/{} to check for a jsonSchema", db, collProps, me);
            throw new BadRequestException(
                    "Cannot check the users collection for a JSON Schema",
                    HttpStatus.SC_INTERNAL_SERVER_ERROR, me);
        }

        if (propsDoc == null
                || !propsDoc.containsKey(JSON_SCHEMA_PROPERTY)
                || !propsDoc.get(JSON_SCHEMA_PROPERTY).isDocument()) {
            return null;
        }

        return propsDoc.getDocument(JSON_SCHEMA_PROPERTY);
    }

    /**
     * Returns {@code true} if the users collection carries a {@code jsonSchema}
     * metadata document. Used by {@code RegisterService} to decide whether
     * additional body properties should be carried into the user document.
     */
    public boolean hasSchema() {
        return resolveSchemaMeta() != null;
    }

    /**
     * Validates a user document against the JSON Schema declared by {@code schemaMeta}.
     *
     * <p>Validation is opt-in — call sites only reach this method once
     * {@link #resolveSchemaMeta()} has confirmed a schema is configured. Once
     * configured, though, it is honoured or the write fails: an unresolvable
     * schema is an error, never a reason to write an unvalidated document.
     *
     * @throws BadRequestException if the document does not validate, or if the
     *         schema configuration/store cannot be resolved
     */
    private void validateOrThrow(BsonDocument doc, BsonDocument schemaMeta) {
        if (jsonSchemas == null) {
            LOGGER.error("{}/{} declares a jsonSchema but the JSON Schema store provider is not available: "
                    + "is restheart-mongodb deployed?", db, META_COLLNAME + "." + usersCollection);
            throw new BadRequestException(
                    "Cannot validate the user document: the JSON Schema store is not available",
                    HttpStatus.SC_INTERNAL_SERVER_ERROR);
        }

        var schemaId = schemaMeta.get(SCHEMA_ID_PROPERTY);
        if (schemaId == null) {
            throw new BadRequestException(
                    "Invalid 'jsonSchema' metadata on the users collection: '"
                            + SCHEMA_ID_PROPERTY + "' is missing",
                    HttpStatus.SC_INTERNAL_SERVER_ERROR);
        }

        String schemaStoreDb;
        if (!schemaMeta.containsKey(SCHEMA_STORE_DB_PROPERTY)) {
            schemaStoreDb = db;
        } else if (schemaMeta.get(SCHEMA_STORE_DB_PROPERTY).isString()) {
            schemaStoreDb = schemaMeta.getString(SCHEMA_STORE_DB_PROPERTY).getValue();
        } else {
            throw new BadRequestException(
                    "Invalid 'jsonSchema' metadata on the users collection: '"
                            + SCHEMA_STORE_DB_PROPERTY + "' is not a string",
                    HttpStatus.SC_INTERNAL_SERVER_ERROR);
        }

        try {
            jsonSchemas.validate(doc, schemaStoreDb, schemaId);
        } catch (SchemaValidationException e) {
            throw new BadRequestException(
                    "User document violates schema: " + String.join(", ", e.getViolations()));
        } catch (JsonSchemaNotFoundException e) {
            LOGGER.error("{}/{} declares schema {}/{}, which is not in the schema store",
                    db, META_COLLNAME + "." + usersCollection, schemaStoreDb, schemaId);
            throw new BadRequestException(
                    "Cannot validate the user document: the JSON Schema declared by the "
                            + "users collection was not found in the schema store",
                    HttpStatus.SC_INTERNAL_SERVER_ERROR);
        }
    }

    /**
     * Creates an invitation document in the auth_invitations collection.
     *
     * @param isNewUser {@code true} if the user was created by this invite (no prior account)
     */
    public void createInvitation(String email, String token, BsonValue teamId, String role, long ttlMs, boolean isNewUser) {
        createInvitation(email, token, teamId, role, List.of(), ttlMs, isNewUser);
    }

    /**
     * Creates an invitation document that also carries the application roles the member gets
     * on acceptance, in {@code appRoles} when there are any (since 9.19.0).
     *
     * @param isNewUser {@code true} if the user was created by this invite (no prior account)
     */
    public void createInvitation(String email, String token, BsonValue teamId, String role, List<String> appRoles, long ttlMs, boolean isNewUser) {
        var now = System.currentTimeMillis();
        var doc = new BsonDocument()
                .append("_id", new org.bson.BsonObjectId())
                .append("email", new BsonString(email))
                .append("token", new BsonString(token))
                .append("teamId", teamId)
                .append("role", new BsonString(role))
                .append("isNewUser", new org.bson.BsonBoolean(isNewUser))
                .append("createdAt", new BsonDateTime(now))
                .append("expiresAt", new BsonDateTime(now + ttlMs));
        if (appRoles != null && !appRoles.isEmpty()) {
            doc.append("appRoles", strings(appRoles));
        }
        invitations().insertOne(doc);
    }

    /**
     * Finds a valid (non-expired) invitation by token alone.
     */
    public Optional<BsonDocument> findInvitationByToken(String token) {
        var now = System.currentTimeMillis();
        var doc = invitations().find(
                Filters.and(
                        Filters.eq("token", token),
                        Filters.gt("expiresAt", new BsonDateTime(now))))
                .first();
        return Optional.ofNullable(doc);
    }

    /**
     * Finds a valid (non-expired) invitation by the (email, token) pair.
     * Used by {@code GET /auth/invitation} — the pair is known only to the invitee.
     */
    public Optional<BsonDocument> findInvitationByEmailAndToken(String email, String token) {
        var now = System.currentTimeMillis();
        var doc = invitations().find(
                Filters.and(
                        Filters.eq("email", email),
                        Filters.eq("token", token),
                        Filters.gt("expiresAt", new BsonDateTime(now))))
                .first();
        return Optional.ofNullable(doc);
    }

    /**
     * Finds the latest pending invitation for a user in a specific team.
     */
    public Optional<BsonDocument> findInvitation(String email, BsonValue teamId) {
        var now = System.currentTimeMillis();
        var doc = invitations().find(
                Filters.and(
                        Filters.eq("email", email),
                        Filters.eq("teamId", teamId),
                        Filters.gt("expiresAt", new BsonDateTime(now))))
                .sort(new BsonDocument("createdAt", new org.bson.BsonInt32(-1)))
                .first();
        return Optional.ofNullable(doc);
    }

    /**
     * Renews the token and expiry of an existing invitation document.
     */
    public boolean renewInvitation(BsonValue invitationId, String newToken, long ttlMs) {
        var now = System.currentTimeMillis();
        var result = invitations().updateOne(
                Filters.eq("_id", invitationId),
                new BsonDocument("$set", new BsonDocument()
                        .append("token", new BsonString(newToken))
                        .append("createdAt", new BsonDateTime(now))
                        .append("expiresAt", new BsonDateTime(now + ttlMs))));
        return result.getModifiedCount() > 0;
    }

    /**
     * Deletes an invitation by its document id.
     */
    public void deleteInvitation(BsonValue invitationId) {
        invitations().deleteOne(Filters.eq("_id", invitationId));
    }

    /**
     * Deletes all invitations for a user in a specific team (used after acceptance).
     */
    public void deleteInvitations(String email, BsonValue teamId) {
        invitations().deleteMany(
                Filters.and(
                        Filters.eq("email", email),
                        Filters.eq("teamId", teamId)));
    }

    /**
     * Lists all pending (non-expired) invitations for a specific team.
     * Does NOT include the token field (sensitive — one-shot secret).
     */
    public List<BsonDocument> listInvitationsByTeam(BsonValue teamId) {
        return invitations()
                .find(Filters.eq("teamId", teamId))
                .projection(Filters.eq("token", 0))
                .into(new java.util.ArrayList<>());
    }
}
