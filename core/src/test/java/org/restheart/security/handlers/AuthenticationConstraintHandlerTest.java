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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.PipelineInfo;
import org.restheart.exchange.PipelineInfo.PIPELINE_TYPE;
import org.restheart.exchange.Request;
import org.restheart.http.InMemoryExchange;
import org.restheart.plugins.PluginRecord;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.security.Authorizer;

/** Authentication is required when every enabled authorizer that can allow a request requires it. */
public class AuthenticationConstraintHandlerTest {
    @RegisterPlugin(name = "allower", description = "allower")
    static class Allower implements Authorizer {
        private final boolean required;

        Allower(final boolean required) {
            this.required = required;
        }

        @Override
        public boolean isAllowed(final Request<?> request) {
            return true;
        }

        @Override
        public boolean isAuthenticationRequired(final Request<?> request) {
            return required;
        }
    }

    @RegisterPlugin(name = "vetoer", description = "vetoer", authorizerType = Authorizer.TYPE.VETOER)
    static class Vetoer extends Allower {
        Vetoer() {
            super(false);
        }
    }

    private static boolean required(final Authorizer... authorizers) {
        final Set<PluginRecord<Authorizer>> records = new HashSet<>();
        for (final var a : authorizers) {
            records.add(new PluginRecord<>(a.getClass().getSimpleName() + records.size(), "", true, true, a.getClass().getName(), a, Map.of()));
        }
        final var exchange = new InMemoryExchange("GET", "/ping", null);
        Request.pipelineInfo(exchange, new PipelineInfo(PIPELINE_TYPE.SERVICE, "/ping", "ping"));
        ByteArrayRequest.init(exchange);
        return new AuthenticationConstraintHandler(null, records).isAuthenticationRequired(exchange);
    }

    @Test
    public void requiredWhenEveryAllowerRequiresIt() {
        assertTrue(required(new Allower(true)));
        assertTrue(required(new Allower(true), new Allower(true)));
        assertTrue(required(new Allower(true), new Vetoer()), "a vetoer has no say");
    }

    @Test
    public void notRequiredWhenOneAllowerDoesNot() {
        assertFalse(required(new Allower(true), new Allower(false)));
        assertFalse(required(new Allower(false), new Allower(true)));
    }

    @Test
    public void notRequiredWithoutAllowers() {
        assertFalse(required());
        assertFalse(required(new Vetoer()));
    }
}
