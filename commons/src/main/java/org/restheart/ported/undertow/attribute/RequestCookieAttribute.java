/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2014 Red Hat, Inc., and individual contributors
 * as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

/*
 * Modified by SoftInstigate for RESTHeart.
 * Taken from Undertow 2.4.4.Final, io.undertow.attribute.RequestCookieAttribute.
 * Changes:
 * - moved to the package org.restheart.ported.undertow.attribute
 * - readAttribute takes an org.restheart.exchange.Request in place of an HttpServerExchange
 * - writeAttribute removed: the attributes are read-only
 * - reads the cookie with Request.getCookie(String) in place of iterating the cookies of the Undertow exchange
 */
package org.restheart.ported.undertow.attribute;

import org.restheart.exchange.Request;

/**
 * A request cookie
 * @author <a href="mailto:ropalka@redhat.com">Richard Opalka</a>
 */
public class RequestCookieAttribute implements ExchangeAttribute {

    private static final String TOKEN_PREFIX = "%{req-cookie,";

    private final String cookieName;

    public RequestCookieAttribute(final String cookieName) {
        this.cookieName = cookieName;
    }

    @Override
    public String readAttribute(final Request<?> request) {
        var cookie = request.getCookie(cookieName);
        return cookie == null ? null : cookie.getValue();
    }

    @Override
    public String toString() {
        return TOKEN_PREFIX + cookieName + "}";
    }

    public static final class Builder implements ExchangeAttributeBuilder {

        @Override
        public String name() {
            return "Request cookie";
        }

        @Override
        public ExchangeAttribute build(final String token) {
            if (token.startsWith(TOKEN_PREFIX) && token.endsWith("}")) {
                final String cookieName = token.substring(TOKEN_PREFIX.length(), token.length() - 1);
                return new RequestCookieAttribute(cookieName);
            }
            return null;
        }

        @Override
        public int priority() {
            return 0;
        }
    }
}
