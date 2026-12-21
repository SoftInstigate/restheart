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
 * Taken from Undertow 2.4.4.Final, io.undertow.attribute.RequestLineAttribute.
 * Changes:
 * - moved to the package org.restheart.ported.undertow.attribute
 * - readAttribute takes an org.restheart.exchange.Request in place of an HttpServerExchange
 * - writeAttribute removed: the attributes are read-only
 */
package org.restheart.ported.undertow.attribute;

import org.restheart.exchange.Request;

/**
 * The request line
 *
 * @author Stuart Douglas
 */
public class RequestLineAttribute implements ExchangeAttribute {

    public static final String REQUEST_LINE_SHORT = "%r";
    public static final String REQUEST_LINE = "%{REQUEST_LINE}";

    public static final ExchangeAttribute INSTANCE = new RequestLineAttribute();

    private RequestLineAttribute() {

    }

    @Override
    public String readAttribute(final Request<?> request) {
        StringBuilder sb = new StringBuilder()
                .append(request.getMethodName())
                .append(' ')
                .append(request.getURI());
        if (!request.getDecodedQueryString().isEmpty()) {
            sb.append('?');
            sb.append(request.getDecodedQueryString());
        }
        sb.append(' ')
                .append(request.getProtocol()).toString();
        return sb.toString();
    }

    @Override
    public String toString() {
        return REQUEST_LINE;
    }

    public static final class Builder implements ExchangeAttributeBuilder {

        @Override
        public String name() {
            return "Request line";
        }

        @Override
        public ExchangeAttribute build(final String token) {
            if (token.equals(REQUEST_LINE) || token.equals(REQUEST_LINE_SHORT)) {
                return RequestLineAttribute.INSTANCE;
            }
            return null;
        }

        @Override
        public int priority() {
            return 0;
        }
    }
}
