/*-
 * ========================LICENSE_START=================================
 * restheart-mongodb
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * =========================LICENSE_END==================================
 */
package org.restheart.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.restheart.http.InMemoryExchange;
import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;

import org.restheart.exchange.ByteArrayRequest;

public class TestVariablesInPredicate {
    private static ByteArrayRequest get(final String path) {
        final var request = ByteArrayRequest.init(new InMemoryExchange("GET", path, null));
        final var sc = new SecurityContext(request, null, status -> {
        }, () -> false);
        sc.authenticationComplete(new MongoRealmAccount("db", "user", "secret".toCharArray(), java.util.Set.of("user"), testUser()), "test", false);
        org.restheart.exchange.Exchange.securityContext(request.http(), sc);
        return request;
    }

    @Test
    public void testPredicate() {
        var raw = "path-template('/{tenant}/coll') and equals(@user.tenant, ${tenant})";
        var loader = this.getClass().getClassLoader();

        var mine = get("/softinstigate/coll");
        assertTrue(AclVarsInterpolator.interpolatePredicate(mine, raw, loader).resolve(mine), "predicate must resolve path /softinstigate/coll");

        var other = get("/foo/coll");
        assertFalse(AclVarsInterpolator.interpolatePredicate(other, raw, loader).resolve(other), "predicate must not resolve path /foo/coll");
    }

    private static BsonDocument testUser() {
        return BsonDocument.parse("{ '_id': { '$oid': '6012eea28ce0797803bd9d7a'}, 'tenant': 'softinstigate' }");
    }
}
