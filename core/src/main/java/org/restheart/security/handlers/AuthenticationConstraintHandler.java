/*-
 * ========================LICENSE_START=================================
 * restheart-core
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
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
package org.restheart.security.handlers;

import org.restheart.http.HttpExchange;
import java.util.Set;
import java.util.stream.Collectors;

import org.restheart.exchange.Request;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.plugins.PluginRecord;
import org.restheart.plugins.security.Authorizer;
import org.restheart.plugins.security.Authorizer.TYPE;
import org.restheart.utils.PluginUtils;

import com.google.common.collect.Sets;


/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class AuthenticationConstraintHandler extends PipelinedHandler {

    private final Set<Authorizer> allowers;

    /**
     *
     * @param next
     * @param authorizers
     */
    public AuthenticationConstraintHandler(PipelinedHandler next, Set<PluginRecord<Authorizer>> authorizers) {
        super(next);
        this.allowers = authorizers == null
                ? Sets.newHashSet()
                : authorizers.stream()
                .filter(a -> a.isEnabled())
                .filter(a -> a.instance() != null)
                .map(a -> a.instance())
                .filter(a -> PluginUtils.authorizerType(a) == TYPE.ALLOWER)
                .collect(Collectors.toSet());
    }

    /**
     *
     * @param exchange
     * @return true if all enabled authorizers of type ALLOWER require authentication
     */
    protected boolean isAuthenticationRequired(final org.restheart.http.HttpExchange exchange) {
        if (this.allowers.isEmpty()) {
            return false;
        }

        // A loop, not a stream: this runs on every request, and in some runs the compiler of GraalVM
        // compiled the stream and discarded the result over and over, with 25% fewer requests served
        final var request = Request.of(exchange);
        for (final var allower : this.allowers) {
            if (!allower.isAuthenticationRequired(request)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        if (isAuthenticationRequired(httpExchange)) {
            org.restheart.exchange.Exchange.securityContext(httpExchange).requireAuthentication();
        }

        next(httpExchange);
    }
}
