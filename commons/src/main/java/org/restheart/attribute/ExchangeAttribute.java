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
 * Taken from Undertow 2.4.4.Final, io.undertow.attribute.ExchangeAttribute.
 * Changes:
 * - moved to the package org.restheart.attribute
 * - readAttribute takes an org.restheart.exchange.Request in place of an HttpServerExchange
 * - writeAttribute removed: the attributes are read-only
 */
package org.restheart.attribute;

import org.restheart.exchange.Request;

/**
 * Representation of a string attribute of a request.
 *
 *
 * @author Stuart Douglas
 */
public interface ExchangeAttribute {

    /**
     * Resolve the attribute from the request. This may return null if the attribute is not present.
     * @param request The request
     * @return The attribute
     */
    String readAttribute(Request<?> request);

    /**
     * The values of the attribute, for one that may have more than one: a variable whose value is a list, as the
     * roles of a user. A predicate that takes a list of values reads its arguments with this.
     *
     * @param request the request
     * @return the values; by default the one of {@link #readAttribute(Request)}, none if that is null
     */
    default java.util.List<String> readAttributeValues(final Request<?> request) {
        final var value = readAttribute(request);
        return value == null ? java.util.List.of() : java.util.List.of(value);
    }
}
