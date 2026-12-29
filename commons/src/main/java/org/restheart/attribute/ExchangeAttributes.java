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
 * Taken from Undertow 2.4.4.Final, io.undertow.attribute.ExchangeAttributes.
 * Changes:
 * - moved to the package org.restheart.attribute
 * - parser() no longer takes a ClassLoader
 * - requestHeader takes the header name as a String in place of an HttpString
 * - resolve takes an org.restheart.exchange.Request in place of an HttpServerExchange
 * - the factory methods of the attributes that are not taken removed: cookie, bytesSent, remoteObfuscatedIp, responseCode, responseReasonPhrase, responseHeader, transportProtocol, threadName, authenticationType
 */
package org.restheart.attribute;

import org.restheart.exchange.Request;

import java.util.Arrays;
import java.util.Collections;

/**
 * Utility class for retrieving request attributes
 *
 * @author Stuart Douglas
 */
public class ExchangeAttributes {

    public static ExchangeAttributeParser parser() {
        return new ExchangeAttributeParser(Collections.<ExchangeAttributeWrapper>emptyList());
    }

    /**
     * @param more attributes of whoever parses, recognised before those of the language
     * @return a parser of attributes that knows them too
     */
    public static ExchangeAttributeParser parser(final java.util.List<ExchangeAttributeBuilder> more) {
        return new ExchangeAttributeParser(Collections.<ExchangeAttributeWrapper>emptyList(), more);
    }

    /**
     * @param more attributes of whoever parses, recognised before those of the language
     * @param wrappers what wraps each attribute that is parsed
     * @return a parser of attributes that knows them too
     */
    public static ExchangeAttributeParser parser(final java.util.List<ExchangeAttributeBuilder> more, final ExchangeAttributeWrapper... wrappers) {
        return new ExchangeAttributeParser(Arrays.asList(wrappers), more);
    }

    public static ExchangeAttributeParser parser(ExchangeAttributeWrapper... wrappers) {
        return new ExchangeAttributeParser(Arrays.asList(wrappers));
    }

    public static ExchangeAttribute dateTime() {
        return DateTimeAttribute.INSTANCE;
    }

    public static ExchangeAttribute localIp() {
        return LocalIPAttribute.INSTANCE;
    }

    public static ExchangeAttribute localPort() {
        return LocalPortAttribute.INSTANCE;
    }

    public static ExchangeAttribute localServerName() {
        return LocalServerNameAttribute.INSTANCE;
    }

    public static ExchangeAttribute queryString() {
        return QueryStringAttribute.INSTANCE;
    }

    public static ExchangeAttribute relativePath() {
        return RelativePathAttribute.INSTANCE;
    }

    public static ExchangeAttribute remoteIp() {
        return RemoteIPAttribute.INSTANCE;
    }

    public static ExchangeAttribute remoteUser() {
        return RemoteUserAttribute.INSTANCE;
    }

    public static ExchangeAttribute requestHeader(final String header) {
        return new RequestHeaderAttribute(header);
    }

    public static ExchangeAttribute requestList() {
        return RequestLineAttribute.INSTANCE;
    }

    public static ExchangeAttribute requestMethod() {
        return RequestMethodAttribute.INSTANCE;
    }

    public static ExchangeAttribute requestProtocol() {
        return RequestProtocolAttribute.INSTANCE;
    }

    public static ExchangeAttribute requestURL() {
        return RequestURLAttribute.INSTANCE;
    }

    public static ExchangeAttribute constant(String value) {
        return new ConstantExchangeAttribute(value);
    }

    public static String resolve(final Request<?> request, final ExchangeAttribute[] attributes) {
        final StringBuilder result = new StringBuilder();
        for (int i = 0;i < attributes.length;++i) {
            final String str = attributes[i].readAttribute(request);
            if (str != null) {
                result.append(str);
            }
        }
        return result.toString();
    }

    private ExchangeAttributes() {

    }

}
