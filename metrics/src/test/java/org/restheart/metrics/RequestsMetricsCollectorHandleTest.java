/*-
 * ========================LICENSE_START=================================
 * restheart-metrics
 * %%
 * Copyright (C) 2023 - 2026 SoftInstigate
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
package org.restheart.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.restheart.metrics.MetricsService.METRICS_REGISTRIES_PREFIX;

import com.codahale.metrics.SharedMetricRegistries;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.ByteArrayResponse;
import org.restheart.http.InMemoryExchange;

public class RequestsMetricsCollectorHandleTest {
    private static RequestsMetricsCollector collector(final String... include) throws Exception {
        var collector = new RequestsMetricsCollector();
        var config = RequestsMetricsCollector.class.getDeclaredField("config");
        config.setAccessible(true);
        config.set(collector, Map.<String, Object>of("include", List.of(include), "exclude", List.of()));
        var init = RequestsMetricsCollector.class.getDeclaredMethod("onInit");
        init.setAccessible(true);
        init.invoke(collector);
        return collector;
    }

    @Test
    public void aRequestIsTimedWithTheParametersOfItsPath_inTheOrderOfTheirNames() throws Exception {
        final var template = "/{tenant}/{coll}/{doc}";
        final var registry = METRICS_REGISTRIES_PREFIX.concat(template);
        SharedMetricRegistries.remove(registry);

        final var exchange = new InMemoryExchange("GET", "/acme/todos/1", null);
        final var request = ByteArrayRequest.init(exchange);
        final var response = ByteArrayResponse.init(exchange);
        final var collector = collector(template, "/*");

        assertTrue(collector.resolve(request, response));
        collector.handle(request, response);
        exchange.end();

        final var timers = SharedMetricRegistries.getOrCreate(registry).getTimers();
        assertEquals(1, timers.size(), "one timer for the request: " + timers.keySet());
        final var name = timers.firstKey();
        assertEquals(1, timers.get(name).getCount());
        final int coll = name.indexOf("path_template_param_coll");
        final int doc = name.indexOf("path_template_param_doc");
        final int tenant = name.indexOf("path_template_param_tenant");
        assertTrue(coll >= 0 && coll < doc && doc < tenant, "the parameters, by name: " + name);
        assertTrue(name.contains("acme") && name.contains("todos"), name);
        assertEquals(1, SharedMetricRegistries.getOrCreate(METRICS_REGISTRIES_PREFIX.concat("/*")).getTimers().values().iterator().next().getCount());
    }
}
