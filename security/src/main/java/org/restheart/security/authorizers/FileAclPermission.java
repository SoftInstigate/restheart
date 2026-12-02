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
package org.restheart.security.authorizers;

import static org.restheart.plugins.ConfigurablePlugin.argValue;

import java.util.Optional;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.restheart.configuration.ConfigurationException;
import org.restheart.security.AclBody;
import org.restheart.security.AclVarsInterpolator;
import org.restheart.security.BaseAclPermission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/**
 * ACL Permission that specifies the conditions that are necessary to perform
 * the request
 *
 * The request is authorized if AclPermission.resolve() to true
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class FileAclPermission extends BaseAclPermission {
    private static final Logger LOGGER = LoggerFactory.getLogger(FileAclPermission.class);
    private final String requestPredicate;

    private FileAclPermission(String requestPredicate, Set<String> roles, int priority, Map<String, Object> raw) throws ConfigurationException {
        // a bulk POST is authorized if every element is, each read as the body (#847)
        super(req -> AclBody.allElements(req, r -> AclVarsInterpolator.interpolatePredicate(r, requestPredicate, FileAclPermission.class.getClassLoader()).resolve(r.getExchange())), roles, priority, raw);
        this.requestPredicate = requestPredicate;
    }

    @Override
    public Optional<String> predicateSource() {
        return Optional.ofNullable(requestPredicate);
    }

    /**
     * build acl permission from file definition
     *
     * @param seq
     * @param args
     * @throws ConfigurationException
     */
    static FileAclPermission build(Map<String, Object> args) throws ConfigurationException {
        var roles = new LinkedHashSet<String>();

        if (args.containsKey("role") && args.containsKey("roles")) {
            throw new ConfigurationException("Wrong permission: it specifies both 'role' and 'roles'; it requires just one or the other.");
        } else if (args.containsKey("role")) {
            roles.add(argValue(args, "role"));
        } else if (args.containsKey("roles")) {
            roles.addAll(argValue(args, "roles"));
        } else {
            throw new ConfigurationException("Wrong permission: does not specify 'role' or 'roles'.");
        }

        if (!args.containsKey("predicate")) {
            throw new ConfigurationException("Wrong permission: missing 'predicate'");
        }

        String argPredicate = argValue(args, "predicate");

        if (argPredicate == null) {
            throw new ConfigurationException("Wrong permission: 'predicate' cannot be null");
        }

        try {
            // check predicate, with its ACL variables masked: they are substituted per request,
            // and their syntax is not the predicate language's — see AclVarsInterpolator.
            AclVarsInterpolator.validatePredicate(argPredicate, FileAclPermission.class.getClassLoader());
        } catch (Throwable t) {
            throw new ConfigurationException("Wrong permission: invalid predicate: " + argPredicate, t);
        }

        int priority;

        if (args.containsKey("priority")) {
            priority = argValue(args, "priority");
        } else {
            LOGGER.debug("Predicate {} {} doesn't have priority; setting it to the lowest priority", roles, argPredicate);
            // the lowest priority: permissions are evaluated from the highest priority down, so a
            // permission without one is considered last
            priority = Integer.MIN_VALUE;
        }

        return new FileAclPermission(argPredicate, roles, priority, args);
    }

    /**
     *
     * @return the requestPredicate
     */
    public String getRequestPredicate() {
        return requestPredicate;
    }
}
