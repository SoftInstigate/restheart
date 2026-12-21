package org.restheart.accounts;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bson.BsonValue;
import org.restheart.utils.BsonUtils;
import org.restheart.plugins.accounts.AccountsConfigData;
import org.restheart.plugins.accounts.MembershipProvider;
import org.restheart.accounts.util.Errors;
import org.restheart.accounts.util.JwtHelper;
import org.restheart.accounts.util.DbHelper;
import org.restheart.accounts.util.RequestOverrides;
import org.restheart.plugins.accounts.TeamClaim;
import org.restheart.accounts.util.TokenDelivery;
import org.restheart.exchange.BadRequestException;
import org.restheart.exchange.JsonRequest;
import org.restheart.exchange.JsonResponse;
import org.restheart.plugins.Inject;
import org.restheart.plugins.JsonService;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.PluginsRegistry;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.security.ACLRegistry;
import org.restheart.security.tokens.JwtTokenManager;
import org.restheart.utils.HttpStatus;

import java.util.Set;

/**
 * POST /auth/switch-team
 *
 * <p>Switches the caller's active team. Verifies membership via the active
 * {@link MembershipProvider}, issues a new JWT for the target team with
 * the correct role, and sets the auth cookie.
 *
 * <p>Request body ({@code teamId} in MongoDB extended JSON, matching the value from {@code GET /auth/teams}):
 * <pre>{@code { "teamId": {"$oid": "64a1b2c3d4e5f6a7b8c9d0e2"} }}</pre>
 *
 * <p>Response: 200 with updated cookie. Body:
 * <pre>{@code { "team": { "_id": {"$oid": "64a1b2c3d4e5f6a7b8c9d0e2"}, "role": "member", "appRoles": [] } }}</pre>
 *
 * <p>Errors:
 * <ul>
 *   <li>400 — missing or invalid body</li>
 *   <li>401 — not authenticated</li>
 *   <li>403 — user does not belong to the requested team, or the caller is an API key</li>
 * </ul>
 *
 * <p>This endpoint can be disabled via {@code accountsConfig.membership-endpoints-enabled: false}.
 */
@RegisterPlugin(
        name = "switchTeamService",
        description = "POST /auth/switch-team \u2014 switch active team and reissue JWT cookie",
        defaultURI = "/auth/switch-team",
        secure = true,
        enabledByDefault = false)
public class SwitchTeamService implements JsonService {

    @Inject("acl-registry")
    private ACLRegistry aclRegistry;

    @Inject("accountsConfig")
    private AccountsConfigData conf;

    @Inject("accountsService")
    private AccountsService accountsService;

    @Inject("mclient")
    private com.mongodb.client.MongoClient mclient;

    @Inject("registry")
    private PluginsRegistry registry;

    private JwtHelper jwt;

    @OnInit
    public void onInit() {
        this.jwt = new JwtHelper(conf.jwtKey(), conf.jwtIssuer(), conf.jwtTtl(), conf.accountPropertiesClaims(), registry);
        if (conf.membershipEndpointsEnabled()) {
            aclRegistry.registerAllow(r -> r.getPath().equals("/auth/switch-team") && (r.isPost() || r.isOptions()));
        }
    }

    @Override
    public void handle(JsonRequest req, JsonResponse res) {
        if (req.isOptions()) {
            handleOptions(req);
            return;
        }

        if (!conf.membershipEndpointsEnabled()) {
            Errors.error(res, HttpStatus.SC_NOT_FOUND, "Endpoint not available");
            return;
        }

        if (!req.isPost()) {
            res.setStatusCode(HttpStatus.SC_METHOD_NOT_ALLOWED);
            return;
        }

        // asked for a cookie this server does not read: refused before anything is done
        if (TokenDelivery.refused(req.getQueryParameterOrDefault("delivery", null), conf)) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, TokenDelivery.COOKIE_UNAVAILABLE);
            return;
        }

        var account = req.getAuthenticatedAccount();

        // the token issued below carries the roles of the user, not those of the API key: refused
        // here too, and not only by the veto of accountsInitializer, which can be disabled
        if (JwtTokenManager.fromApiKey(account)) {
            Errors.error(res, HttpStatus.SC_FORBIDDEN, "Not available to an API key");
            return;
        }

        // Parse body
        var body = req.getContent();
        if (body == null || !body.isJsonObject()) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, "Request body must be a JSON object");
            return;
        }
        var jo = body.getAsJsonObject();
        if (!jo.has("teamId") || jo.get("teamId").isJsonNull()) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, "teamId is required");
            return;
        }
        BsonValue targetTeamId;
        try {
            targetTeamId = BsonUtils.parse(jo.get("teamId").toString());
        } catch (Exception e) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, "Invalid teamId format");
            return;
        }
        if (targetTeamId == null) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, "teamId is required");
            return;
        }

        var email = account.getPrincipal().getName();
        var membership = accountsService.getMembershipProvider(req);

        // Find the target membership via the SPI
        var memberships = membership.listMemberships(email);
        org.restheart.plugins.accounts.Membership matched = null;
        for (var m : memberships) {
            if (targetTeamId.equals(m.teamId())) {
                matched = m;
                break;
            }
        }

        if (matched == null) {
            Errors.error(res, HttpStatus.SC_FORBIDDEN, "User does not belong to this team");
            return;
        }

        // Switch the active membership via the SPI
        try {
            membership.setActiveMembership(email, matched.teamId());
        } catch (IllegalArgumentException e) {
            Errors.error(res, HttpStatus.SC_FORBIDDEN, e.getMessage());
            return;
        } catch (BadRequestException e) {
            Errors.error(res, e);
            return;
        }

        // Read system roles from DB — do NOT use matched.role() (membership role)
        var userDoc = new DbHelper(mclient, RequestOverrides.db(req, conf), RequestOverrides.usersCollection(req, conf)).findUser(email);
        var dbRoles = userDoc
                .map(u -> u.containsKey("roles") && u.get("roles").isArray()
                        ? u.getArray("roles").stream()
                        .filter(BsonValue::isString)
                        .map(v -> v.asString().getValue())
                        .collect(java.util.stream.Collectors.toSet())
                        : Set.<String>of())
                .orElse(Set.of());

        // Issue new JWT with the system roles from DB, not the membership role. No team claim: a
        // rule reads the active team through @team, and the response body says it to the client
        var token = jwt.issueToken(
                email,
                dbRoles,
                RequestOverrides.db(req, conf),
                req.attachedParams(),
                userDoc.orElse(null),
                RequestOverrides.accountPropertiesClaims(req, conf),
                req);

        // Deliver the reissued token per the `delivery` query parameter
        // (cookie by default, body for bearer SPAs).
        var delivery = TokenDelivery.resolve(
                req.getQueryParameterOrDefault("delivery", null), TokenDelivery.Mode.COOKIE,
                TokenDelivery.Mode.BODY, conf);

        // Response body: the team, as { _id, role, appRoles }, is the answer to the action
        var responseBody = new JsonObject();
        responseBody.add(conf.teamClaimName(),
                JsonParser.parseString(BsonUtils.toJson(TeamClaim.of(matched.teamId(), matched.role(), matched.appRoles()))));
        if (delivery == TokenDelivery.Mode.BODY) {
            TokenDelivery.body(res, responseBody, conf, token);
        } else {
            TokenDelivery.cookie(res, req, conf, token);
        }
        res.setContent(responseBody);
        res.setStatusCode(HttpStatus.SC_OK);
    }
}
