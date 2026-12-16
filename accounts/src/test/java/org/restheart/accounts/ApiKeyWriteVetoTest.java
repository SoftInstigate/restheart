package org.restheart.accounts;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Set;

import org.bson.BsonBoolean;
import org.bson.BsonDocument;
import org.bson.BsonString;
import org.junit.jupiter.api.Test;
import org.restheart.exchange.JsonRequest;
import org.restheart.security.JwtAccount;
import org.restheart.security.MongoRealmAccount;

import io.undertow.security.idm.Account;

/**
 * The veto that keeps an API key from writing through the services that act on the account and the
 * teams of its owner.
 */
class ApiKeyWriteVetoTest {
    private static final Account KEY = new MongoRealmAccount("db", "a@example.com", new char[0], Set.of("reader"),
            new BsonDocument("_id", new BsonString("a@example.com")).append("apiKey", BsonBoolean.TRUE));

    private static final Account TOKEN_OF_KEY = new JwtAccount("a@example.com", Set.of("reader"),
            "{\"sub\":\"a@example.com\",\"apiKey\":true}");

    private static final Account USER = new JwtAccount("a@example.com", Set.of("user"), "{\"sub\":\"a@example.com\"}");

    private static JsonRequest request(String service, Account account, boolean get, boolean options) {
        var req = mock(JsonRequest.class);
        when(req.isHandledBy(service)).thenReturn(true);
        when(req.getAuthenticatedAccount()).thenReturn(account);
        when(req.isGet()).thenReturn(get);
        when(req.isOptions()).thenReturn(options);
        return req;
    }

    @Test
    void aKeyAndTheTokenIssuedToItCannotWrite() {
        for (var service : Set.of("switchTeamService", "getTeamsService", "inviteService", "removeMemberService",
                "updateMemberRoleService", "teamService", "changePasswordService", "updateProfileService")) {
            assertTrue(AccountsInitializer.isApiKeyWrite(request(service, KEY, false, false)), service);
            assertTrue(AccountsInitializer.isApiKeyWrite(request(service, TOKEN_OF_KEY, false, false)), service);
        }
    }

    @Test
    void aKeyReads() {
        assertFalse(AccountsInitializer.isApiKeyWrite(request("getTeamsService", KEY, true, false)));
        assertFalse(AccountsInitializer.isApiKeyWrite(request("switchTeamService", KEY, false, true)));
    }

    @Test
    void theUserAndTheOtherServicesAreNotTouched() {
        assertFalse(AccountsInitializer.isApiKeyWrite(request("switchTeamService", USER, false, false)));
        assertFalse(AccountsInitializer.isApiKeyWrite(request("switchTeamService", null, false, false)));
        assertFalse(AccountsInitializer.isApiKeyWrite(request("mongo", KEY, false, false)));
    }
}
