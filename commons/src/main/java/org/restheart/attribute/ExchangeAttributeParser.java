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
 * Taken from Undertow 2.4.4.Final, io.undertow.attribute.ExchangeAttributeParser.
 * Changes:
 * - moved to the package org.restheart.attribute
 * - the attributes are a fixed list of 20, the ones that describe the request, in place of the ServiceLoader lookup of ExchangeAttributeBuilder: the constructor no longer takes a ClassLoader
 * - UndertowMessages.mismatchedBraces(), a RuntimeException, replaced by an IllegalArgumentException with the same text, without the UT000057 code
 * - UndertowLogger.unknownVariable() replaced by an SLF4J error with the same text
 */
package org.restheart.attribute;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Attribute parser for exchange attributes. This builds an attribute from a string definition.
 * <p>
 * The token types are a fixed list: see the note on the changes above.
 *
 * @author Stuart Douglas
 * @see ExchangeAttributes#parser()
 */
public class ExchangeAttributeParser {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExchangeAttributeParser.class);

    /** The attributes of the language. Undertow finds them with a ServiceLoader; here the list is fixed. */
    private static final List<ExchangeAttributeBuilder> BUILDERS = List.of(
            new RelativePathAttribute.Builder(),
            new RequestPathAttribute.Builder(),
            new RequestURLAttribute.Builder(),
            new QueryStringAttribute.Builder(),
            new QueryParameterAttribute.Builder(),
            new RequestHeaderAttribute.Builder(),
            new RequestMethodAttribute.Builder(),
            new RequestProtocolAttribute.Builder(),
            new RequestSchemeAttribute.Builder(),
            new HostAndPortAttribute.Builder(),
            new RemoteIPAttribute.Builder(),
            new RemoteUserAttribute.Builder(),
            new RequestCookieAttribute.Builder(),
            new SecureExchangeAttribute.Builder(),
            new RequestLineAttribute.Builder(),
            new LocalIPAttribute.Builder(),
            new LocalPortAttribute.Builder(),
            new LocalServerNameAttribute.Builder(),
            new DateTimeAttribute.Builder(),
            new PredicateContextAttribute.Builder());

    private final List<ExchangeAttributeBuilder> builders;
    private final List<ExchangeAttributeWrapper> wrappers;

    ExchangeAttributeParser(List<ExchangeAttributeWrapper> wrappers) {
        this(wrappers, Collections.emptyList());
    }

    /**
     * @param wrappers what wraps each attribute
     * @param more attributes of whoever parses, asked before those of the language: the variables of a predicate
     */
    ExchangeAttributeParser(List<ExchangeAttributeWrapper> wrappers, List<ExchangeAttributeBuilder> more) {
        this.wrappers = wrappers;
        final List<ExchangeAttributeBuilder> builders = new ArrayList<>(more);
        builders.addAll(BUILDERS);
        //sort with highest priority first
        Collections.sort(builders, new Comparator<ExchangeAttributeBuilder>() {
            @Override
            public int compare(ExchangeAttributeBuilder o1, ExchangeAttributeBuilder o2) {
                return Integer.compare(o2.priority(), o1.priority());
            }
        });
        this.builders = Collections.unmodifiableList(builders);

    }

    /**
     * Parses the provided value string, and turns it into a list of exchange attributes.
     * <p>
     * Tokens are created according to the following rules:
     * <p>
     * %a - % followed by single character. %% is an escape for a literal %
     * %{.*}a? - % plus curly braces with any amount of content inside, followed by an optional character
     * ${.*} - $ followed by a curly braces to reference an item from the predicate context
     *
     * @param valueString
     * @return
     */
    public ExchangeAttribute parse(final String valueString) {
        final List<ExchangeAttribute> attributes = new ArrayList<>();
        int pos = 0;
        int state = 0; //0 = literal, 1 = %, 2 = %{, 3 = $, 4 = ${
        int braceDepth = 0; // Track the depth of curly braces
        for (int i = 0;i < valueString.length();++i) {
            char c = valueString.charAt(i);
            switch (state) {
                case 0: {
                    if (c == '%' || c == '$') {
                        if (pos != i) {
                            attributes.add(wrap(parseSingleToken(valueString.substring(pos, i))));
                            pos = i;
                        }
                        if (c == '%') {
                            state = 1;
                        } else {
                            state = 3;
                        }
                    }
                    break;
                }
                case 1: {
                    if (c == '{') {
                        state = 2;
                        braceDepth++;
                    } else if (c == '%') {
                        //literal percent
                        attributes.add(wrap(new ConstantExchangeAttribute("%")));
                        pos = i + 1;
                        state = 0;
                    } else {
                        attributes.add(wrap(parseSingleToken(valueString.substring(pos, i + 1))));
                        pos = i + 1;
                        state = 0;
                    }
                    break;
                }
                case 2: {
                    if (c == '{') {
                        braceDepth++;
                    } else if (c == '}') {
                        braceDepth--;
                        if (braceDepth == 0) {
                            attributes.add(wrap(parseSingleToken(valueString.substring(pos, i + 1))));
                            pos = i + 1;
                            state = 0;
                        }
                    }
                    break;
                }
                case 3: {
                    if (c == '{') {
                        state = 4;
                        braceDepth++;
                    } else if (c == '$') {
                        //literal dollars
                        attributes.add(wrap(new ConstantExchangeAttribute("$")));
                        pos = i + 1;
                        state = 0;
                    } else {
                        attributes.add(wrap(parseSingleToken(valueString.substring(pos, i + 1))));
                        pos = i + 1;
                        state = 0;
                    }
                    break;
                }
                case 4: {
                    if (c == '}') {
                        braceDepth--;
                        if (braceDepth == 0) {
                            attributes.add(wrap(parseSingleToken(valueString.substring(pos, i + 1))));
                            pos = i + 1;
                            state = 0;
                        }
                    } else if (c == '{') {
                        braceDepth++;
                    }
                    break;
                }
            }
        }
        if (state != 0 || braceDepth != 0) {
            throw new IllegalArgumentException("Mismatched braces in attribute string " + valueString);
        }
        if (pos != valueString.length()) {
            attributes.add(wrap(parseSingleToken(valueString.substring(pos))));
        }
        if (attributes.size() == 1) {
            return attributes.get(0);
        }
        return new CompositeExchangeAttribute(attributes.toArray(new ExchangeAttribute[attributes.size()]));
    }

    public ExchangeAttribute parseSingleToken(final String token) {
        for (final ExchangeAttributeBuilder builder : builders) {
            ExchangeAttribute res = builder.build(token);
            if (res != null) {
                return res;
            }
        }
        if (token.startsWith("%")) {
            LOGGER.error("Unknown variable {}. For the literal percent character use two percent characters: '%%'", token);
        }
        return new ConstantExchangeAttribute(token);
    }

    private ExchangeAttribute wrap(ExchangeAttribute attribute) {
        ExchangeAttribute res = attribute;
        for (ExchangeAttributeWrapper w : wrappers) {
            res = w.wrap(res);
        }
        return res;
    }

}
