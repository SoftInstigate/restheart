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
 * Predicates with variables, each evaluated for several users and requests: a variable in an argument that
 * compares values, in one that takes fixed text, a list, a variable with no value, a request with no user. The
 * answers were checked, when variables became attributes read from the request (#890), against those of the
 * predicate whose text was written again with the values and parsed at each request.
 */
class PredicatesWithVariablesTest {
    private static final ClassLoader LOADER = FileAclPermission.class.getClassLoader();

    /**
     * A predicate and its answers: a letter for each user and request, in the order of {@link #ACCOUNTS} and, for
     * each of them, of {@link #CALLS}. T if it holds, F if it does not, E if it cannot be evaluated.
     */
    private record Expected(String predicate, String answers) {
    }

    private static final List<Expected> EXPECTED = List.of(
            new Expected("method(GET)",
                    "TTTTFFTTTTFFTTTTFFTTTTFF"),
            new Expected("path-prefix('/acme') and method(GET)",
                    "TFFFFFTFFFFFTFFFFFTFFFFF"),
            new Expected("path-template('/{tenant}/coll') and equals(@user.tenant, ${tenant})",
                    "FFFFFFTFFFTFFTFFFTTFFFTF"),
            new Expected("path-template('/users/{userid}') and equals(@user._id, ${userid})",
                    "FFFFFFFFTFFFFFFFFFFFFFFF"),
            new Expected("path-template('/{tenant}/coll') and in(value=${tenant}, array=@user.tenants)",
                    "FFFFFFTTFFTTFFFFFFFFFFFF"),
            new Expected("in(value=@user.tenant, array={'acme', 'other'})",
                    "FFFFFFTTTTTTTTTTTTTTTTTT"),
            new Expected("in(value=@user.tenant, array={'nobody'})",
                    "FFFFFFFFFFFFFFFFFFFFFFFF"),
            new Expected("equals(@user._id, 'bob')",
                    "FFFFFFTTTTTTFFFFFFFFFFFF"),
            new Expected("equals(@user.n, '5')",
                    "FFFFFFTTTTTTFFFFFFFFFFFF"),
            new Expected("equals(@user.profile.team, 'red')",
                    "FFFFFFTTTTTTFFFFFFFFFFFF"),
            new Expected("equals(@user.missing, 'x')",
                    "FFFFFFFFFFFFFFFFFFFFFFFF"),
            new Expected("equals(@user.missing, @user.alsoMissing)",
                    "FFFFFFFFFFFFFFFFFFFFFFFF"),
            new Expected("equals(@user.active, 'true')",
                    "FFFFFFTTTTTTFFFFFFFFFFFF"),
            new Expected("equals(@qparams['pagesize'], '20')",
                    "TFFFFFTFFFFFTFFFFFTFFFFF"),
            new Expected("equals(@qparams['missing'], '20')",
                    "FFFFFFFFFFFFFFFFFFFFFFFF"),
            new Expected("method(POST) and equals(@request.body.amount, '5000')",
                    "FFFFTFFFFFTFFFFFTFFFFFTF"),
            new Expected("equals(@request.body.owner, @user._id)",
                    "FFFFFFFFFFTFFFFFFTFFFFFF"),
            new Expected("equals(@request.body.nested.level, 'two')",
                    "FFFFTFFFFFTFFFFFTFFFFFTF"),
            new Expected("bson-request-prop-equals(key=owner, value=@user._id)",
                    "FFFFEEFFFFEEFFFFEEFFFFEE"),
            new Expected("bson-request-contains(owner, amount)",
                    "FFFFTTFFFFTTFFFFTTFFFFTT"),
            new Expected("bson-request-whitelist(owner, amount, tags, nested)",
                    "TTTTTTTTTTTTTTTTTTTTTTTT"),
            new Expected("bson-request-array-contains(key=tags, values={'a'})",
                    "EEEEEEEEEEEEEEEEEEEEEEEE"),
            new Expected("bson-request-array-is-subset(key=tags, values={'a', 'b', 'c'})",
                    "EEEEEEEEEEEEEEEEEEEEEEEE"),
            new Expected("path-prefix(@user.home)",
                    "FFFFFFTFFFTFFTFFFTFFFFFF"),
            new Expected("path-prefix(path={@user.home, '/public'})",
                    "FFFTFFTFFTTFFTFTFTFFFTFF"),
            new Expected("path(@user.home)",
                    "FFFFFFFFFFFFFFFFFFFFFFFF"),
            new Expected("method(@user.verb)",
                    "FFFFFFTTTTFFFFFFTTFFFFFF"),
            new Expected("qparams-whitelist(@user.allowed)",
                    "FTTTTTTTTTTTFTTTTTFTTTTT"),
            new Expected("qparams-contain(@user.allowed)",
                    "FFFFFFFFFFFFFFFFFFFFFFFF"),
            new Expected("qparams-size(@user.one)",
                    "EEEEEETFFFFFFFFFFFEEEEEE"),
            new Expected("regex(pattern=@user.pattern, value=%{REQUEST_URL})",
                    "FFFFFFTFFFTFFFFFFFFFFFFF"),
            new Expected("contains(value=%{REQUEST_URL}, search=@user.tenant)",
                    "FFFFFFTFFFTFFTFFFTTFFFTF"),
            new Expected("path-prefix('/acme') and not equals(@user.tenant, 'other')",
                    "TFFFTFTFFFTFFFFFFFTFFFTF"),
            new Expected("(equals(@user.tenant, 'x') or equals(@user.tenant, 'acme')) and method(GET)",
                    "FFFFFFTTTTFFFFFFFFTTTTFF"),
            new Expected("gte(@user.n, '3')",
                    "FFFFFFTTTTTTFFFFFFTTTTTT"),
            new Expected("lte(@user.n, '3')",
                    "FFFFFFFFFFFFTTTTTTFFFFFF"),
            new Expected("exists(@user.tenant)",
                    "TTTTTTTTTTTTTTTTTTTTTTTT"),
            new Expected("equals('a literal @ sign', 'a literal @ sign')",
                    "TTTTTTTTTTTTTTTTTTTTTTTT"),
            new Expected("equals(@unknown, '@unknown')",
                    "TTTTTTTTTTTTTTTTTTTTTTTT"));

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

    private static char answer(final java.util.concurrent.Callable<Boolean> evaluation) {
        try {
            return evaluation.call() ? 'T' : 'F';
        } catch (final Throwable t) {
            return 'E';
        }
    }

    @Test
    void eachPredicateAnswersAsExpectedForEachUserAndRequest() {
        final var wrong = new ArrayList<String>();
        for (final var expected : EXPECTED) {
            final var answers = new StringBuilder();
            for (final var account : ACCOUNTS) {
                for (final var call : CALLS) {
                    answers.append(answer(() -> {
                        final var request = request(call, account.get());
                        return AclVarsInterpolator.interpolatePredicate(request, expected.predicate(), LOADER).resolve(request);
                    }));
                }
            }
            if (!expected.answers().equals(answers.toString())) {
                wrong.add(expected.predicate() + "\n    expected " + expected.answers() + "\n    was      " + answers);
            }
        }
        assertEquals(List.of(), wrong, String.join("\n", wrong));
    }
}
