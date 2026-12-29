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

    private static void request(final RequestsMetricsCollector collector, final String method, final String path, final int status, final boolean resolveFirst) throws Exception {
        final var exchange = new InMemoryExchange(method, path, null);
        final var request = ByteArrayRequest.init(exchange);
        final var response = ByteArrayResponse.init(exchange);
        if (resolveFirst) {
            assertTrue(collector.resolve(request, response));
        }
        collector.handle(request, response);
        response.status(status);
        exchange.end();
    }

    @Test
    public void theRequestsAlikeAreTimedByOneTimer_whoseNameIsBuiltAsBefore() throws Exception {
        final var template = "/alike/{coll}";
        final var registry = METRICS_REGISTRIES_PREFIX.concat(template);
        SharedMetricRegistries.remove(registry);
        final var collector = collector(template);

        for (int i = 0;i < 5;i++) {
            request(collector, "GET", "/alike/todos", 200, true);
        }
        // without resolve(): the path is matched by handle()
        request(collector, "GET", "/alike/todos", 200, false);
        request(collector, "GET", "/alike/todos", 404, true);
        request(collector, "POST", "/alike/todos", 200, true);
        request(collector, "GET", "/alike/notes", 200, true);

        final var timers = SharedMetricRegistries.getOrCreate(registry).getTimers();
        assertEquals(4, timers.size(), "a timer for each method, status and collection: " + timers.keySet());

        // the name is the one the collector has always given: Prometheus reads the labels from it
        final var name = new org.restheart.metrics.MetricNameAndLabels("http_requests", List.of(
                new org.restheart.metrics.MetricLabel("request_method", "GET"),
                new org.restheart.metrics.MetricLabel("path_template", template),
                new org.restheart.metrics.MetricLabel("response_status_code", "200"),
                new org.restheart.metrics.MetricLabel("path_template_param_coll", "todos"))).toString();
        assertTrue(timers.containsKey(name), name + " in " + timers.keySet());
        assertEquals(6, timers.get(name).getCount());
    }

    @Test
    public void whenTheRegistryIsRemovedTheRequestsAreTimedInTheNewOne() throws Exception {
        final var template = "/removed/*";
        final var registry = METRICS_REGISTRIES_PREFIX.concat(template);
        SharedMetricRegistries.remove(registry);
        final var collector = collector(template);

        request(collector, "GET", "/removed/a", 200, true);
        request(collector, "GET", "/removed/a", 200, true);
        assertEquals(2, SharedMetricRegistries.getOrCreate(registry).getTimers().values().iterator().next().getCount());

        SharedMetricRegistries.remove(registry);
        request(collector, "GET", "/removed/a", 200, true);
        final var timers = SharedMetricRegistries.getOrCreate(registry).getTimers();
        assertEquals(1, timers.size());
        assertEquals(1, timers.values().iterator().next().getCount());
    }

    /** With the wildcard in the key each path would add a timer to the ones the collector knows, and none would leave. */
    @Test
    public void theRestOfThePathIsNotInTheKeyOfATimer_soManyPathsDoNotMakeManyKeys() throws Exception {
        final var template = "/many/*";
        final var registry = METRICS_REGISTRIES_PREFIX.concat(template);
        SharedMetricRegistries.remove(registry);
        final var collector = collector(template);

        for (int i = 0;i < 1000;i++) {
            request(collector, "GET", "/many/doc" + i + "/" + i, 200, true);
        }

        assertEquals(1, collector.knownTimers(), "one key for a thousand paths");
        final var timers = SharedMetricRegistries.getOrCreate(registry).getTimers();
        assertEquals(1, timers.size());
        assertEquals(1000, timers.values().iterator().next().getCount());
    }

    @Test
    public void theParametersWithANameStayInTheKey_theWildcardDoesNot() throws Exception {
        final var template = "/named/{coll}/*";
        final var registry = METRICS_REGISTRIES_PREFIX.concat(template);
        SharedMetricRegistries.remove(registry);
        final var collector = collector(template);

        for (int i = 0;i < 100;i++) {
            request(collector, "GET", "/named/todos/" + i, 200, true);
            request(collector, "GET", "/named/notes/" + i, 200, true);
        }

        assertEquals(2, collector.knownTimers(), "a key for each collection");
        assertEquals(2, SharedMetricRegistries.getOrCreate(registry).getTimers().size());
        assertEquals(Map.of("coll", "todos"), RequestsMetricsCollector.namedParameters(Map.of("coll", "todos", "*", "1/2")));
        assertEquals(Map.of(), RequestsMetricsCollector.namedParameters(Map.of("*", "1/2")));
    }
}
