package org.restheart.accounts;

import org.restheart.accounts.util.Emails;
import java.util.List;

import org.restheart.plugins.accounts.AccountsConfigData;
import org.restheart.accounts.util.AppRoles;
import org.restheart.accounts.util.Errors;
import org.restheart.accounts.util.RequestOverrides;
import org.restheart.exchange.JsonRequest;
import org.restheart.exchange.JsonResponse;
import org.restheart.plugins.Inject;
import org.restheart.plugins.JsonService;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.security.ACLRegistry;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * PATCH /auth/member-role
 *
 * <p>Updates the org-level role of a member within the caller's active team.
 * The caller must hold the {@code <ownershipRole>} or {@code admin} role.
 *
 * <p>Accepted roles for the target are the configured {@code member-role-name} or
 * {@code "admin"}. Promoting to the ownership role is not supported via this
 * endpoint (ownership transfer is a separate concern).
 *
 * <p>Expected body:
 * <pre>{@code
 * { "email": "member@example.com", "role": "admin" }
 * }</pre>
 *
 * <p>Since 9.19.0 the body may carry {@code appRoles}, the member's application roles in the
 * team, which replace the ones it has; {@code []} removes them. {@code role} and {@code appRoles}
 * are each optional, but at least one is required:
 * <pre>{@code
 * { "email": "member@example.com", "appRoles": ["manager", "reviewer"] }
 * }</pre>
 *
 * <p>This endpoint can be disabled via {@code accountsConfig.membership-endpoints-enabled: false}.
 */
@RegisterPlugin(
        name = "updateMemberRoleService",
        description = "PATCH /auth/member-role — updates a member's org-level role",
        defaultURI = "/auth/member-role",
        secure = true,
        enabledByDefault = false)
public class UpdateMemberRoleService implements JsonService {

    private static final Logger LOGGER = LoggerFactory.getLogger(UpdateMemberRoleService.class);

    @Inject("acl-registry")
    private ACLRegistry aclRegistry;

    @Inject("accountsConfig")
    private AccountsConfigData conf;

    @Inject("accountsService")
    private AccountsService accountsService;

    @OnInit
    public void onInit() {
        if (conf.membershipEndpointsEnabled()) {
            aclRegistry.registerAllow(r ->
                    r.getPath().equals("/auth/member-role") && (r.isPatch() || r.isOptions()));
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

        if (!req.isPatch()) {
            res.setStatusCode(HttpStatus.SC_METHOD_NOT_ALLOWED);
            return;
        }

        // 1. Authenticated caller
        var account = req.getAuthenticatedAccount();
        var callerEmail = account.getPrincipal().getName();

        // 2. Verify caller has owner role in active team
        var membershipProvider = accountsService.getMembershipProvider(req);
        var membership = membershipProvider.activeMembership(callerEmail);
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

        // 3. Validate body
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
        var hasRole = jo.has("role") && !jo.get("role").isJsonNull();
        var hasAppRoles = jo.has(AppRoles.FIELD) && !jo.get(AppRoles.FIELD).isJsonNull();
        if (!hasRole && !hasAppRoles) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST, "role or " + AppRoles.FIELD + " is required");
            return;
        }
        var targetEmail = Emails.normalize(jo.get("email").getAsString());
        var newRole = hasRole ? jo.get("role").getAsString().trim().toLowerCase() : null;

        // 4. Validate requested role — only memberRoleName or ownershipRole are accepted
        var memberRoleName = conf.memberRoleName();
        if (newRole != null && !memberRoleName.equals(newRole) && !ownershipRole.equals(newRole)) {
            Errors.error(res, HttpStatus.SC_BAD_REQUEST,
                    "role must be '" + memberRoleName + "' or '" + ownershipRole + "'");
            return;
        }

        List<String> newAppRoles = null;
        if (hasAppRoles) {
            try {
                newAppRoles = AppRoles.parse(jo.get(AppRoles.FIELD), ownershipRole, memberRoleName);
            } catch (IllegalArgumentException e) {
                Errors.error(res, HttpStatus.SC_BAD_REQUEST, e.getMessage());
                return;
            }
        }

        // 5. Target must be a member of the caller's team
        if (!membershipProvider.isMember(targetEmail, callerTeam)) {
            Errors.error(res, HttpStatus.SC_NOT_FOUND, "User is not a member of this team");
            return;
        }

        // 6. Update role and application roles
        if (newRole != null) {
            membershipProvider.updateMemberRole(targetEmail, callerTeam, newRole);

            LOGGER.info("Role of <{}> in team {} updated to '{}' by <{}>",
                    targetEmail, callerTeam, newRole, callerEmail);
        }

        if (newAppRoles != null) {
            membershipProvider.updateMemberAppRoles(targetEmail, callerTeam, newAppRoles);

            LOGGER.info("appRoles of <{}> in team {} set to {} by <{}>",
                    targetEmail, callerTeam, newAppRoles, callerEmail);
        }
        res.setStatusCode(HttpStatus.SC_OK);
    }
}
