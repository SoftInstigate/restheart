/*-
 * ========================LICENSE_START=================================
 * restheart-commons
 * %%
 * Copyright (C) 2019 - 2026 SoftInstigate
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
package org.restheart.plugins;

import java.util.List;
import org.restheart.exchange.Request;
import org.restheart.predicate.Predicate;
import org.restheart.security.AclVarsInterpolator;

/**
 * The predicate an interceptor declares to say which requests it applies to, in the predicate language of the
 * permissions: {@code method(GET) and path-template('/{db}/notes')}. The server evaluates it before calling
 * {@link Interceptor#resolve(Request, org.restheart.exchange.Response)}, which is then asked only about the
 * requests the predicate holds for.
 *
 * <p>It may use the variables of the permissions, as {@code @user.roles}. A predicate with no variable is parsed
 * once; one with variables is interpolated and parsed at each request, as a permission is: a variable is read
 * from the request each time, and never kept from one request to the next.</p>
 */
public final class InterceptorPredicate {
    /** The predicate of an interceptor that declares none: it holds for every request. */
    public static final InterceptorPredicate NONE = new InterceptorPredicate(null, null, null);

    /** read once for each class of interceptor with the annotation */
    private static final ClassValue<InterceptorPredicate> ANNOTATED = new ClassValue<>() {
        @Override
        protected InterceptorPredicate computeValue(final Class<?> type) {
            final var a = type.getDeclaredAnnotation(RegisterPlugin.class);
            return a == null ? NONE : of(a.predicate(), a.interceptPoint(), type.getClassLoader());
        }
    };

    private final String text;
    /** null when the predicate has variables, or there is no predicate */
    private final Predicate parsed;
    private final ClassLoader classLoader;

    private InterceptorPredicate(final String text, final Predicate parsed, final ClassLoader classLoader) {
        this.text = text;
        this.parsed = parsed;
        this.classLoader = classLoader;
    }

    /**
     * @param interceptorClass a class of interceptor
     * @return the predicate of its {@link RegisterPlugin} annotation, {@link #NONE} if it declares none
     * @throws IllegalArgumentException if the predicate is wrong, see {@link #of(String, InterceptPoint, ClassLoader)}
     */
    public static InterceptorPredicate of(final Class<?> interceptorClass) {
        return ANNOTATED.get(interceptorClass);
    }

    /**
     * @param text the predicate, null or blank for none
     * @param interceptPoint where the interceptor runs
     * @param classLoader finds the predicates that plugins add to the language
     * @return the predicate, {@link #NONE} for no text
     * @throws IllegalArgumentException if the predicate does not parse, or uses a variable that the interceptor
     *         cannot have: {@code @user} and {@code @mongoPermissions} exist only after the authentication
     */
    public static InterceptorPredicate of(final String text, final InterceptPoint interceptPoint, final ClassLoader classLoader) {
        if (text == null || text.isBlank()) {
            return NONE;
        }
        final List<String> vars;
        try {
            AclVarsInterpolator.validatePredicate(text, classLoader);
            vars = AclVarsInterpolator.predicateVars(text);
        } catch (final RuntimeException e) {
            throw new IllegalArgumentException("wrong predicate '" + text + "': " + e.getMessage(), e);
        }
        if (interceptPoint == InterceptPoint.REQUEST_BEFORE_AUTH || interceptPoint == InterceptPoint.REQUEST_BEFORE_EXCHANGE_INIT) {
            for (final var v : vars) {
                if (isVar(v, "@user") || isVar(v, "@mongoPermissions")) {
                    throw new IllegalArgumentException("wrong predicate '" + text + "': " + v + " is not there at " + interceptPoint
                            + ", the request is authenticated later");
                }
            }
        }
        return new InterceptorPredicate(text, vars.isEmpty() ? AclVarsInterpolator.parsePredicate(text, classLoader) : null, classLoader);
    }

    private static boolean isVar(final String var, final String name) {
        return var.equals(name) || var.startsWith(name + ".") || var.startsWith(name + "[") || var.startsWith(name + "(");
    }

    /**
     * @param request a request
     * @return true if the interceptor may apply to it: the predicate holds, or there is none
     */
    public boolean test(final Request<?> request) {
        if (text == null) {
            return true;
        }
        return (parsed != null ? parsed : AclVarsInterpolator.interpolatePredicate(request, text, classLoader)).resolve(request);
    }

    /** @return the predicate as it was declared, null if there is none */
    public String text() {
        return text;
    }

    @Override
    public String toString() {
        return text == null ? "none" : text;
    }
}
