package org.restheart.accounts;

import org.restheart.accounts.util.Emails;
import org.restheart.accounts.config.AccountsEmailPolicy;

import com.google.gson.JsonObject;
import com.mongodb.client.MongoClient;
import org.restheart.plugins.accounts.AccountsConfigData;
import org.restheart.emails.EmailSender;
import org.restheart.accounts.util.DbHelper;
import org.restheart.accounts.util.Errors;
import org.restheart.accounts.util.RequestOverrides;
import org.restheart.emails.EmailRenderer;
import org.restheart.emails.EmailTemplateLoader;
import org.restheart.accounts.util.TokenUtils;
import org.restheart.exchange.JsonRequest;
import org.restheart.exchange.JsonResponse;
import org.restheart.plugins.Inject;
import org.restheart.plugins.schema.JsonSchemas;
import org.restheart.plugins.JsonService;
import org.restheart.emails.EmailLocale;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.security.ACLRegistry;
import org.restheart.utils.BsonUtils;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * POST /auth/resend-invite
 *
 * <p>Regenerates the {@code inviteToken} (invalidating the previous one) and
 * re-sends the activation email to a user who has not yet completed the
 * activation flow.
 *
 * <p>Requires authentication. Callable by membership role: {@code <ownershipRole>} only.
 * The target user must belong to the same team as the caller.
 *
 * <p>Expected body: {@code { "email": "invited@example.com" }}
 *
 * <p>This endpoint can be disabled via {@code accountsConfig.membership-endpoints-enabled: false}.
 */
@RegisterPlugin(
        name = "resendInviteService",
        description = "POST /auth/resend-invite \u2014 re-sends the activation email",
        defaultURI = "/auth/resend-invite",
        secure = true,
        enabledByDefault = false)
public class ResendInviteService implements JsonService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ResendInviteService.class);
    private static final long INVITE_TTL_MS = 7L * 24 * 60 * 60 * 1000;

    @Inject("acl-registry")
    private ACLRegistry aclRegistry;

    @Inject("mclient")
    private MongoClient mclient;

    // the user documents written here are validated by the users collection's JSON Schema, when it has one
    @Inject(value = "json-schemas", required = false)
    private JsonSchemas jsonSchemas;

    @Inject("accountsConfig")
    private AccountsConfigData conf;

    @Inject("accountsEmailPolicy")
    private AccountsEmailPolicy emailPolicy;

    @Inject("emails")
    private EmailSender emails;

    @Inject("accountsService")
    private AccountsService accountsService;

    @OnInit
    public void onInit() {
        if (conf.membershipEndpointsEnabled()) {
            aclRegistry.registerAllow(r -> r.getPath().equals("/auth/resend-invite") && (r.isPost() || r.isOptions()));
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

        // 1. Get authenticated account (enforced by secure=true)
        var account = req.getAuthenticatedAccount();
        var callerEmail = account.getPrincipal().getName();

        // 2. Verify membership role: must be ownership-role or admin
        var membership = accountsService.getMembershipProvider(req)
                .activeMembership(callerEmail);
        var membershipRole = membership.map(m -> m.role()).orElse(null);
        var ownershipRole = RequestOverrides.ownershipRole(req, conf);
        if (membershipRole == null || !membershipRole.equals(ownershipRole)) {
            Errors.error(res, HttpStatus.SC_FORBIDDEN, "Requires " + ownershipRole + " role");
            return;
        }
        var callerTeam = membership.map(m -> m.teamId()).orElse(null);
        if (callerTeam == null || callerTeam.isNull()) {
            Errors.error(res, HttpStatus.SC_FORBIDDEN, "No team associated with your account");
            return;
        }

        // 3. Read email from body
        var body = req.getContent();
        if (body == null || !body.isJsonObject()) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, "Request body must be a JSON object");
            return;
        }
        var jo = body.getAsJsonObject();
        if (!jo.has("email") || jo.get("email").isJsonNull()) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, "email is required");
            return;
        }
        var email = Emails.normalize(jo.get("email").getAsString());

        // the language of the email when the invited user has no locale, see EmailLocale
        String requestLocale;
        try {
            requestLocale = EmailLocale.ofRequest(jo);
        } catch (IllegalArgumentException e) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, e.getMessage());
            return;
        }

        // 4. Find pending invitation in auth_invitations for this user in the caller's org
        var inviteOpt = db(req).findInvitation(email, callerTeam);
        if (inviteOpt.isEmpty()) {
            Errors.error(res, HttpStatus.SC_NOT_FOUND, "No pending invitation found for this user in your team");
            return;
        }
        var invite = inviteOpt.get();

        // 7. Read the role from the stored invitation
        var inviteRole = invite.containsKey("role") && invite.get("role").isString()
                ? invite.getString("role").getValue()
                : conf.memberRoleName();
        var isNewUser = invite.containsKey("isNewUser") && invite.getBoolean("isNewUser").getValue();

        // 5. Generate new token (invalidates the previous one)
        var newToken = TokenUtils.generateToken();

        if (!db(req).renewInvitation(invite.getObjectId("_id"), newToken, INVITE_TTL_MS)) {
            Errors.error(res, HttpStatus.SC_INTERNAL_SERVER_ERROR, "Failed to renew invitation");
            return;
        }

        // 6. Load team name and resend email
        var teamNameFallback = callerTeam.isString() ? callerTeam.asString().getValue() : BsonUtils.toJson(callerTeam);
        String teamName = teamNameFallback;
        try {
            var teamOpt = db(req).findTeam(callerTeam);
            if (teamOpt.isPresent()) {
                var teamDoc = teamOpt.get();
                if (teamDoc.containsKey("name") && teamDoc.get("name").isString()) {
                    teamName = teamDoc.getString("name").getValue();
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Could not load team for team '{}': {}", teamNameFallback, e.getMessage());
        }

        if (emails != null && emails.isEnabled()) {
            try {
                var basePath = isNewUser ? "/auth/activate" : "/invitations/accept";
                var link = RequestOverrides.frontendUrl(req, conf).replaceAll("/$", "")
                        + basePath
                        + "?email=" + URLEncoder.encode(email, StandardCharsets.UTF_8)
                        + "&token=" + URLEncoder.encode(newToken, StandardCharsets.UTF_8);

                var inviterName = account.getPrincipal() != null
                        ? account.getPrincipal().getName()
                        : email;

                // X-Skip-Email header, honoured only where accountsEmailPolicy allows it (tests)
                if (emailPolicy.skipEmail(req)) {
                    LOGGER.debug("Skipping re-send invite email to <{}> (X-Skip-Email header)", email);
                } else {
                    var tmpl = EmailTemplateLoader.loadWithFallback(
                            RequestOverrides.templateInvite(req), conf.inviteTemplatePath(), "invite.html");
                    var vars = java.util.Map.of(
                            "app-name", RequestOverrides.appName(req, conf),
                            "year", String.valueOf(java.time.Year.now().getValue()),
                            "first-name", inviterName != null ? inviterName : "",
                            "email", email,
                            "frontend-url", RequestOverrides.frontendUrl(req, conf),
                            "invite-url", link,
                            "inviter-name", inviterName != null ? inviterName : "",
                            "team-name", teamName != null ? teamName : "",
                            "role", inviteRole.substring(0, 1).toUpperCase() + inviteRole.substring(1));
                    // the invited user's locale (for a new user, the one given with the
                    // invitation) wins over the request's; the request's is never stored
                    var lang = EmailLocale.choose(db(req).findUser(email).orElse(null), requestLocale, RequestOverrides.defaultLocale(req, conf));
                    var rendered = EmailRenderer.render(tmpl, vars, lang);
                    emails.sendEmailAsync(req, email, email, rendered.subject(), rendered.htmlBody());
                }

                LOGGER.info("Invite email re-sent to <{}> by {} (team={})",
                        email, inviterName, callerTeam);
            } catch (Exception e) {
                LOGGER.error("Failed to re-send invite email to <{}>", email, e);
            }
        } else {
            LOGGER.warn("email-sender disabled — invite email not re-sent to <{}>", email);
        }

        // 10. Respond 200
        var responseBody = new JsonObject();
        responseBody.addProperty("message", "Invite resent successfully");
        res.setContent(responseBody);
        res.setStatusCode(HttpStatus.SC_OK);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private DbHelper db(JsonRequest req) {
        return new DbHelper(mclient, RequestOverrides.db(req, conf), RequestOverrides.usersCollection(req, conf), jsonSchemas);
    }

}
