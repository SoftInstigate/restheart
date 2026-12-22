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
package org.restheart.handlers.injectors;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import org.restheart.security.Account;
import java.util.List;
import java.util.Map;
import org.restheart.exchange.Request;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.security.BaseAccount;

/**
 * Adds the following X-Forwarded custom headers to the proxied request:
 *
 * 'X-Forwarded-Account-Id', 'X-Forwarded-Account-Roles' and other headers set
 * with Response.addXForwardedHeader()
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 *
 */
public class XForwardedHeadersInjector extends PipelinedHandler {

    public static String getXForwardedHeaderName(String suffix) {
        return "X-Forwarded-".concat(suffix);
    }

    public static String getXForwardedAccountIdHeaderName() {
        return getXForwardedHeaderName("Account-Id");
    }

    public static String getXForwardedRolesHeaderName() {
        return getXForwardedHeaderName("Account-Roles");
    }

    /**
     * Creates a new instance of AccountHeadersInjector
     *
     * @param next
     */
    public XForwardedHeadersInjector(PipelinedHandler next) {
        super(next);
    }

    /**
     * Creates a new instance of AccountHeadersInjector
     *
     */
    public XForwardedHeadersInjector() {
        super(null);
    }

    /**
     *
     * @param exchange
     * @throws Exception
     */
    @Override
    @SuppressWarnings("unchecked")
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        if (org.restheart.exchange.Exchange.securityContext(httpExchange) != null
                && org.restheart.exchange.Exchange.securityContext(httpExchange)
                .account() != null) {
            Account a = org.restheart.exchange.Exchange.securityContext(httpExchange).account();

            // remove sensitive X-Forwarded headers from request
            // to avoid clients to control headers such as X-Forwarded-Account-Id
            httpExchange.requestHeaders().remove(getXForwardedAccountIdHeaderName());
            httpExchange.requestHeaders().remove(getXForwardedRolesHeaderName());

            Map<String, List<String>> xfhs = Request.of(httpExchange).xForwardedHeaders();

            if (xfhs != null) {
                xfhs.entrySet().stream()
                        .forEachOrdered(m -> httpExchange.requestHeaders()
                                .remove(m.getKey()));
            }

            // add X-Forwarded headers
            if (a.principal() != null) {
                httpExchange.requestHeaders()
                        .add(getXForwardedAccountIdHeaderName(),
                                a.principal().getName());
            }

            if (a instanceof BaseAccount && ((BaseAccount) a).roles() != null) {
                ((BaseAccount) a).roles()
                        .stream().forEachOrdered(role -> httpExchange.requestHeaders()
                        .add(getXForwardedRolesHeaderName(), role));

            }

            if (xfhs != null) {
                xfhs.entrySet().stream()
                        .forEachOrdered(m -> {
                            m.getValue().stream().forEachOrdered(v
                                    -> httpExchange.requestHeaders().set(getXForwardedHeaderName(m.getKey()),
                                            v));
                        });
            }
        }

        next(httpExchange);
    }
}
