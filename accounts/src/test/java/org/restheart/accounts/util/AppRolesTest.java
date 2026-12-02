package org.restheart.accounts.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonString;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonParser;

/**
 * {@code appRoles}: free names, except those that would make {@code @teams.<name>} ambiguous (#833).
 */
class AppRolesTest {
    private static List<String> parse(String json) {
        return AppRoles.parse(JsonParser.parseString(json), "owner", "member");
    }

    @Test
    void namesAreTrimmedKeptInTheirCaseAndDeduplicated() {
        assertEquals(List.of("Manager", "billing-contact"), parse("[\" Manager \", \"billing-contact\", \"Manager\"]"));
    }

    @Test
    void anEmptyArrayRemovesThemAll() {
        assertEquals(List.of(), parse("[]"));
    }

    @Test
    void theValueMustBeAnArrayOfStrings() {
        assertThrows(IllegalArgumentException.class, () -> parse("\"manager\""));
        assertThrows(IllegalArgumentException.class, () -> parse("[1]"));
        assertThrows(IllegalArgumentException.class, () -> parse("[{\"a\": 1}]"));
    }

    @Test
    void aNameIsNotBlankHasNoDotAndDoesNotStartWithDollar() {
        assertThrows(IllegalArgumentException.class, () -> parse("[\" \"]"));
        assertThrows(IllegalArgumentException.class, () -> parse("[\"project.manager\"]"));
        assertThrows(IllegalArgumentException.class, () -> parse("[\"$manager\"]"));
    }

    @Test
    void theIdAndTheMembershipRolesAreReserved() {
        assertThrows(IllegalArgumentException.class, () -> parse("[\"_id\"]"));
        assertThrows(IllegalArgumentException.class, () -> parse("[\"owner\"]"));
        assertThrows(IllegalArgumentException.class, () -> parse("[\"member\"]"));
    }

    @Test
    void aDocumentWithoutTheFieldHasNone() {
        assertEquals(List.of(), AppRoles.of(new BsonDocument("role", new BsonString("member"))));
        assertEquals(List.of(), AppRoles.of(new BsonDocument("appRoles", new BsonString("manager"))));
        assertEquals(List.of(), AppRoles.of(null));
    }

    @Test
    void aDocumentGivesItsStringsInOrder() {
        var doc = new BsonDocument("appRoles", new BsonArray(List.of(new BsonString("manager"), new BsonInt32(1), new BsonString("reviewer"))));

        assertEquals(List.of("manager", "reviewer"), AppRoles.of(doc));
    }

    /** @teams.licensed lists the teams with a seat licence (since 9.20.0): no application role can be called so. */
    @org.junit.jupiter.api.Test
    void licensedIsReserved() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> AppRoles.parse(com.google.gson.JsonParser.parseString("[\"licensed\"]"), "owner", "member"));
    }
}
