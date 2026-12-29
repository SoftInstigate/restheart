/*-
 * ========================LICENSE_START=================================
 * restheart-commons
 * %%
 * Copyright (C) 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTY OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.predicate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.restheart.attribute.ExchangeAttribute;
import org.restheart.attribute.ExchangeAttributeParser;
import org.restheart.exchange.Request;

/**
 * An argument of a predicate that is a fixed value, as {@code '/notes'} in {@code path-prefix('/notes')}, or
 * has a variable in it, as {@code @user.home}, read from each request. A predicate declares such an argument
 * with this type, or an array of it, in {@link PredicateBuilder#parameters()}.
 *
 * <p>A fixed argument is the text that was written, with no character given a meaning: {@code %} and {@code $}
 * are themselves. This is what tells it from an {@link ExchangeAttribute} argument, where they start the name
 * of an attribute of the request.</p>
 */
public final class Argument implements ExchangeAttribute {
    /** the pieces of the argument, a String for text and an ExchangeAttribute for a variable; one String if it is fixed */
    private final Object[] parts;

    private Argument(final Object[] parts) {
        this.parts = parts;
    }

    /**
     * @param token the argument as it is in the predicate, with the references to the variables in it
     * @param attributes gives the variable of a reference
     * @return the argument
     */
    static Argument of(final String token, final ExchangeAttributeParser attributes) {
        final var start = PredicateExpressionParser.VARIABLE_REFERENCE;
        if (!token.contains(start)) {
            return new Argument(new Object[]{token});
        }
        final var parts = new ArrayList<Object>();
        int from = 0;
        while (true) {
            final int at = token.indexOf(start, from);
            if (at < 0) {
                break;
            }
            final int end = token.indexOf('}', at);
            if (end < 0) {
                break;
            }
            if (at > from) {
                parts.add(token.substring(from, at));
            }
            parts.add(attributes.parseSingleToken(token.substring(at, end + 1)));
            from = end + 1;
        }
        if (from < token.length()) {
            parts.add(token.substring(from));
        }
        return new Argument(parts.toArray());
    }

    /** @return true if the argument has no variable: its value is the same for every request */
    public boolean isFixed() {
        return parts.length == 1 && parts[0] instanceof String;
    }

    @Override
    public String readAttribute(final Request<?> request) {
        if (parts.length == 1) {
            return parts[0] instanceof String text ? text : ((ExchangeAttribute) parts[0]).readAttribute(request);
        }
        final var ret = new StringBuilder();
        for (final var part : parts) {
            ret.append(part instanceof String text ? text : ((ExchangeAttribute) part).readAttribute(request));
        }
        return ret.toString();
    }

    /** @return the values of a variable that is a list, when the argument is that variable alone; otherwise its one value */
    @Override
    public List<String> readAttributeValues(final Request<?> request) {
        return parts.length == 1 && parts[0] instanceof ExchangeAttribute variable ? variable.readAttributeValues(request) : List.of(readAttribute(request));
    }

    @Override
    public String toString() {
        final var ret = new StringBuilder();
        for (final var part : parts) {
            ret.append(part);
        }
        return ret.toString();
    }

    /**
     * Builds a predicate whose builder takes strings, from arguments that may have variables. With fixed
     * arguments only, the predicate is built once, here, and prepares once what it needs. With a variable, it is
     * built on the values of each request: this predicate alone, not the ones around it.
     *
     * @param arguments the arguments of the predicate, as the parser gives them
     * @param build builds the predicate from the same arguments with a String in place of each Argument, and a
     *        String[] in place of each Argument[]
     * @return the predicate
     */
    public static Predicate predicate(final Map<String, Object> arguments, final Function<Map<String, Object>, Predicate> build) {
        boolean fixed = true;
        for (final var value : arguments.values()) {
            if (value instanceof Argument a) {
                fixed &= a.isFixed();
            } else if (value instanceof Argument[] array) {
                for (final var a : array) {
                    fixed &= a.isFixed();
                }
            }
        }
        if (fixed) {
            return build.apply(values(arguments, null));
        }
        return request -> build.apply(values(arguments, request)).resolve(request);
    }

    private static Map<String, Object> values(final Map<String, Object> arguments, final Request<?> request) {
        final var ret = new HashMap<String, Object>(arguments.size() * 2);
        for (final var e : arguments.entrySet()) {
            if (e.getValue() instanceof Argument a) {
                ret.put(e.getKey(), a.readAttribute(request));
            } else if (e.getValue() instanceof Argument[] array) {
                final var values = new ArrayList<String>(array.length);
                for (final var a : array) {
                    values.addAll(a.readAttributeValues(request));
                }
                ret.put(e.getKey(), values.toArray(String[]::new));
            } else {
                ret.put(e.getKey(), e.getValue());
            }
        }
        return ret;
    }
}
