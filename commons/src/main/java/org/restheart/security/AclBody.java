/*-
 * ========================LICENSE_START=================================
 * restheart-security
 * %%
 * Copyright (C) 2018 - 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.security;

import java.util.function.Predicate;

import org.bson.BsonValue;
import org.restheart.exchange.BsonRequest;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.Request;


/**
 * The body an ACL predicate reads.
 *
 * <p>A {@code POST} on a collection with an array body writes several documents. A permission is
 * evaluated once per element of the array, with {@code @request.body} and the {@code bson-request-*}
 * predicates reading that element, and the request is authorized only if every element is: the
 * same answer as evaluating the permission on each single-document request (#847).
 * {@code bson-request-whitelist} and {@code mergeRequest} already treated the array element by
 * element; this makes the other body predicates and the {@code @request.body} variables agree.</p>
 *
 * <p>{@code bson-request-is-array()} and {@code bson-request-is-document()} read the whole body
 * instead, through {@link #whole(Request)}: they say what kind of write the request is.</p>
 */
public final class AclBody {
    /** The element of an array body a permission is being evaluated on. */
    private static final String ELEMENT = "restheart.commons.AclBody.element";

    private AclBody() {
    }

    /**
     * @return {@code true} for a {@code POST} on a collection whose body is a non-empty array: a
     *         permission is then evaluated on each element
     */
    public static boolean isBulkPost(Request<?> request) {
        if (!(request instanceof MongoRequest mreq) || !mreq.isPost() || !mreq.isCollection()) {
            return false;
        }
        var content = whole(request);
        return content != null && content.isArray() && !content.asArray().isEmpty();
    }

    /**
     * Evaluates {@code check} on the request, or, for a bulk {@link #isBulkPost(Request) POST},
     * once per element of the body, with that element as the body the predicates read.
     *
     * @return {@code true} if the request passes, for a bulk POST if every element passes
     */
    public static boolean allElements(Request<?> request, Predicate<Request<?>> check) {
        if (!isBulkPost(request)) {
            return check.test(request);
        }

        var exchange = request.getExchange();
        var previous = ((BsonValue) org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().get(ELEMENT));
        try {
            for (var element : whole(request).asArray()) {
                org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().put(ELEMENT, element);
                if (!check.test(request)) {
                    return false;
                }
            }
            return true;
        } finally {
            if (previous == null) {
                org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().remove(ELEMENT);
            } else {
                org.restheart.exchange.UndertowHttpExchange.of(exchange).attachments().put(ELEMENT, previous);
            }
        }
    }

    /**
     * @return the element being evaluated, during {@link #allElements(Request, Predicate)};
     *         otherwise {@code null}
     */
    public static BsonValue element(Request<?> request) {
        return request == null || request.getExchange() == null ? null : ((BsonValue) org.restheart.exchange.UndertowHttpExchange.of(request.getExchange()).attachments().get(ELEMENT));
    }

    /**
     * @return the body a predicate reads: the element being evaluated, or the whole body
     */
    public static BsonValue content(Request<?> request) {
        var element = element(request);
        return element != null ? element : whole(request);
    }

    /**
     * @return the whole body of the request, array or document, or {@code null} if it has none
     *         or is not a {@link BsonRequest}
     */
    public static BsonValue whole(Request<?> request) {
        if (request instanceof BsonRequest breq) {
            try {
                return breq.content();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }
}
