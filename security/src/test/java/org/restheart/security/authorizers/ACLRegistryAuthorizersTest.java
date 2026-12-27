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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.Request;
import org.restheart.http.InMemoryExchange;

/** The authorizers that apply the predicates plugins register in the ACL registry. The registry is one for the process: each test uses its own paths. */
public class ACLRegistryAuthorizersTest {
    private static Request<?> request(final String path) {
        return ByteArrayRequest.init(new InMemoryExchange("GET", path, null));
    }

    @Test
    public void aRequestIsVetoedWhenAnyVetoPredicateMatches() {
        final var registry = ACLRegistryImpl.getInstance();
        registry.registerVeto(r -> r.path().equals("/vetoed/first"));
        registry.registerVeto(r -> r.path().equals("/vetoed/second"));

        final var vetoer = new ACLRegistryVetoer();
        assertFalse(vetoer.isAllowed(request("/vetoed/first")));
        assertFalse(vetoer.isAllowed(request("/vetoed/second")));
        assertTrue(vetoer.isAllowed(request("/free")));
        assertFalse(vetoer.isAuthenticationRequired(request("/vetoed/first")));
    }

    @Test
    public void aRequestIsAllowedWhenAnyAllowPredicateMatches() {
        final var registry = ACLRegistryImpl.getInstance();
        registry.registerAllow(r -> r.path().equals("/allowed/first"));
        registry.registerAllow(r -> r.path().equals("/allowed/second"));

        final var allower = new ACLRegistryAllower();
        assertTrue(allower.isAllowed(request("/allowed/first")));
        assertTrue(allower.isAllowed(request("/allowed/second")));
        assertFalse(allower.isAllowed(request("/other")));
    }

    @Test
    public void authenticationIsRequiredWhenEveryRequirementSaysSo() {
        final var registry = ACLRegistryImpl.getInstance();
        final var allower = new ACLRegistryAllower();
        registry.registerAuthenticationRequirement(r -> !r.path().startsWith("/public"));
        registry.registerAuthenticationRequirement(r -> !r.path().equals("/open"));

        assertTrue(allower.isAuthenticationRequired(request("/private")));
        assertFalse(allower.isAuthenticationRequired(request("/public/page")));
        assertFalse(allower.isAuthenticationRequired(request("/open")));
    }
}
