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
package org.restheart.security.predicates;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.PipelineInfo;
import org.restheart.exchange.PipelineInfo.PIPELINE_TYPE;
import org.restheart.exchange.Request;
import org.restheart.plugins.RegisterPlugin.MATCH_POLICY;
import org.restheart.security.AclBody;
import org.restheart.security.AclVarsInterpolator;
import org.restheart.security.utils.MongoUtils;
import org.restheart.utils.BsonUtils;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.HttpString;

/**
 * A bulk POST is authorized if every element of the array is, each read as the body (#847).
 */
public class BulkPostPredicatesTest {
    private static final ClassLoader CL = MongoUtils.class.getClassLoader();

    /** What MongoAclPermission does: interpolate and resolve the predicate, per element on a bulk POST. */
    private static boolean authorized(String predicate, HttpServerExchange exchange) {
        var request = Request.of(exchange);
        return AclBody.allElements(request,
                r -> AclVarsInterpolator.interpolatePredicate(r, predicate, CL).resolve(r.getExchange()));
    }

    private static HttpServerExchange request(String method, String path, String content) {
        var exchange = new HttpServerExchange();
        exchange.setRequestMethod(HttpString.tryFromString(method));
        exchange.setRequestPath(path);
        exchange.setRelativePath(path);
        Request.setPipelineInfo(exchange, new PipelineInfo(PIPELINE_TYPE.SERVICE, "/", MATCH_POLICY.PREFIX, "mongo"));
        var mreq = MongoRequest.init(exchange, "/", "*");
        mreq.setContent(BsonUtils.parse(content));
        return exchange;
    }

    private static HttpServerExchange post(String content) {
        return request("POST", "/db/comments", content);
    }

    @Test
    public void theRequestIsABulkPostOnlyForAnArrayPostedToACollection() {
        assertTrue(AclBody.isBulkPost(Request.of(post("[{'team': 'a'}, {'team': 'a'}]"))));
        assertFalse(AclBody.isBulkPost(Request.of(post("{'team': 'a'}"))), "a single document");
        assertFalse(AclBody.isBulkPost(Request.of(post("[]"))), "an empty array is evaluated as it is");
        assertFalse(AclBody.isBulkPost(Request.of(request("PATCH", "/db/comments/x", "[{'$set': {'a': 1}}]"))),
                "a PATCH with an array is an update pipeline, not several documents");
    }

    @Test
    public void requestBodyVariablesReadEachElement() {
        var predicate = "equals(@request.body.team, 'a')";

        assertTrue(authorized(predicate, post("{'team': 'a'}")), "a single document, as before");
        assertTrue(authorized(predicate, post("[{'team': 'a'}, {'team': 'a'}]")), "every element passes");
        assertFalse(authorized(predicate, post("[{'team': 'a'}, {'team': 'b'}]")), "one element fails, the request fails");
        assertFalse(authorized(predicate, post("[{'team': 'a'}, {'other': 'a'}]")), "an element without the property fails");
    }

    @Test
    public void bsonRequestPredicatesReadEachElement() {
        assertTrue(authorized("bson-request-prop-equals(key=team, value='\"a\"')", post("[{'team': 'a'}, {'team': 'a'}]")));
        assertFalse(authorized("bson-request-prop-equals(key=team, value='\"a\"')", post("[{'team': 'a'}, {'team': 'b'}]")));

        assertTrue(authorized("bson-request-contains(team)", post("[{'team': 'a'}, {'team': 'b'}]")));
        assertFalse(authorized("bson-request-contains(team)", post("[{'team': 'a'}, {'x': 1}]")));

        assertTrue(authorized("bson-request-blacklist(author)", post("[{'team': 'a'}, {'team': 'b'}]")));
        assertFalse(authorized("bson-request-blacklist(author)", post("[{'team': 'a'}, {'author': 'me'}]")));

        assertTrue(authorized("bson-request-whitelist(team, body)", post("[{'team': 'a'}, {'body': 'x'}]")));
        assertFalse(authorized("bson-request-whitelist(team, body)", post("[{'team': 'a'}, {'author': 'me'}]")));
    }

    @Test
    public void isArrayAndIsDocumentReadTheWholeBody() {
        var bulk = post("[{'team': 'a'}, {'team': 'a'}]");
        var single = post("{'team': 'a'}");

        // also while the permission is evaluated element by element
        assertTrue(authorized("bson-request-is-array()", bulk));
        assertFalse(authorized("bson-request-is-document()", bulk));
        assertFalse(authorized("equals(@request.body.team, 'a') and not bson-request-is-array()", bulk),
                "a rule can refuse bulk writes explicitly");

        assertFalse(authorized("bson-request-is-array()", single));
        assertTrue(authorized("bson-request-is-document()", single));
        assertTrue(authorized("equals(@request.body.team, 'a') and not bson-request-is-array()", single));
    }

    @Test
    public void theElementIsDetachedAfterTheEvaluation() {
        var bulk = post("[{'team': 'a'}, {'team': 'b'}]");
        authorized("equals(@request.body.team, 'a')", bulk);

        var request = Request.of(bulk);
        assertNull(AclBody.element(request));
        assertEquals(2, AclBody.content(request).asArray().size(), "the body is the whole array again");
    }
}
