package org.restheart.accounts.util;

import java.util.Locale;

/**
 * The one way an email becomes a user id.
 *
 * <p>The email is the {@code _id} of a user, so it is stored trimmed and lowercase: the same person
 * is one account whatever the case they typed it in, or their OAuth provider returned it in.
 * {@code InviteService}, {@code ResendInviteService}, {@code RemoveMemberService} and
 * {@code UpdateMemberRoleService} already lowercased; sign-up, OAuth, password reset, email
 * verification and the invitation lookups now do the same, through this class.</p>
 */
public final class Emails {
    private Emails() {
    }

    /**
     * @param email an email as received, possibly with spaces or capitals
     * @return the email trimmed and lowercase, or {@code null} if it was {@code null}
     */
    public static String normalize(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }
}
