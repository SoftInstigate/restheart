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

import java.math.BigInteger;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.bson.*;
import org.restheart.configuration.ConfigurationException;
import org.restheart.exchange.*;
import org.restheart.utils.BsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.restheart.attribute.ExchangeAttribute;
import org.restheart.attribute.ExchangeAttributes;
import org.restheart.predicate.Predicate;
import org.restheart.predicate.PredicateParser;

/**
 * Helper class that provides variable interpolation capabilities for Access Control List (ACL) permissions.
 *
 * <p>This class enables dynamic substitution of runtime variables within ACL configurations, allowing
 * for context-aware authorization rules. It supports interpolation in various formats including BSON
 * documents, JSON strings, and Undertow predicates.</p>
 *
 * <h2>Supported Variables</h2>
 * <p>
 * The interpolator recognizes the following variable patterns:
 * </p>
 * <ul>
 * <li><strong>@user</strong> - The authenticated user's principal name</li>
 * <li><strong>@user.roles</strong> - Array of user's roles</li>
 * <li><strong>@user.&lt;property&gt;</strong> - Any custom property from the user's account</li>
 * <li><strong>@request</strong> - The current request object</li>
 * <li><strong>@request.&lt;path&gt;</strong> - Specific request properties using JSONPath syntax</li>
 * <li><strong>@request.body</strong> - The request body content (for BsonRequest/JsonRequest)</li>
 * <li><strong>@request.body.&lt;path&gt;</strong> - Specific request body properties using dot notation</li>
 * <li><strong>@now</strong> - Current timestamp as epoch milliseconds</li>
 * <li><strong>@mongoPermissions</strong> - MongoDB-specific permissions object</li>
 * <li><strong>@rnd(bits)</strong> - Cryptographically secure random hex string of specified bit length</li>
 * <li><strong>@qparams['key']</strong> - Query parameter value from request URL (supports both single and double quotes)</li>
 * </ul>
 *
 * <h2>Legacy Support</h2>
 * <p>
 * For backward compatibility, the following legacy variables are also supported:
 * </p>
 * <ul>
 * <li><strong>%USER</strong> - Equivalent to @user</li>
 * <li><strong>%ROLES</strong> - Equivalent to @user.roles</li>
 * <li><strong>%NOW</strong> - Equivalent to @now</li>
 * </ul>
 *
 * <h2>Authentication Support</h2>
 * <p>
 * The interpolator supports various authentication mechanisms:
 * </p>
 * <ul>
 * <li>{@link MongoRealmAccount} - MongoDB-based authentication</li>
 * <li>{@link FileRealmAccount} - File-based authentication</li>
 * <li>{@link JwtAccount} - JWT token authentication</li>
 * </ul>
 *
 * <h2>Example Usage</h2>
 *
 * <pre>{@code
 * // BSON document with variables
 * BsonDocument permission = BsonDocument.parse(
 *     "{ 'owner': '@user', 'timestamp': { '$lte': '@now' } }"
 * );
 *
 * // Interpolate variables
 * BsonDocument interpolated = AclVarsInterpolator.interpolateBson(
 *         request, permission);
 *
 * // Using @request.body in ACL predicates for authorization
 * // Example: restrict transaction amount
 * // predicate: "method(POST) and lte(@request.body.amount, 10000)"
 * }</pre>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @since 5.0.0
 */
public class AclVarsInterpolator {
    private static final Logger LOGGER = LoggerFactory.getLogger(AclVarsInterpolator.class);

    /**
     * Interpolates variable references in a BSON value with their runtime values.
     *
     * <p>
     * This method recursively processes BSON documents and arrays, replacing variable
     * references with their actual values from the request context. String values containing
     * variables are parsed and substituted, while other BSON types are returned unchanged.
     * </p>
     *
     * <p>
     * Supported variable patterns:
     * </p>
     * <ul>
     * <li><strong>@user</strong> - Authenticated user's principal name</li>
     * <li><strong>@user.roles</strong> - User's roles as a BSON array</li>
     * <li><strong>@user.property</strong> - Custom user properties</li>
     * <li><strong>@now</strong> - Current timestamp in milliseconds</li>
     * <li><strong>@request.path</strong> - Request properties via JSONPath</li>
     * <li><strong>@mongoPermissions</strong> - MongoDB permissions object</li>
     * </ul>
     *
     * <p>
     * Legacy variables (%USER, %ROLES, %NOW) are also supported for backward compatibility.
     * </p>
     *
     * @param request
     *            The current request containing authentication and context information
     * @param bson
     *            The BSON value to interpolate. Can be a document, array, string, or any BSON type
     * @return A new BSON value with all variable references replaced by their actual values.
     *         Returns the original value if no interpolation is needed
     * @throws IllegalArgumentException if request is null
     * @see #
     */
    public static BsonValue interpolateBson(final Request<?> request, final BsonValue bson) {
        var interpolated = interpolateBson(request, bson, false, false);
        return interpolated == DROPPED ? new BsonDocument() : interpolated;
    }

    /**
     * Interpolates the variables of a {@code readFilter} or {@code writeFilter}, failing closed.
     *
     * <p>Unlike {@link #interpolateBson(Request, BsonValue)}, a {@code @}-prefixed variable that
     * resolves to {@code null} (e.g. {@code @user._id} for a JWT account, whose properties are only
     * the token claims) is not replaced with {@code null}: in a MongoDB query {@code {"owner": null}}
     * matches every document without an owner, widening access. It is replaced instead with a
     * random value that matches no document, the same way unbound variables are handled in
     * predicates, and a warning is logged. The rest of the filter keeps working, so
     * {@code {"$or": [{"tenant": "@user.tenant"}, {"public": true}]}} still returns the public
     * documents to a user without a tenant.</p>
     *
     * <p>Note that negations ({@code $ne}, {@code $nin}, {@code $not}) of an unbound variable still
     * match: avoid them with {@code @} variables in filters.</p>
     * <p>Since 9.16 a filter can also hold the two conditional forms of aggregations, resolved over
     * the ACL variables. {@code {"$ifvar": [var, then, else]}} applies {@code then} when the
     * variable is bound, else the optional {@code else}, else nothing: an element of an
     * {@code $and}, for instance, is removed. {@code {"$var": [var, default]}} is the value of the
     * variable, or {@code default} when it is not bound.</p>
     *
     * @param request the current request
     * @param filter the filter to interpolate
     * @return the interpolated filter
     *
     * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
     */
    public static BsonValue interpolateFilter(final Request<?> request, final BsonValue filter) {
        var interpolated = interpolateBson(request, filter, true, false);

        // a whole filter that is an $ifvar with nothing to apply sets no condition
        return interpolated == DROPPED ? new BsonDocument() : interpolated;
    }

    /**
     * Finds the first {@code @user} or {@code @user.<property>} variable of {@code bson} that is not
     * bound for the request, e.g. {@code @user._id} for a JWT account, whose properties are only
     * the token claims.
     *
     * <p>A {@code mergeRequest} must not be applied when one is found: it would write
     * {@code null} where the permission requires the caller's identity.</p>
     *
     * @param request the current request
     * @param bson the document to check, e.g. a {@code mergeRequest}
     * @return the first unbound {@code @user} variable, if any
     *
     * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
     */
    public static Optional<String> firstUnboundUserVar(final Request<?> request, final BsonValue bson) {
        if (bson.isDocument()) {
            return bson.asDocument().values().stream()
                    .map(v -> firstUnboundUserVar(request, v))
                    .flatMap(Optional::stream)
                    .findFirst();
        } else if (bson.isArray()) {
            return bson.asArray().stream()
                    .map(v -> firstUnboundUserVar(request, v))
                    .flatMap(Optional::stream)
                    .findFirst();
        } else if (bson.isString()) {
            var value = bson.asString().getValue();

            if ((value.equals("@user") || value.startsWith("@user.")) && resolveVar(request, value).isNull()) {
                return Optional.of(value);
            }
        }

        return Optional.empty();
    }

    /** The operator of a conditional element, as in aggregations: {@code {"$ifvar": [var, then, else]}}. */
    public static final String IFVAR = "$ifvar";

    /** The operator of a variable with a default, as in aggregations: {@code {"$var": [var, default]}}. */
    public static final String VAR = "$var";

    /**
     * What an {@code $ifvar} with an unbound variable and no third element leaves: nothing. The
     * element is removed from the array or the document that holds it. Compared by identity.
     */
    private static final BsonValue DROPPED = new BsonDocument("$$dropped", new BsonString("$ifvar"));

    /**
     * @param expr true under {@code $expr} of a filter, where MongoDB reads a string starting with
     *        {@code $} as a field path or a variable: there a bound value with such strings is
     *        wrapped in {@code {"$literal": value}}; under {@code $literal} it is a value again
     */
    private static BsonValue interpolateBson(final Request<?> request, final BsonValue bson, final boolean filter, final boolean expr) {
        if (bson.isDocument() && bson.asDocument().size() == 1 && bson.asDocument().containsKey(IFVAR)) {
            return ifvar(request, bson.asDocument().get(IFVAR), filter, expr);
        } else if (bson.isDocument() && bson.asDocument().size() == 1 && bson.asDocument().containsKey(VAR)) {
            return varWithDefault(request, bson.asDocument().get(VAR), filter, expr);
        } else if (bson.isDocument()) {
            var ret = new BsonDocument();
            var doc = bson.asDocument();
            doc.keySet().stream().forEach(k -> {
                var value = doc.get(k);
                var _expr = filter && switch (k) {
                    case "$expr" -> true;
                    case "$literal" -> false;
                    default -> expr;
                };

                if (value.isString()) {
                    ret.put(k, interpolateString(request, k, value.asString().getValue(), filter, _expr));
                } else if (value.isDocument()) {
                    var interpolated = interpolateBson(request, value, filter, _expr);
                    if (interpolated != DROPPED) {
                        ret.put(k, interpolated);
                    }
                } else if (value.isArray()) {
                    ret.put(k, interpolateArray(request, value.asArray(), filter, _expr));
                } else {
                    ret.put(k, value);
                }
            });
            return ret;
        } else if (bson.isArray()) {
            return interpolateArray(request, bson.asArray(), filter, expr);
        } else if (bson.isString()) {
            return interpolateString(request, null, bson.asString().getValue(), filter, expr);
        } else {
            return bson;
        }
    }

    private static BsonArray interpolateArray(final Request<?> request, final BsonArray array, final boolean filter, final boolean expr) {
        var ret = new BsonArray();
        array.stream().forEachOrdered(e -> {
            var interpolated = interpolateBson(request, e, filter, expr);
            if (interpolated != DROPPED) {
                ret.add(interpolated);
            }
        });
        return ret;
    }

    /**
     * {@code {"$ifvar": [var, then, else]}}: {@code then} when the ACL variable {@code var} is
     * bound for the request, else the optional {@code else}, else nothing ({@link #DROPPED}).
     * {@code var} may also be an array of variables, all of which must be bound.
     */
    private static BsonValue ifvar(final Request<?> request, final BsonValue args, final boolean filter, final boolean expr) {
        checkIfvar(args);
        var array = args.asArray();

        if (allBound(request, array.get(0))) {
            return interpolateBson(request, array.get(1), filter, expr);
        } else if (array.size() > 2) {
            return interpolateBson(request, array.get(2), filter, expr);
        } else {
            return DROPPED;
        }
    }

    /**
     * {@code {"$var": [var, default]}}: the value of the ACL variable {@code var}, or
     * {@code default} when it is not bound. {@code {"$var": var}} is the variable alone.
     */
    private static BsonValue varWithDefault(final Request<?> request, final BsonValue args, final boolean filter, final boolean expr) {
        checkVar(args);

        if (args.isString()) {
            var name = args.asString().getValue();
            if (name.startsWith("@")) {
                return interpolateString(request, null, name, filter, expr);
            }
            // a query parameter: unbound in a filter matches no document, as an unbound @ variable
            var value = resolveName(request, name);
            return value.isNull() && filter ? new BsonString(nextToken()) : literalUnderExpr(value, expr);
        }

        var name = args.asArray().get(0).asString().getValue();
        var value = resolveName(request, name);

        // the default comes from the permission, not from the request: it is left as it is
        return value.isNull() ? args.asArray().get(1) : literalUnderExpr(value, expr);
    }

    /**
     * A query parameter's value under {@code $expr}, where MongoDB reads a string starting with
     * {@code $} as a field path or a variable: in {@code {"$literal": value}} if it holds one.
     */
    private static BsonValue literalUnderExpr(final BsonValue value, final boolean expr) {
        return expr && containsDollarString(value) ? new BsonDocument("$literal", value) : value;
    }

    /**
     * The value of a variable of {@code $var} or {@code $ifvar}. A name starting with {@code @} is
     * an ACL variable, as {@code @user._id} or {@code @qparams['a']}. Any other name is a query
     * parameter, as in aggregations: {@code {"$var": "a"}} is the value of {@code ?a=}, read as
     * JSON when it parses as such ({@code ?a=1} is the number 1), and refused when it carries an
     * operator, a key starting with {@code $}, so that it can never become a query.
     *
     * @throws IllegalArgumentException when the query parameter carries an operator
     * @since 9.16.0
     */
    public static BsonValue resolveName(final Request<?> request, final String name) {
        if (name.startsWith("@")) {
            return interpolatePropValue(request, null, name);
        }

        var exchange = request == null ? null : request.http();
        var params = exchange == null ? null : exchange.queryParameters();
        if (params == null || params.get(name) == null || params.get(name).isEmpty()) {
            return BsonNull.VALUE;
        }

        var raw = params.get(name).getFirst();
        BsonValue value;
        try {
            value = org.restheart.utils.BsonUtils.parse(raw);
        } catch (Exception e) {
            value = null;
        }
        if (value == null) {
            value = new BsonString(raw);
        }

        if (carriesOperator(value)) {
            throw new IllegalArgumentException("the query parameter " + name + " cannot carry an operator");
        }

        return value;
    }

    private static boolean carriesOperator(final BsonValue value) {
        if (value.isDocument()) {
            return value.asDocument().entrySet().stream()
                    .anyMatch(e -> e.getKey().startsWith("$") || carriesOperator(e.getValue()));
        } else if (value.isArray()) {
            return value.asArray().stream().anyMatch(AclVarsInterpolator::carriesOperator);
        }
        return false;
    }

    private static boolean allBound(final Request<?> request, final BsonValue vars) {
        if (vars.isString()) {
            return !resolveName(request, vars.asString().getValue()).isNull();
        }

        return vars.asArray().stream().allMatch(v -> !resolveName(request, v.asString().getValue()).isNull());
    }

    /**
     * Checks the {@code $ifvar} and {@code $var} of a permission's {@code readFilter},
     * {@code writeFilter} or {@code sort} when it is loaded, so that a malformed one is refused
     * then rather than at the first request.
     *
     * @param bson the clause to check
     * @throws IllegalArgumentException naming what is wrong
     * @since 9.16.0
     */
    public static void checkConditionals(final BsonValue bson) {
        if (bson == null) {
            return;
        }

        if (bson.isDocument()) {
            var doc = bson.asDocument();
            if (doc.containsKey(IFVAR)) {
                if (doc.size() != 1) {
                    throw new IllegalArgumentException(IFVAR + " must be the only key of its document");
                }
                checkIfvar(doc.get(IFVAR));
            } else if (doc.containsKey(VAR)) {
                if (doc.size() != 1) {
                    throw new IllegalArgumentException(VAR + " must be the only key of its document");
                }
                checkVar(doc.get(VAR));
            }
            doc.values().forEach(AclVarsInterpolator::checkConditionals);
        } else if (bson.isArray()) {
            bson.asArray().forEach(AclVarsInterpolator::checkConditionals);
        }
    }

    private static void checkIfvar(final BsonValue args) {
        if (!args.isArray() || args.asArray().size() < 2 || args.asArray().size() > 3) {
            throw new IllegalArgumentException(IFVAR + " takes [var, then] or [var, then, else]");
        }

        var vars = args.asArray().get(0);
        if (!isVarName(vars) && !(vars.isArray() && !vars.asArray().isEmpty() && vars.asArray().stream().allMatch(AclVarsInterpolator::isVarName))) {
            throw new IllegalArgumentException(IFVAR + " takes a variable, or an array of them, as its first element");
        }
    }

    private static void checkVar(final BsonValue args) {
        if (isVarName(args)) {
            return;
        }

        if (!args.isArray() || args.asArray().size() != 2 || !isVarName(args.asArray().get(0))) {
            throw new IllegalArgumentException(VAR + " takes a variable, or [variable, default]");
        }
    }

    /** A variable name: an ACL variable with {@code @}, or the name of a query parameter. */
    private static boolean isVarName(final BsonValue value) {
        return value.isString() && !value.asString().getValue().isBlank();
    }

    private static BsonValue interpolateString(final Request<?> request, final String key, final String value, final boolean filter, final boolean expr) {
        var interpolated = interpolatePropValue(request, key, value);

        if (filter && interpolated.isNull() && value.startsWith("@")) {
            LOGGER.warn("ACL filter variable {} is not bound for request {} {}, it will match no document",
                    value, request.method(), request.path());
            return new BsonString(nextToken());
        }

        // a value that may come from outside the configuration is data: with operators it would
        // change the filter it is put in, so it matches no document, as an unbound variable does
        if (filter && value.startsWith("@") && !operatorsAllowed(value) && containsOperators(interpolated)) {
            LOGGER.warn("ACL filter variable {} holds operators for request {} {}, it will match no document",
                    value, request.method(), request.path());
            return new BsonString(nextToken());
        }

        // under $expr a string starting with $ is a field path or a variable: a bound value is a
        // value, so it goes in $literal
        if (expr && value.startsWith("@") && !operatorsAllowed(value) && containsDollarString(interpolated)) {
            return new BsonDocument("$literal", interpolated);
        }

        return interpolated;
    }

    /**
     * @return true if {@code value} is, or holds at any depth, a string starting with {@code $}
     * @since 9.15.3
     */
    public static boolean containsDollarString(BsonValue value) {
        if (value == null) {
            return false;
        } else if (value.isString()) {
            return value.asString().getValue().startsWith("$");
        } else if (value.isDocument()) {
            return value.asDocument().values().stream().anyMatch(AclVarsInterpolator::containsDollarString);
        } else if (value.isArray()) {
            return value.asArray().stream().anyMatch(AclVarsInterpolator::containsDollarString);
        }

        return false;
    }

    /**
     * @return true if the resolver of {@code var} declares that its values may hold operators,
     *         see {@link VarResolver#operatorsAllowed()}
     * @since 9.15.3
     */
    public static boolean operatorsAllowed(String var) {
        return var != null && var.startsWith("@") && var.length() > 1
                && AclVarsRegistryImpl.getInstance().resolver(varName(var)).map(VarResolver::operatorsAllowed).orElse(false);
    }

    /**
     * @return true if {@code value} has a key starting with {@code $}, at any depth
     * @since 9.15.3
     */
    public static boolean containsOperators(BsonValue value) {
        if (value == null) {
            return false;
        } else if (value.isDocument()) {
            return value.asDocument().keySet().stream().anyMatch(k -> k.startsWith("$"))
                    || value.asDocument().values().stream().anyMatch(AclVarsInterpolator::containsOperators);
        } else if (value.isArray()) {
            return value.asArray().stream().anyMatch(AclVarsInterpolator::containsOperators);
        }

        return false;
    }

    /**
     * Interpolates a string value containing variable references with their runtime values.
     *
     * <p>
     * This method processes string values that contain special variable patterns and replaces
     * them with corresponding runtime values from the request context. It supports both modern
     * (@-prefixed) and legacy (%-prefixed) variable syntax.
     * </p>
     *
     * <h3>Supported Variables</h3>
     * <table border="1">
     * <tr>
     * <th>Variable</th>
     * <th>Description</th>
     * <th>Return Type</th>
     * </tr>
     * <tr>
     * <td>@user</td>
     * <td>Complete user account object</td>
     * <td>BsonDocument</td>
     * </tr>
     * <tr>
     * <td>@user.property</td>
     * <td>Specific user property via dot notation</td>
     * <td>BsonValue</td>
     * </tr>
     * <tr>
     * <td>@request</td>
     * <td>Complete request object</td>
     * <td>BsonDocument</td>
     * </tr>
     * <tr>
     * <td>@request.property</td>
     * <td>Request property via JSONPath</td>
     * <td>BsonValue</td>
     * </tr>
     * <tr>
     * <td>@request.body</td>
     * <td>Complete request body content</td>
     * <td>BsonValue</td>
     * </tr>
     * <tr>
     * <td>@request.body.property</td>
     * <td>Request body property via dot notation</td>
     * <td>BsonValue</td>
     * </tr>
     * <tr>
     * <td>@mongoPermissions</td>
     * <td>MongoDB permissions object</td>
     * <td>BsonDocument</td>
     * </tr>
     * <tr>
     * <td>@mongoPermissions.property</td>
     * <td>Specific permission property</td>
     * <td>BsonValue</td>
     * </tr>
     * <tr>
     * <td>@filter</td>
     * <td>Current filter document</td>
     * <td>BsonDocument</td>
     * </tr>
     * <tr>
     * <td>@now</td>
     * <td>Current timestamp</td>
     * <td>BsonDateTime</td>
     * </tr>
     * <tr>
     * <td>%USER</td>
     * <td>Username (legacy)</td>
     * <td>BsonString</td>
     * </tr>
     * <tr>
     * <td>%ROLES</td>
     * <td>User roles (legacy)</td>
     * <td>BsonArray</td>
     * </tr>
     * <tr>
     * <td>%NOW</td>
     * <td>Current timestamp (legacy)</td>
     * <td>BsonDateTime</td>
     * </tr>
     * </table>
     *
     * <h3>User Account Support</h3>
     * <p>
     * The @user variable adapts to different authentication mechanisms:
     * </p>
     * <ul>
     * <li><strong>MongoRealmAccount:</strong> Returns the account's properties document directly</li>
     * <li><strong>FileRealmAccount:</strong> Converts properties map to BSON document</li>
     * <li><strong>JwtAccount:</strong> Returns JWT claims excluding standard fields (exp, iss); the identity is {@code sub}, there is no {@code _id}</li>
     * </ul>
     *
     * <h3>Property Access</h3>
     * <p>
     * Nested properties can be accessed using dot notation:
     * </p>
     * <ul>
     * <li>Simple properties: @user.email, @request.method, @request.body.amount</li>
     * <li>Nested properties: @user.profile.firstName, @request.body.transaction.amount</li>
     * <li>JSONPath expressions: @request.headers.contentType</li>
     * </ul>
     * <p>
     * Note: @request.body variables require the request to be a BsonRequest (MongoRequest, etc.)
     * with BsonDocument content. They are evaluated during request processing and can be used
     * in authorization predicates to restrict operations based on request payload values.
     * </p>
     *
     * @param request
     *            The current request containing authentication and context information
     * @param key
     *            The property key (used for error reporting, can be null)
     * @param value
     *            The string value potentially containing variables to interpolate
     * @return The interpolated BSON value. Returns BsonNull.VALUE if the variable cannot be resolved
     *         or if the value parameter is null. For non-variable strings, returns a BsonString
     * @see #interpolateBson(Request, BsonValue)
     */
    public static BsonValue interpolatePropValue(Request<?> request, String key, String value) {
        if (value == null) {
            return BsonNull.VALUE;
        } else if ("%USER".equals(value)) {
            return new BsonString(ExchangeAttributes.remoteUser().readAttribute(request));
        } else if ("%ROLES".equals(value)) {
            if (Objects.nonNull(request.account())
                    && Objects.nonNull(request.account().roles())) {
                var ret = new BsonArray();
                request.account().roles().stream().map(s -> new BsonString(s))
                        .forEachOrdered(ret::add);
                return ret;
            } else {
                return new BsonArray();
            }
        } else if ("%NOW".equals(value)) {
            return new BsonDateTime(Instant.now().getEpochSecond() * 1000);
        } else if (value.startsWith("@")) {
            // @user, @request(.body), @filter, @now, @mongoPermissions, @rnd(...), @qparams[...],
            // and any custom variable registered via a VarResolver — see resolveVar().
            return resolveVar(request, value);
        } else {
            return new BsonString(value);
        }
    }

    /**
     * Dispatches a {@code @}-prefixed expression to its registered {@link VarResolver}.
     *
     * <p>Falls back to treating {@code value} as a literal string when no resolver is registered
     * for the leading variable name — the same behavior an unrecognized {@code @foo} variable had
     * before this SPI existed.
     */
    static BsonValue resolveVar(Request<?> request, String value) {
        var resolverOpt = AclVarsRegistryImpl.getInstance().resolver(varName(value));

        return resolverOpt.isEmpty()
                ? new BsonString(value)
                : resolveWithCache(request, resolverOpt.get(), value);
    }

    /**
     * Resolves a {@code @}-prefixed expression, but only when a {@link VarResolver} is actually
     * registered for it (restheart#727).
     *
     * <p>The difference from {@link #resolveVar} is the answer for an unknown name.
     * {@code resolveVar} returns the expression itself as a string, which is right for an ACL
     * predicate — that was the behaviour before the SPI existed and the comparison simply fails.
     * It is wrong anywhere the caller needs to distinguish "resolved to nothing" from "nobody
     * knows this name": a mistyped {@code @usr._id} in a GraphQL mapping would silently become the
     * literal string {@code "@usr._id"} and match a document, instead of failing as an unbound
     * variable.
     *
     * @return the resolved value, or empty when {@code var} is not a {@code @} expression or no
     *         resolver claims its name
     */
    public static Optional<BsonValue> resolveRegisteredVar(Request<?> request, String var) {
        if (request == null || !isRegisteredVar(var)) {
            return Optional.empty();
        }

        return AclVarsRegistryImpl.getInstance().resolver(varName(var))
                .map(resolver -> resolveWithCache(request, resolver, var));
    }

    /**
     * When the value of {@code var} is already determined — before the call that will read it
     * exists. Asked of the resolver that claims its name, which is the only thing that knows.
     *
     * @return the declared scope, or empty when no resolver claims the name — an ordinary name,
     *         not a variable at all
     * @see VarResolver#scope()
     */
    public static Optional<EvaluationScope.Scope> scopeOfVar(String var) {
        if (var == null || !var.startsWith("@") || var.length() < 2) {
            return Optional.empty();
        }

        return AclVarsRegistryImpl.getInstance().resolver(varName(var)).map(VarResolver::scope);
    }

    /**
     * Whether some {@link VarResolver} claims {@code var}'s name — asked without resolving it, so
     * a caller can tell "this is a server-resolved variable" from "this is an ordinary name" even
     * when it has no request to resolve against.
     */
    public static boolean isRegisteredVar(String var) {
        return var != null && var.startsWith("@") && var.length() > 1
                && AclVarsRegistryImpl.getInstance().resolver(varName(var)).isPresent();
    }

    /**
     * Extracts the resolver name from a {@code @name...} expression (without the leading
     * {@code @}) — up to the first {@code .}, {@code (}, {@code [}, or end-of-string.
     */
    private static String varName(String value) {
        var rest = value.substring(1);

        for (var i = 0;i < rest.length();i++) {
            var c = rest.charAt(i);
            if (c == '.' || c == '(' || c == '[') {
                return rest.substring(0, i);
            }
        }

        return rest;
    }

    /**
     * Resolves {@code var} via {@code resolver}, memoizing the result for the rest of the request
     * when {@link VarResolver#cacheable()} is {@code true} — keyed by the full expression string,
     * not just the resolver name, so e.g. {@code @user.a} and {@code @user.b} (same resolver,
     * different expressions) don't collide. A resolver wanting to cache work shared across several
     * of its own expressions (e.g. one expensive lookup behind many sub-properties) must do so
     * itself — see {@link VarResolver}'s resolver contract.
     */
    private static BsonValue resolveWithCache(Request<?> request, VarResolver resolver, String var) {
        if (request == null || !resolver.cacheable()) {
            return safeResolve(resolver, request, var);
        }

        var cache = varsCache(request);
        if (cache.containsKey(var)) {
            return cache.get(var);
        }

        var resolved = safeResolve(resolver, request, var);
        cache.put(var, resolved);
        return resolved;
    }

    /**
     * Invokes {@code resolver}, treating both a {@code null}/{@code BsonNull} return value and any
     * thrown exception as "unresolved" ({@link BsonNull#VALUE}) — see {@link VarResolver}'s failure
     * semantics.
     */
    private static BsonValue safeResolve(VarResolver resolver, Request<?> request, String var) {
        try {
            var resolved = resolver.resolve(request, var);
            return resolved == null ? BsonNull.VALUE : resolved;
        } catch (Throwable t) {
            LOGGER.warn("VarResolver '{}' failed resolving '{}': {}", resolver.name(), var, t.toString());
            return BsonNull.VALUE;
        }
    }

    private static final String VARS_CACHE_ATTACHMENT = "org.restheart.security.aclVarsCache";

    @SuppressWarnings("unchecked")
    private static Map<String, BsonValue> varsCache(Request<?> request) {
        Map<String, BsonValue> cache = request.attachedParam(VARS_CACHE_ATTACHMENT);

        if (cache == null) {
            cache = new HashMap<>();
            request.attachParam(VARS_CACHE_ATTACHMENT, cache);
        }

        return cache;
    }

    /**
     * interpolate the permission predicate substituting @user.x variables
     *
     * @param predicate
     *            the predicate containing the placeholder valiable to
     *            interpolate
     * @param request
     *            the request
     * @param classLoader
     *            the classloader to resolve the predicates, see java.util.ServiceLoader
     * @return the interpolated predicate
     */
    /**
     * One ACL variable as it appears in a predicate, and the quoted regions it must not be found
     * in. Deliberately the same shape {@link #interpolateResolverExpr} substitutes at request
     * time, so validation and interpolation agree on what a variable is.
     */
    private static final Pattern ANY_ACL_VAR = Pattern.compile(
            "\\\\\"|\"(?:\\\\\"|[^\"])*\"|'(?:\\\\'|[^'])*'|"
                    + "(@[A-Za-z_][A-Za-z0-9_]*(?![A-Za-z0-9_])(?:\\.[A-Za-z0-9_.]+|\\([^)]*\\)|\\[[^\\]]*\\])?)");

    /**
     * Checks that a permission's predicate will parse, with its variables masked.
     *
     * <p>A permission is parsed twice: once when it loads, to reject a typo before it can refuse
     * requests in production, and once per request, after its variables have been substituted.
     * Only the second parse sees values. The first sees {@code @qparams['trader']} — and square
     * brackets are the predicate language's own syntax for a parameter list, so Undertow's
     * tokenizer refuses the string and the permission is discarded, silently, for a predicate that
     * would have worked on every request.
     *
     * <p>So the load-time parse is given what the request-time parse will see: each variable
     * replaced by a quoted placeholder, which is the shape a substituted value takes. Syntax
     * errors around the variables are still caught; the variables themselves are no longer
     * required to be valid predicate syntax, which they never were.
     */
    public static void validatePredicate(String predicate, ClassLoader classLoader) {
        compilePredicate(predicate, classLoader);
    }

    /** Every ACL variable outside a quoted string replaced by a placeholder value. */
    /**
     * @param predicate a predicate
     * @return the variables in it, as they are written: {@code @user.roles}, {@code @now}; none inside quotes
     */
    public static java.util.List<String> predicateVars(final String predicate) {
        final var ret = new java.util.ArrayList<String>();
        if (predicate != null) {
            final var m = ANY_ACL_VAR.matcher(normalizeQuotes(predicate));
            while (m.find()) {
                if (m.group(1) != null) {
                    ret.add(m.group(1));
                }
            }
        }
        return ret;
    }

    /**
     * @param predicate a predicate with no variable
     * @param classLoader finds the predicates that plugins add to the language
     * @return the predicate, parsed as the one of a permission is
     */
    public static Predicate parsePredicate(final String predicate, final ClassLoader classLoader) {
        return compilePredicate(predicate, classLoader);
    }

    static String maskVars(String predicate) {
        if (predicate == null) {
            return null;
        }

        var m = ANY_ACL_VAR.matcher(predicate);
        var sb = new StringBuilder();

        while (m.find()) {
            if (m.group(1) != null) {
                m.appendReplacement(sb, Matcher.quoteReplacement("'x'"));
            }
        }

        m.appendTail(sb);

        return sb.toString();
    }

    /** A predicate and the class loader that finds its predicates. */
    private record PredicateKey(String predicate, ClassLoader classLoader) {
    }

    /**
     * The predicates, compiled: a predicate is parsed once, and its variables are attributes that read their
     * value from each request. The predicates are those of the permissions and of the interceptors, a number
     * that does not grow with the requests; should a deployment keep changing them, the map is emptied when it
     * has too many.
     */
    private static final java.util.concurrent.ConcurrentHashMap<PredicateKey, Predicate> COMPILED = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_COMPILED = 10_000;

    /**
     * A variable of a predicate, as an attribute: its value is read from the request each time the predicate is
     * evaluated, and never kept from one request to the next. The value is never parsed, so it cannot change
     * what the predicate means, whatever characters it has.
     */
    static final class VarAttribute implements ExchangeAttribute {
        private final String expr;

        VarAttribute(final String expr) {
            this.expr = expr;
        }

        /** @return the value, null if the variable has none for this request */
        private BsonValue value(final Request<?> request) {
            if (expr.startsWith("@user.")) {
                return property(getAccountDocument(request), expr.substring("@user.".length()));
            } else if (expr.startsWith("@request.body.")) {
                try {
                    return property(getRequestBodyDocument(request), expr.substring("@request.body.".length()));
                } catch (BadRequestException bre) {
                    return null;
                }
            }
            if (AclVarsRegistryImpl.getInstance().resolver(varName(expr)).isEmpty()) {
                // not a variable, when the request is evaluated: the text itself, as an @ in an address
                return new BsonString(expr);
            }
            final var resolved = resolveVar(request, expr);
            return resolved == null || resolved.isNull() ? null : resolved;
        }

        private static BsonValue property(final BsonDocument document, final String path) {
            if (document == null || document.isEmpty()) {
                return null;
            }
            // the value at the path, as the keys of the flattened document give it
            return BsonUtils.flatten(document, true).get(path);
        }

        /**
         * @return the value as the string a predicate compares; for a variable with no value a random string,
         *         new each time: it is equal to nothing, so a predicate on it does not hold
         */
        @Override
        public String readAttribute(final Request<?> request) {
            final var value = value(request);
            if (value == null) {
                return nextToken();
            } else if (isJsonPrimitive(value)) {
                return jsonPrimitiveValue(value);
            } else if (isJsonArray(value)) {
                return value.asArray().stream().filter(AclVarsInterpolator::isJsonPrimitive).map(AclVarsInterpolator::jsonPrimitiveValue)
                        .collect(Collectors.joining(","));
            }
            return nextToken();
        }

        /** @return the values of a list, one for each of its elements; otherwise the one value */
        @Override
        public java.util.List<String> readAttributeValues(final Request<?> request) {
            final var value = value(request);
            if (value != null && isJsonArray(value)) {
                return value.asArray().stream().filter(AclVarsInterpolator::isJsonPrimitive).map(AclVarsInterpolator::jsonPrimitiveValue).toList();
            }
            return java.util.List.of(readAttribute(request));
        }

        @Override
        public String toString() {
            return expr;
        }
    }


    /**
     * Parses a predicate once. Each variable, outside quotes, becomes a reference to an attribute that reads it
     * from the request.
     *
     * @param predicate the predicate
     * @param classLoader finds the predicates that plugins add to the language
     * @return the predicate, to evaluate on any request
     */
    public static Predicate compilePredicate(final String predicate, final ClassLoader classLoader) {
        final var key = new PredicateKey(predicate, classLoader);
        var ret = COMPILED.get(key);
        if (ret == null) {
            final var vars = new java.util.ArrayList<ExchangeAttribute>();
            final var m = ANY_ACL_VAR.matcher(normalizeQuotes(predicate));
            final var text = new StringBuilder();
            while (m.find()) {
                // whatever looks like a variable: whether one resolves it is asked at each request, since a plugin
                // may register its variables after the permissions are read
                if (m.group(1) != null) {
                    m.appendReplacement(text, Matcher.quoteReplacement(org.restheart.predicate.PredicateExpressionParser.VARIABLE_REFERENCE + vars.size() + "}"));
                    vars.add(new VarAttribute(m.group(1)));
                }
            }
            m.appendTail(text);

            final org.restheart.attribute.ExchangeAttributeBuilder references = new org.restheart.attribute.ExchangeAttributeBuilder() {
                @Override
                public String name() {
                    return "variable of a predicate";
                }

                @Override
                public ExchangeAttribute build(final String token) {
                    final var start = org.restheart.predicate.PredicateExpressionParser.VARIABLE_REFERENCE;
                    return token.startsWith(start) && token.endsWith("}") ? vars.get(Integer.parseInt(token.substring(start.length(), token.length() - 1))) : null;
                }

                @Override
                public int priority() {
                    return 0;
                }
            };
            ret = PredicateParser.parse(text.toString(), classLoader, ExchangeAttributes.parser(java.util.List.of(references)));
            if (COMPILED.size() >= MAX_COMPILED) {
                COMPILED.clear();
            }
            COMPILED.put(key, ret);
        }
        return ret;
    }

    /**
     * @param request the request, not used: the predicate reads its variables from the one it is evaluated on
     * @param predicate the predicate
     * @param classLoader finds the predicates that plugins add to the language
     * @return the predicate, parsed once
     */
    public static Predicate interpolatePredicate(Request<?> request, String predicate, ClassLoader classLoader) throws ConfigurationException {
        try {
            return compilePredicate(predicate, classLoader);
        } catch (Throwable t) {
            throw new ConfigurationException("Wrong permission: invalid predicate " + predicate, t);
        }
    }

    /**
     * The way of before: the values of the variables written in the text of the predicate, and the text parsed,
     * at each request. Kept to check that the compiled predicate gives the same answers.
     */
    static Predicate interpolatePredicateByText(Request<?> request, String predicate, ClassLoader classLoader) throws ConfigurationException {
        var a = getAccountDocument(request);

        try {
            // Normalize quotes in the predicate by replacing them with placeholder
            var interpolatedPredicate = normalizeQuotes(predicate);

            // Interpolate @user variables
            if (a != null && !a.isEmpty()) {
                interpolatedPredicate = interpolatePredicate(interpolatedPredicate, "@user.", a);
            }

            // Interpolate @request.body variables
            BsonDocument requestBody = null;
            try {
                requestBody = getRequestBodyDocument(request);
            } catch (BadRequestException bre) {
                // nothing to do
            }

            if (requestBody != null && !requestBody.isEmpty()) {
                interpolatedPredicate = interpolatePredicate(interpolatedPredicate, "@request.body.", requestBody);
            }

            // Any other registered VarResolver — built-in ones beyond @user/@request.body
            // (@request's metadata form, @filter, @now, @mongoPermissions, @rnd, @qparams) and any
            // custom one a plugin registered. @user is fully handled above; @request is handled
            // above for its .body form and completed here for everything else (bare @request,
            // metadata properties).
            interpolatedPredicate = interpolateOtherVars(request, interpolatedPredicate);

            return PredicateParser.parse(interpolatedPredicate, classLoader);
        } catch (Throwable t) {
            throw new ConfigurationException("Wrong permission: invalid predicate " + predicate, t);
        }
    }

    /**
     * Interpolates every registered {@link VarResolver} other than {@code user} — which
     * {@link #interpolatePredicate(Request, String, ClassLoader)} already fully handles via the
     * flatten-based {@code @user.} substitution above — directly against {@link #resolveVar},
     * one full expression at a time. This is what makes built-ins beyond {@code @user}/
     * {@code @request.body} (bare {@code @request}, {@code @filter}, {@code @now},
     * {@code @mongoPermissions}, {@code @rnd}, {@code @qparams}) and any custom resolver usable in
     * an ACL {@code predicate} string, not just in {@code readFilter}/{@code mergeRequest}.
     */
    private static String interpolateOtherVars(Request<?> request, String predicate) {
        var result = predicate;

        for (var name : AclVarsRegistryImpl.getInstance().names()) {
            if ("user".equals(name)) {
                continue;
            }
            result = interpolateResolverExpr(request, result, name);
        }

        return result;
    }

    /**
     * Substitutes every occurrence of {@code @<resolverName>...} in {@code predicate} — as a
     * bare variable, a dotted property path, or a {@code (...)}/{@code [...]} argument — with its
     * resolved value formatted as a predicate literal, ignoring occurrences inside quoted strings.
     * Unresolved occurrences (see {@link VarResolver} failure semantics) are replaced with a random
     * token via {@link #nextToken()}, exactly like {@link #removeUnboundVariables(String, String)}
     * does for {@code @user.}/{@code @request.body.}.
     */
    /** the expression that finds the uses of a variable, by the name of the variable: compiled once */
    private static final java.util.concurrent.ConcurrentHashMap<String, Pattern> RESOLVER_EXPR = new java.util.concurrent.ConcurrentHashMap<>();
    /** the expression that finds the unbound variables of a prefix, by prefix: compiled once */
    private static final java.util.concurrent.ConcurrentHashMap<String, Pattern> UNBOUND_EXPR = new java.util.concurrent.ConcurrentHashMap<>();

    private static String interpolateResolverExpr(Request<?> request, String predicate, String resolverName) {
        // a predicate that does not name the variable has nothing to substitute: most of them
        if (predicate.indexOf("@" + resolverName) < 0) {
            return predicate;
        }

        var m = RESOLVER_EXPR.computeIfAbsent(resolverName, name -> Pattern.compile("\\\\\"|\"(?:\\\\\"|[^\"])*\"|'(?:\\\\'|[^'])*'|(@" + Pattern.quote(name)
                + "(?![A-Za-z0-9_])(?:\\.[A-Za-z0-9_.]+|\\([^)]*\\)|\\[[^\\]]*\\])?)")).matcher(predicate);
        var sb = new StringBuilder();

        while (m.find()) {
            if (!m.group().startsWith("\"") && !m.group().startsWith("'")) {
                var resolved = resolveVar(request, m.group());
                var replacement = resolved.isNull() ? nextToken() : formatForPredicate(resolved);
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
        }

        m.appendTail(sb);

        return sb.toString();
    }

    /**
     * Formats a resolved {@link BsonValue} as an Undertow predicate literal. A document (or any
     * other non-primitive, non-array value) has no valid predicate literal representation — it is
     * treated as unresolved rather than injecting invalid syntax into the predicate.
     */
    private static String formatForPredicate(BsonValue value) {
        if (isJsonPrimitive(value)) {
            return quote(jsonPrimitiveValue(value));
        } else if (isJsonArray(value)) {
            return jsonArrayValue(value.asArray());
        } else {
            return nextToken();
        }
    }

    private static BsonDocument getAccountDocument(Request<?> request) {
        if (request == null || request.account() == null) {
            return null;
        }

        return switch (request.account()) {
            case MongoRealmAccount maccount -> maccount.properties();
            case FileRealmAccount faccount -> toBson(faccount.properties()).asDocument();
            case JwtAccount jwtAccount -> toBson(jwtAccount.propertiesAsMap()).asDocument();
            default -> null;
        };
    }

    /**
     * Extracts the request body as a BSON document.
     * <p>
     * This helper method provides a unified way to access request body content regardless
     * of whether the request is a BsonRequest or JsonRequest. It handles the conversion
     * of different request types to a consistent BSON document format.
     * </p>
     *
     * @param request The request to extract the body from
     * @return A BsonDocument containing the request body, or null if no body is available or not supported
     */
    static BsonDocument getRequestBodyDocument(Request<?> request) throws BadRequestException {
        // on a bulk POST the permission is evaluated per element: @request.body is that element (#847)
        var element = AclBody.element(request);
        if (element != null) {
            return element.isDocument() ? element.asDocument() : null;
        }
        return switch (request) {
            case null -> null;
            case BsonRequest bsonRequest -> {
                final BsonValue content;
                try {
                    content = bsonRequest.content();
                } catch (Throwable t) {
                    LOGGER.debug("Error getting request content", t);
                    yield null;
                }
                if (content == null) {
                    yield null;
                }
                if (content instanceof BsonDocument doc) {
                    yield doc;
                } else {
                    LOGGER.debug("BsonRequest content is not a BsonDocument, it is {}", content.getClass().getSimpleName());
                    yield null;
                }
            }
            case JsonRequest jsonRequest -> {
                final JsonElement content;
                try {
                    content = jsonRequest.content();
                } catch (Throwable t) {
                    LOGGER.debug("Error getting request content", t);
                    yield null;
                }
                if (content == null) {
                    yield null;
                }
                if (content.isJsonObject()) {
                    yield jsonObjectToBsonDocument(content.getAsJsonObject());
                } else {
                    LOGGER.debug("JsonRequest content is not a JsonObject, it is {}", content.getClass().getSimpleName());
                    yield null;
                }
            }
            default -> null;
        };
    }

    /**
     * Converts a Gson JsonObject to a BSON document.
     *
     * @param jsonObject The JsonObject to convert
     * @return A BsonDocument representation of the JsonObject
     */
    private static BsonDocument jsonObjectToBsonDocument(JsonObject jsonObject) {
        if (jsonObject == null) {
            return null;
        }

        var doc = new BsonDocument();

        jsonObject.entrySet().forEach(entry -> {
            var key = entry.getKey();
            var value = entry.getValue();
            doc.put(key, jsonElementToBsonValue(value));
        });

        return doc;
    }

    /**
     * Converts a Gson JsonElement to a BsonValue.
     *
     * @param element The JsonElement to convert
     * @return A BsonValue representation of the JsonElement
     */
    private static BsonValue jsonElementToBsonValue(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return BsonNull.VALUE;
        } else if (element.isJsonPrimitive()) {
            var primitive = element.getAsJsonPrimitive();
            if (primitive.isString()) {
                return new BsonString(primitive.getAsString());
            } else if (primitive.isNumber()) {
                // Try to preserve integer types
                try {
                    return new BsonInt32(primitive.getAsInt());
                } catch (NumberFormatException e) {
                    try {
                        return new BsonInt64(primitive.getAsLong());
                    } catch (NumberFormatException e2) {
                        return new BsonDouble(primitive.getAsDouble());
                    }
                }
            } else if (primitive.isBoolean()) {
                return new BsonBoolean(primitive.getAsBoolean());
            }
        } else if (element.isJsonObject()) {
            return jsonObjectToBsonDocument(element.getAsJsonObject());
        } else if (element.isJsonArray()) {
            var array = new BsonArray();
            element.getAsJsonArray().forEach(e -> array.add(jsonElementToBsonValue(e)));
            return array;
        }

        return BsonNull.VALUE;
    }

    /**
     * Extracts the account properties as a BSON document from the authenticated account.
     *
     * <p>
     * This helper method provides a unified way to access account properties regardless
     * of the authentication mechanism used. It handles the conversion of different account
     * types to a consistent BSON document format.
     * </p>
     *
     * @param request
     *            The request containing the authenticated account
     * @return A BsonDocument containing the account properties, or null if no account is authenticated
     */
    /**
     * Constructs a comprehensive BSON document representing the current HTTP request.
     *
     * <p>
     * This method creates a detailed representation of the request including all
     * relevant properties that might be needed for authorization decisions. The resulting
     * document can be queried using JSONPath expressions in ACL configurations.
     * </p>
     *
     * <h3>Request Document Structure</h3>
     *
     * <pre>{@code
     * {
     *   "path": "/api/users",
     *   "method": "GET",
     *   "remoteIp": "192.168.1.100",
     *   "secured": true,
     *   "scheme": "https",
     *   "host": "api.example.com",
     *   "port": 443,
     *   "queryParameters": { "page": ["1"], "size": ["10"] },
     *   "headers": { "Authorization": ["Bearer ..."], "Content-Type": ["application/json"] },
     *   "mappedPath": "/api/{collection}",
     *   "pathParams": { "collection": "users" },
     *   "content": { ... },          // For MongoRequest
     *   "aggregationVars": { ... }   // For MongoRequest with aggregation
     * }
     * }</pre>
     *
     * @param request
     *            The HTTP request to convert to BSON
     * @return A BsonDocument containing all request properties
     */
    private static BsonDocument getRequestObject(Request<?> request) {
        if (request == null || request.account() == null) {
            return null;
        }

        return switch (request.account()) {
            case MongoRealmAccount maccount -> maccount.properties();
            case FileRealmAccount faccount -> toBson(faccount.properties()).asDocument();
            case JwtAccount jwtAccount -> toBson(jwtAccount.propertiesAsMap()).asDocument();
            default -> null;
        };
    }

    /**
     * Interpolates variables in a predicate string by substituting them with values from a BSON document.
     *
     * <p>
     * This method performs variable substitution in Undertow predicate expressions by replacing
     * variable references with their actual values. It handles different data types appropriately:
     * </p>
     * <ul>
     * <li><strong>Primitive values:</strong> Strings, numbers, booleans are properly quoted</li>
     * <li><strong>Arrays:</strong> Converted to comma-separated lists suitable for predicates</li>
     * <li><strong>Nested properties:</strong> Accessed via flattened dot notation</li>
     * <li><strong>Null/missing values:</strong> Variables are removed from the predicate</li>
     * </ul>
     *
     * <h3>Variable Resolution Process</h3>
     * <ol>
     * <li>The variableValues document is flattened to handle nested properties</li>
     * <li>Primitive values are interpolated with appropriate quoting</li>
     * <li>Arrays are converted to predicate-compatible format</li>
     * <li>Unbound variables (not found in variableValues) are removed</li>
     * </ol>
     *
     * <h3>Example</h3>
     *
     * <pre>{@code
     * // Given predicate: "roles[@user.roles] and equals[@user.department, 'IT']"
     * // And variableValues: { "roles": ["admin", "user"], "department": "IT" }
     * // Result: "roles[admin,user] and equals['IT', 'IT']"
     * }</pre>
     *
     * @param predicate
     *            The predicate string containing placeholder variables to interpolate
     * @param prefix
     *            The variable prefix to look for (e.g., '@user.' or '@request.')
     * @param variableValues
     *            The BSON document containing the variable values to substitute
     * @return The interpolated predicate string with all variables replaced
     */
    static String interpolatePredicate(String predicate, String prefix, BsonDocument variableValues) {
        if (variableValues == null || variableValues.isEmpty()) {
            return predicate;
        }
        // a predicate that does not use the variables of this prefix stays as it is: no need to list them
        if (predicate == null || predicate.indexOf(prefix) < 0) {
            return predicate;
        }

        var flatten = BsonUtils.flatten(variableValues, true);

        String[] ret = {predicate};

        // Sort keys by length in descending order to replace longer paths first
        // This prevents @user._id from becoming 'user'._id when @user is replaced first
        var sortedKeys = flatten.keySet().stream()
                .sorted((a, b) -> Integer.compare(b.length(), a.length()))
                .toList();

        // interpolate primitive values
        sortedKeys.stream().filter(key -> flatten.get(key) != null)
                .filter(key -> isJsonPrimitive(flatten.get(key)))
                .filter(key -> ret[0].contains(prefix.concat(key)))
                .forEach(key -> ret[0] = ret[0].replace(prefix.concat(key), quote(jsonPrimitiveValue(flatten.get(key)))));

        // interpolate arrays
        sortedKeys.stream().filter(key -> flatten.get(key) != null)
                .filter(key -> isJsonArray(flatten.get(key)))
                .filter(key -> ret[0].contains(prefix.concat(key)))
                .forEach(key -> ret[0] = ret[0].replace(prefix.concat(key), jsonArrayValue(flatten.get(key).asArray())));

        // remove unboud variables
        // once: it was done again for each variable of the account, with the same result
        ret[0] = removeUnboundVariables(prefix, ret[0]);

        return ret[0];
    }

    private static boolean isJsonPrimitive(BsonValue value) {
        return value.isNull() || value.isBoolean() || value.isNumber() || value.isString() || value.isObjectId()
                || value.isTimestamp() || value.isDateTime();
    }

    private static boolean isJsonArray(BsonValue value) {
        return value.isArray();
    }

    /**
     * Converts a BSON primitive value to its string representation for use in predicates.
     *
     * <p>
     * This method handles the conversion of various BSON types to their appropriate
     * string representations for interpolation into Undertow predicates. String values
     * are returned as-is, while other types are converted to their string form.
     * </p>
     *
     * @param val
     *            The BSON primitive value to convert
     * @return The string representation of the value
     */
    private static String jsonPrimitiveValue(BsonValue value) {
        return switch (value.getBsonType()) {
            case NULL -> "null";
            // BsonBoolean.toString() returns "BsonBoolean{value=false}", not "false" — use the
            // primitive boolean's own toString().
            case BOOLEAN -> "" + value.asBoolean().getValue();
            case INT32 -> "" + value.asInt32().getValue();
            case INT64 -> "" + value.asInt64().getValue();
            case DOUBLE -> "" + value.asDouble().getValue();
            case STRING -> value.asString().getValue();
            case OBJECT_ID -> value.asObjectId().getValue().toHexString();
            case DATE_TIME -> "" + value.asDateTime().getValue();
            case TIMESTAMP -> "" + value.asTimestamp().getValue();
            default -> throw new IllegalArgumentException(
                    "Cannot use in predicate field of type " + value.getBsonType());
        };
    }

    /**
     * Converts a BSON array to a comma-separated string suitable for use in predicates.
     *
     * <p>
     * This method transforms a BSON array into a format compatible with Undertow predicates,
     * where array elements are separated by commas without spaces.
     * </p>
     *
     * @param array
     *            The BSON array to convert
     * @return A comma-separated string representation of the array elements
     */
    private static String jsonArrayValue(BsonArray array) {
        var sb = new StringBuilder();
        sb.append("{");
        sb.append(array.stream().filter(e -> isJsonPrimitive(e)).map(e -> quote(jsonPrimitiveValue(e)))
                .collect(Collectors.joining(",")));
        sb.append("}");

        return sb.toString();
    }

    /**
     * Normalizes quoted strings in predicates by replacing quote characters with placeholders.
     * This converts both single and double-quoted strings to single-quoted strings with
     * internal quotes replaced by appropriate placeholders to avoid escaping issues.
     *
     * @param predicate The predicate string to normalize
     * @return The predicate with all quotes replaced by placeholders
     */
    private static String normalizeQuotes(String predicate) {
        if (predicate == null) {
            return predicate;
        }

        var result = new StringBuilder();
        var inDoubleQuotes = false;
        var inSingleQuotes = false;
        var currentString = new StringBuilder();

        for (int i = 0;i < predicate.length();i++) {
            char c = predicate.charAt(i);
            char prevChar = i > 0 ? predicate.charAt(i - 1) : '\0';

            // Check if this quote is escaped
            boolean isEscaped = prevChar == '\\';

            if (c == '"' && !isEscaped && !inSingleQuotes) {
                if (inDoubleQuotes) {
                    // End of double-quoted string - convert to single quotes with placeholders
                    var escaped = currentString.toString()
                            .replace("'", SINGLE_QUOTE_PLACEHOLDER)
                            .replace("\"", DOUBLE_QUOTE_PLACEHOLDER);
                    result.append('\'').append(escaped).append('\'');
                    currentString.setLength(0);
                    inDoubleQuotes = false;
                } else {
                    // Start of double-quoted string
                    inDoubleQuotes = true;
                }
            } else if (c == '\'' && !isEscaped && !inDoubleQuotes) {
                if (inSingleQuotes) {
                    // End of single-quoted string - replace internal quotes with placeholders
                    var escaped = currentString.toString()
                            .replace("'", SINGLE_QUOTE_PLACEHOLDER)
                            .replace("\"", DOUBLE_QUOTE_PLACEHOLDER);
                    result.append('\'').append(escaped).append('\'');
                    currentString.setLength(0);
                    inSingleQuotes = false;
                } else {
                    // Start of single-quoted string
                    inSingleQuotes = true;
                }
            } else if (inDoubleQuotes || inSingleQuotes) {
                // Accumulate characters within quotes
                currentString.append(c);
            } else {
                // Outside any quotes
                result.append(c);
            }
        }

        return result.toString();
    }

    /**
     * Placeholder strings used to replace quote characters in predicates.
     * This avoids escaping issues with Undertow's predicate parser.
     */
    private static final String SINGLE_QUOTE_PLACEHOLDER = "___RESTHEART_SINGLE_QUOTE___";
    private static final String DOUBLE_QUOTE_PLACEHOLDER = "___RESTHEART_DOUBLE_QUOTE___";

    /**
     * Placeholder for a backslash in a value substituted into a predicate: a trailing backslash
     * would escape the closing quote of the literal and make the predicate unparsable.
     */
    private static final String BACKSLASH_PLACEHOLDER = "___RESTHEART_BACKSLASH___";

    /**
     * Puts the quotes back in a value that went through {@link #normalizeQuotes}: the parameter
     * of a predicate as Undertow hands it to its builder. The placeholders exist so that
     * Undertow's parser does not stumble on quotes inside a quoted string; the predicate that
     * reads the value as JSON or BSON needs the quotes themselves, as in
     * {@code bson-request-array-is-subset(key=roles, values={'"user"','"admin"'})}, where each
     * value must be a BSON string. Without this step the predicate received
     * {@code ___RESTHEART_DOUBLE_QUOTE___user___RESTHEART_DOUBLE_QUOTE___} and refused it
     * (issue #761).
     *
     * @param value a parameter value, possibly with placeholders; {@code null} is returned as is
     * @return the value with its quotes
     */
    public static String restoreQuotes(String value) {
        if (value == null) {
            return null;
        }
        return value.replace(SINGLE_QUOTE_PLACEHOLDER, "'").replace(DOUBLE_QUOTE_PLACEHOLDER, "\"").replace(BACKSLASH_PLACEHOLDER, "\\");
    }

    /**
     * Wraps a string value in single quotes for use in predicates.
     * Replaces any quotes within the string with appropriate placeholders.
     *
     * @param s
     *            The string to quote
     * @return The string wrapped in single quotes with internal quotes replaced by placeholders
     */
    private static String quote(String s) {
        // Replace quotes and backslashes with placeholders: the value stays inside its literal
        var escaped = s.replace("\\", BACKSLASH_PLACEHOLDER)
                .replace("'", SINGLE_QUOTE_PLACEHOLDER).replace("\"", DOUBLE_QUOTE_PLACEHOLDER);
        return "'".concat(escaped).concat("'");
    }

    private static final String RUV_REGEX = "\\\\\"|\"(?:\\\\\"|[^\"])*\"|'(?:\\\\'|[^'])*'|(@placeholder[^)|^,]*)";

    /**
     * Random number generator for creating unique tokens during variable substitution.
     */
    private static final Random RND_GENERATOR = new Random();

    /**
     * Generates a unique random token for temporary variable substitution.
     *
     * <p>
     * This method creates a cryptographically random string that is extremely unlikely
     * to collide with any actual content in the predicate. Used during the variable
     * removal process to ensure safe string replacement.
     * </p>
     *
     * @return A unique random string token
     */
    private static String nextToken() {
        return new BigInteger(256, RND_GENERATOR).toString(Character.MAX_RADIX);
    }

    /**
     * remove the unbound variables from the predicate
     *
     * @param prefix
     *            the prefix such as @user, or @now
     * @param predicate
     *            the predicate
     * @return the predicate without the unbound variables
     */
    static String removeUnboundVariables(String prefix, String predicate) {
        // matches prefix until , or ) in a way that we can ignore matches that are inside quotes
        // inspired by https://stackoverflow.com/a/23667311/4481670
        // regex is \\"|"(?:\\"|[^"])*"|\\'|'(?:\\'|[^'])*'|(@user[^)|^,]*)
        // where @user is the prefix

        var regex = UNBOUND_EXPR.computeIfAbsent(prefix, p -> Pattern.compile(RUV_REGEX.replaceAll("@placeholder", p)));

        var m = regex.matcher(predicate);

        var sb = new StringBuilder();

        while (m.find()) {
            // we ignore the strings delimited by "
            if (!m.group().startsWith("\"") && !m.group().startsWith("'")) {
                m.appendReplacement(sb, nextToken());
            }
        }

        m.appendTail(sb);

        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    static BsonValue fromProperties(Map<String, ? super Object> properties, String key) {
        if (key.contains(".")) {
            var first = key.substring(0, key.indexOf("."));
            var last = key.substring(key.indexOf(".") + 1);
            var subProperties = properties.get(first);

            if (subProperties != null && subProperties instanceof Map<?, ?>) {
                return fromProperties((Map<String, Object>) subProperties, last);
            } else if (subProperties != null && subProperties instanceof List<?>) {
                List<Object> list = (List<Object>) subProperties;

                // we have a list, the next subkey must be a number as in first.0 or first.0.b
                if (last.contains(".")) {
                    var next = last.substring(0, last.indexOf("."));

                    try {
                        var idx = Integer.parseInt(next);
                        var elementAtIdx = list.get(idx);
                        var afterNext = last.substring(last.indexOf(".") + 1);

                        if (elementAtIdx instanceof Map<?, ?>) {
                            return fromProperties((Map<String, Object>) elementAtIdx, afterNext);
                        } else {
                            LOGGER.warn("Key {} at {} matches an array but selected element is not an object", key,
                                    first);
                            return BsonNull.VALUE;
                        }
                    } catch (Throwable t) {
                        LOGGER.warn("Key {} at {} matches an array but following part is not a number", key, first);
                        return BsonNull.VALUE;
                    }
                } else {
                    try {
                        var idx = Integer.parseInt(last);
                        return toBson(list.get(idx));
                    } catch (Throwable t) {
                        LOGGER.error("Key {} at {} matches an array but following part is not a number", key, first);
                        return BsonNull.VALUE;
                    }
                }
            } else {
                return BsonNull.VALUE;
            }
        } else {
            if (properties.containsKey(key)) {
                return toBson(properties.get(key));
            } else {
                return BsonNull.VALUE;
            }
        }
    }

    static BsonValue toBson(Object obj) {
        if (obj == null) {
            return BsonNull.VALUE;
        }

        return switch (obj) {
            case String s -> new BsonString(s);
            case Map<?, ?> map -> {
                var ret = new BsonDocument();
                map.entrySet().stream()
                        .filter(e -> e.getKey() instanceof String)
                        .forEachOrdered(e -> ret.put((String) e.getKey(), toBson(e.getValue())));
                yield ret;
            }
            case List<?> list -> {
                var ret = new BsonArray();
                list.stream().forEachOrdered(e -> ret.add(toBson(e)));
                yield ret;
            }
            case Integer i -> new BsonInt32(i);
            case Long l -> new BsonInt64(l);
            case Double d -> new BsonDouble(d);
            case Boolean b -> new BsonBoolean(b);
            default -> {
                LOGGER.warn("Cannot convert value {} to BSON, the type {} is not supported", obj,
                        obj.getClass().getSimpleName());
                yield BsonNull.VALUE;
            }
        };
    }

    static BsonDocument getRequestObject(final MongoRequest request) {
        var properties = new BsonDocument();

        // the name of the db
        properties.put("db", request.dbName() == null
                ? BsonNull.VALUE
                : new BsonString(request.dbName()));

        // the name of the collection
        properties.put("collection", request.dbName() == null
                ? BsonNull.VALUE
                : new BsonString(request.collectionName()));

        // the _id of the document
        properties.put("_id", request.documentId() == null
                ? BsonNull.VALUE
                : request.documentId());

        // the TYPE of the resource:
        // - INVALID, ROOT, ROOT_SIZE, DB, DB_SIZE, DB_META, CHANGE_STREAM, COLLECTION,
        // - COLLECTION_SIZE, COLLECTION_META, DOCUMENT, COLLECTION_INDEXES, INDEX,
        // - FILES_BUCKET, FILES_BUCKET_SIZE, FILES_BUCKET_META, FILE, FILE_BINARY,
        // - AGGREGATION, SCHEMA, SCHEMA_STORE, SCHEMA_STORE_SIZE, SCHEMA_STORE_META,
        // - BULK_DOCUMENTS, SESSION, SESSIONS, TRANSACTIONS, TRANSACTION
        properties.put("resourceType", new BsonString(request.type().name()));

        var _userName = ExchangeAttributes.remoteUser().readAttribute(request);

        var userName = _userName != null
                ? new BsonString(_userName)
                : BsonNull.VALUE;

        // remote user
        properties.put("userName", userName);

        // dateTime
        properties.put("epochTimeStamp", new BsonDateTime(Instant.now().getEpochSecond() * 1000));

        // dateTime
        properties.put("dateTime", new BsonString(ExchangeAttributes.dateTime().readAttribute(request)));

        // local ip
        properties.put("localIp", new BsonString(ExchangeAttributes.localIp().readAttribute(request)));

        // local port
        properties.put("localPort", new BsonString(ExchangeAttributes.localPort().readAttribute(request)));

        // local server name
        properties.put("localServerName", new BsonString(ExchangeAttributes.localServerName().readAttribute(request)));

        // request query string
        properties.put("queryString", new BsonString(ExchangeAttributes.queryString().readAttribute(request)));

        // request relative path
        properties.put("relativePath", new BsonString(ExchangeAttributes.relativePath().readAttribute(request)));

        // remote ip
        properties.put("remoteIp", new BsonString(ExchangeAttributes.remoteIp().readAttribute(request)));

        // request method
        properties.put("method", new BsonString(ExchangeAttributes.requestMethod().readAttribute(request)));

        // request protocol
        properties.put("protocol", new BsonString(ExchangeAttributes.requestProtocol().readAttribute(request)));

        return properties;
    }
}
