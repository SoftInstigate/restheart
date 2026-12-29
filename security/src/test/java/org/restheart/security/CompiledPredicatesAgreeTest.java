/*-
 * ========================LICENSE_START=================================
 * restheart-security
 * %%
 * Copyright (C) 2018 - 2026 SoftInstigate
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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;
import org.restheart.exchange.BsonRequest;
import org.restheart.exchange.Exchange;
import org.restheart.exchange.Request;
import org.restheart.http.InMemoryExchange;
import org.restheart.security.authorizers.FileAclPermission;

/**
 * A predicate is parsed once, with its variables read from the request as attributes (#890). Before, the values
 * of the variables were written in its text, and the text was parsed, at each request. The two ways must give the
 * same answer: here each predicate is evaluated in both, for several users and requests.
 */
class CompiledPredicatesAgreeTest {
    private static final ClassLoader LOADER = FileAclPermission.class.getClassLoader();

    private static final List<String> PREDICATES = List.of(
            "method(GET)",
            "path-prefix('/acme') and method(GET)",
            "path-template('/{tenant}/coll') and equals(@user.tenant, ${tenant})",
            "path-template('/users/{userid}') and equals(@user._id, ${userid})",
            "path-template('/{tenant}/coll') and in(value=${tenant}, array=@user.tenants)",
            "in(value=@user.tenant, array={'acme', 'other'})",
            "in(value=@user.tenant, array={'nobody'})",
            "equals(@user._id, 'bob')",
            "equals(@user.n, '5')",
            "equals(@user.profile.team, 'red')",
            "equals(@user.missing, 'x')",
            "equals(@user.missing, @user.alsoMissing)",
            "equals(@user.active, 'true')",
            "equals(@qparams['pagesize'], '20')",
            "equals(@qparams['missing'], '20')",
            "method(POST) and equals(@request.body.amount, '5000')",
            "equals(@request.body.owner, @user._id)",
            "equals(@request.body.nested.level, 'two')",
            "bson-request-prop-equals(key=owner, value=@user._id)",
            "bson-request-contains(owner, amount)",
            "bson-request-whitelist(owner, amount, tags, nested)",
            "bson-request-array-contains(key=tags, values={'a'})",
            "bson-request-array-is-subset(key=tags, values={'a', 'b', 'c'})",
            "path-prefix(@user.home)",
            "path-prefix(path={@user.home, '/public'})",
            "path(@user.home)",
            "method(@user.verb)",
            "qparams-whitelist(@user.allowed)",
            "qparams-contain(@user.allowed)",
            "qparams-size(@user.one)",
            "regex(pattern=@user.pattern, value=%{REQUEST_URL})",
            "contains(value=%{REQUEST_URL}, search=@user.tenant)",
            "path-prefix('/acme') and not equals(@user.tenant, 'other')",
            "(equals(@user.tenant, 'x') or equals(@user.tenant, 'acme')) and method(GET)",
            "gte(@user.n, '3')",
            "lte(@user.n, '3')",
            "exists(@user.tenant)",
            "equals('a literal @ sign', 'a literal @ sign')",
            "equals(@unknown, '@unknown')");

    /**
     * Predicates that could not be used before: a list written in the text as the value of a named argument,
     * {@code array={'acme','other'}}, is not accepted by the parser. A variable that is a list is now read as one.
     */
    private static final Set<String> NOW_PARSED = Set.of("path-template('/{tenant}/coll') and in(value=${tenant}, array=@user.tenants)");

    private static final List<Supplier<Account>> ACCOUNTS = List.of(
            () -> null,
            () -> new MongoRealmAccount("db", "bob", "secret".toCharArray(), Set.of("user"), BsonDocument.parse("""
                    { "_id": "bob", "tenant": "acme", "tenants": ["acme", "other"], "n": 5, "active": true, "profile": { "team": "red" },
                      "home": "/acme", "verb": "GET", "allowed": ["pagesize", "page"], "one": 1, "pattern": "^/acme/.*" }
                    """)),
            () -> new MongoRealmAccount("db", "eve", "secret".toCharArray(), Set.of("user"), BsonDocument.parse("""
                    { "_id": "eve", "tenant": "other", "tenants": [], "n": 2, "active": false, "profile": { "team": "blue" },
                      "home": "/other", "verb": "POST", "allowed": ["x"], "one": 2, "pattern": "^/other$" }
                    """)),
            () -> new JwtAccount("bob", Set.of("user"), "{\"sub\":\"bob\",\"tenant\":\"acme\",\"n\":5}"));

    private record Call(String method, String uri, String body) {
    }

    private static final List<Call> CALLS = List.of(
            new Call("GET", "/acme/coll?pagesize=20", null),
            new Call("GET", "/other/coll", null),
            new Call("GET", "/users/bob", null),
            new Call("GET", "/public", null),
            new Call("POST", "/acme/coll", "{ \"amount\": 5000, \"owner\": \"bob\", \"tags\": [\"a\", \"b\"], \"nested\": { \"level\": \"two\" } }"),
            new Call("POST", "/other/coll", "{ \"amount\": 1, \"owner\": \"eve\", \"tags\": [\"z\"] }"));

    private static Request<?> request(final Call call, final Account account) {
        final var exchange = new InMemoryExchange(call.method(), call.uri(), call.body() == null ? null : call.body().getBytes(StandardCharsets.UTF_8));
        if (call.body() != null) {
            exchange.requestHeaders().set("Content-Type", "application/json");
        }
        final var request = BsonRequest.init(exchange);
        if (account != null) {
            final var sc = new SecurityContext(request, null, status -> {
            }, () -> false);
            sc.authenticationComplete(account, "test", false);
            Exchange.securityContext(exchange, sc);
        }
        return request;
    }

    private static String answer(final java.util.concurrent.Callable<Boolean> evaluation) {
        try {
            return Boolean.toString(evaluation.call());
        } catch (final Throwable t) {
            return "error";
        }
    }

    @Test
    void thePredicateParsedOnceAnswersAsTheOneParsedAtEachRequest() {
        final var differences = new ArrayList<String>();
        int compared = 0;
        for (final var predicate : PREDICATES) {
            for (int a = 0;a < ACCOUNTS.size();a++) {
                for (final var call : CALLS) {
                    final var account = ACCOUNTS.get(a);
                    final var before = answer(() -> AclVarsInterpolator.interpolatePredicateByText(request(call, account.get()), predicate, LOADER).resolve(request(call, account.get())));
                    final var after = answer(() -> {
                        final var request = request(call, account.get());
                        return AclVarsInterpolator.interpolatePredicate(request, predicate, LOADER).resolve(request);
                    });
                    compared++;
                    if (NOW_PARSED.contains(predicate) && before.equals("error")) {
                        // the text with the values in it did not parse; the predicate with the variable does
                        assertEquals(false, after.equals("error"), predicate);
                        continue;
                    }
                    if (!before.equals(after)) {
                        differences.add(predicate + " | account " + a + " | " + call.method() + " " + call.uri() + " | before " + before + ", now " + after);
                    }
                }
            }
        }
        assertEquals(List.of(), differences, differences.size() + " of " + compared + " answers differ:\n" + String.join("\n", differences));
    }
}
