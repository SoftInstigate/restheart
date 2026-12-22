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
import org.restheart.predicate.PredicateParser;

public class TestVariablesInPredicate {
    @Test
    public void testPredicate() {
        var raw = "path-template('/{tenant}/coll') and equals(@user.tenant, ${tenant})";
        var interpolated = AclVarsInterpolator.interpolatePredicate(raw, "@user.", testUser());

        // System.out.println("raw predicate " + raw);
        // System.out.println("interpolated predicate " + interpolated);

        var p = PredicateParser.parse(interpolated, this.getClass().getClassLoader());

        var exchange = ByteArrayRequest.init(new InMemoryExchange("GET", "/softinstigate/coll", null));
        var result = p.resolve(exchange);

        assertTrue(result, "predicate must resolve path /softinstigate/coll");

        var exchange2 = ByteArrayRequest.init(new InMemoryExchange("GET", "/foo/coll", null));
        var result2 = p.resolve(exchange2);

        assertFalse(result2, "predicate must not resolve path /foo/coll");
    }

    private BsonDocument testUser() {
        return BsonDocument.parse("{ '_id': { '$oid': '6012eea28ce0797803bd9d7a'}, 'tenant': 'softinstigate' }");
    }
}
