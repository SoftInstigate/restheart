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

import java.util.LinkedHashMap;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A request on a path template with two or more parameters must be counted: its labels used to be
 * sorted as map entries, which are not comparable, so the collector threw a ClassCastException and
 * no metric was recorded for the request.
 */
public class RequestsMetricsCollectorLabelsTest {
    @Test
    public void theParametersOfThePathBecomeLabels_inTheOrderOfTheirNames() {
        var parameters = new LinkedHashMap<String, String>();
        parameters.put("tenant", "acme");
        parameters.put("coll", "todos");
        parameters.put("*", "1/2");
        parameters.put("doc", "1");

        assertEquals(List.of(
                new MetricLabel("path_template_param_coll", "todos"),
                new MetricLabel("path_template_param_doc", "1"),
                new MetricLabel("path_template_param_tenant", "acme")),
                RequestsMetricsCollector.pathParamLabels(parameters));
    }

    @Test
    public void onePathParameter_oneLabel() {
        var parameters = new LinkedHashMap<String, String>();
        parameters.put("tenant", "acme");

        assertEquals(List.of(new MetricLabel("path_template_param_tenant", "acme")), RequestsMetricsCollector.pathParamLabels(parameters));
    }

    @org.junit.jupiter.api.Test
    public void theNameOfATimerIsBuiltAsBefore() {
        // Prometheus reads the labels from the name: it must not change
        final var expected = new MetricNameAndLabels("http_requests", java.util.List.of(
                new MetricLabel("request_method", "GET"),
                new MetricLabel("path_template", "/{tenant}/{coll}"),
                new MetricLabel("response_status_code", "200"),
                new MetricLabel("path_template_param_coll", "todos"),
                new MetricLabel("path_template_param_tenant", "acme"),
                new MetricLabel("plan", "free"))).toString();

        final var parameters = new java.util.LinkedHashMap<String, String>();
        parameters.put("tenant", "acme");
        parameters.put("coll", "todos");
        parameters.put("*", "rest");

        org.junit.jupiter.api.Assertions.assertEquals(expected, RequestsMetricsCollector.timerName("/{tenant}/{coll}", parameters, "GET", 200,
                java.util.List.of(new MetricLabel("plan", "free"))));
    }

    /**
     * The key that finds the timer of a request has the parameters that are in its name, not the wildcard: that is
     * the rest of the path, and with it each path would have a key of its own, kept for ever.
     */
    @Test
    public void theRestOfThePathIsNotInTheKeyOfATimer() {
        assertEquals(java.util.Map.of(), RequestsMetricsCollector.namedParameters(java.util.Map.of("*", "todos/1")));
        assertEquals(java.util.Map.of("coll", "todos"), RequestsMetricsCollector.namedParameters(java.util.Map.of("coll", "todos", "*", "1/2")));

        final var named = java.util.Map.of("coll", "todos", "doc", "1");
        org.junit.jupiter.api.Assertions.assertSame(named, RequestsMetricsCollector.namedParameters(named), "no copy when there is no wildcard");

        // a thousand paths under a wildcard make one key
        final var keys = new java.util.HashSet<java.util.Map<String, String>>();
        for (int i = 0;i < 1000;i++) {
            keys.add(RequestsMetricsCollector.namedParameters(java.util.Map.of("*", "doc" + i)));
        }
        assertEquals(1, keys.size());
    }
}
