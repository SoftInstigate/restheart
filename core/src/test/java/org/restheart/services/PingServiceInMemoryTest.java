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
package org.restheart.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.BufferedResponseBody;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.ByteArrayResponse;
import org.restheart.http.InMemoryExchange;

/**
 * The real PingService handles a request built in memory, with no HTTP server and no Undertow
 * exchange: the condition #860 set for the first part of the port.
 */
class PingServiceInMemoryTest {
    private static PingService ping(Map<String, Object> config) throws Exception {
        var ping = new PingService();
        Field f = PingService.class.getDeclaredField("config");
        f.setAccessible(true);
        f.set(ping, config);
        ping.setup();
        return ping;
    }

    @Test
    void getAnswersWithTheMessageOnAnInMemoryExchange() throws Exception {
        var exchange = new InMemoryExchange("GET", "/ping", null);
        exchange.requestHeaders().set("Host", "example.org").set("X-Forwarded-For", "203.0.113.7, 10.0.0.1");

        var request = ByteArrayRequest.init(exchange);
        var response = ByteArrayResponse.init(exchange);
        ping(Map.of("msg", "hello from memory")).handle(request, response);

        assertEquals(200, response.status());
        assertEquals("application/json", response.contentType());

        var body = new BufferedResponseBody();
        response.sendContent(body);
        var text = body.toUtf8String();
        assertTrue(text.contains("\"message\": \"hello from memory\""), text);
        assertTrue(text.contains("\"client_ip\": \"203.0.113.7\""), text);
        assertTrue(text.contains("\"host\": \"example.org\""), text);
    }

    @Test
    void anUnsupportedMethodIsNotImplemented() throws Exception {
        var exchange = new InMemoryExchange("DELETE", "/ping", "x".getBytes(StandardCharsets.UTF_8));
        var response = ByteArrayResponse.init(exchange);
        ping(Map.of()).handle(ByteArrayRequest.init(exchange), response);

        assertEquals(501, response.status());
    }
}
