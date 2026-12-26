/*-
 * ========================LICENSE_START=================================
 * restheart-metrics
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

package org.restheart.metrics;

import org.restheart.path.PathTemplate;
import org.restheart.path.PathTemplateMatcher;
import org.restheart.path.PathTemplateMatcher.PathMatchResult;
import org.restheart.exchange.Exchange;
import org.restheart.exchange.ServiceRequest;
import org.restheart.exchange.ServiceResponse;
import org.restheart.plugins.Inject;
import org.restheart.plugins.InterceptPoint;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.WildcardInterceptor;
import static org.restheart.metrics.MetricsService.METRICS_REGISTRIES_PREFIX;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.codahale.metrics.SharedMetricRegistries;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@RegisterPlugin(name = "requestsMetricsCollector",
        description = "collects http requests metrics",
        interceptPoint = InterceptPoint.REQUEST_BEFORE_AUTH,
        enabledByDefault = false)
public class RequestsMetricsCollector implements WildcardInterceptor {
    private static final Logger LOGGER = LoggerFactory.getLogger(RequestsMetricsCollector.class);

    @Inject("config")
    private Map<String, Object> config;

    // include is a set because we want to check all path templates that match the request
    private final Set<PathTemplateMatcher<Boolean>> include = new HashSet<>();
    private final PathTemplateMatcher<Boolean> exclude = new PathTemplateMatcher<>();

    @OnInit
    public void onInit() {
        List<String> _include = argOrDefault(config, "include", new ArrayList<>());
        List<String> _exclude = argOrDefault(config, "exclude", new ArrayList<>());

        _include.stream().map(path -> {
            try {
                var ret = PathTemplate.create(path);
                LOGGER.debug("Add include path {}", ret.getTemplateString());
                return ret;
            } catch (Throwable t) {
                LOGGER.warn("Wrong include path {}", path, t);
                return null;
            }
        })
                .filter(pathTemplate -> pathTemplate != null)
                .forEach(pathTemplate -> {
                    final var ptm = new PathTemplateMatcher<Boolean>();
                    ptm.add(pathTemplate, true);
                    this.include.add(ptm);
                });

        _exclude.stream().map(path -> {
            try {
                var ret = PathTemplate.create(path);
                LOGGER.debug("Add exclude path {}", ret.getTemplateString());
                return ret;
            } catch (Throwable t) {
                LOGGER.warn("Wrong exclude path {}", path, t);
                return null;
            }
        })
                .filter(pathTemplate -> pathTemplate != null)
                .forEach(pathTemplate -> this.exclude.add(pathTemplate, true));
    }

    @Override
    public void handle(ServiceRequest<?> request, ServiceResponse<?> response) throws Exception {
        var exchange = request.http();

        if (!exchange.isComplete()) {
            final var startTime = System.currentTimeMillis();
            final var uri = request.path();

            // template string /{db}/{coll}
            // uri /foo/bar

            // loops, not streams: this runs at each request
            final var matchedTemplates = new ArrayList<PathMatchResult<Boolean>>(this.include.size());
            for (final var ptm : this.include) {
                final var pmr = ptm.match(uri);
                if (pmr != null) {
                    matchedTemplates.add(pmr);
                }
            }

            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("Matched path templates {}", matchedTemplates.stream().map(t -> t.getMatchedTemplate()).collect(Collectors.toList()));
            }

            try {
                exchange.onComplete(() -> {
                    for (final var mt : matchedTemplates) {
                        addMetrics(mt, startTime, request, response);
                    }
                });
            } catch (Throwable t) {
                LOGGER.warn("Error adding metric collector to request {} {}", request.method(), request.path(), t);
            }
        }
    }

    @Override
    public boolean resolve(ServiceRequest<?> request, ServiceResponse<?> response) {
        // A request RESTHeart dispatched to itself is the second half of one operation, not a
        // second operation: the MCP call_api tool and resources/read run an action through the
        // whole chain in-process, and the /mcp request that asked for it is already counted.
        // Timing both makes one agent call look like two, which is what a deployment bills on.
        // Same condition RequestLogger uses to keep one log line per operation.
        if (Exchange.isInProcess(request.http())) {
            return false;
        }

        var uri = request.path();
        var matchInclude = false;
        for (final var ptm : this.include) {
            if (ptm.match(uri) != null) {
                matchInclude = true;
                break;
            }
        }

        if (matchInclude) {
            var matchExclude = this.exclude.match(uri);

            if (matchExclude != null && matchExclude.getValue()) {
                LOGGER.debug("Matched exclude path {}", matchExclude.getMatchedTemplate());
                LOGGER.debug("Return false since matched exclude path {}", matchExclude.getMatchedTemplate());
                return false;
            }

            LOGGER.debug("Return true since matched include paths");
            return true;
        }

        LOGGER.debug("Return false since did't match any include path");
        return false;
    }

    private void addMetrics(PathMatchResult<Boolean> pathTemplate, long startTime, ServiceRequest<?> request, ServiceResponse<?> response) {
        var registyName = METRICS_REGISTRIES_PREFIX.concat(pathTemplate.getMatchedTemplate());
        var registry = SharedMetricRegistries.getOrCreate(registyName);
        var duration = System.currentTimeMillis() - startTime;
        var _status = response.status() > 0 ? response.status() : 200;

        var status = new MetricLabel("response_status_code", _status + "");
        var method = new MetricLabel("request_method", request.method().toString());
        var matchedTemplate = new MetricLabel("path_template", pathTemplate.getMatchedTemplate());

        var t1wp = new ArrayList<MetricLabel>();
        t1wp.addAll(MetricLabel.collect(method, matchedTemplate, status));

        // the parameters of the path, by name: the name of the timer must not depend on the order in the template
        final var parameters = pathTemplate.getParameters();
        if (parameters.size() == 1) {
            final var param = parameters.entrySet().iterator().next();
            if (!param.getKey().equals("*")) {
                t1wp.add(new MetricLabel("path_template_param_".concat(param.getKey()), param.getValue()));
            }
        } else if (!parameters.isEmpty()) {
            for (final var param : new TreeMap<>(parameters).entrySet()) {
                if (!param.getKey().equals("*")) {
                    t1wp.add(new MetricLabel("path_template_param_".concat(param.getKey()), param.getValue()));
                }
            }
        }

        // custom labels
        var customLabels = Metrics.getMetricLabels(request);
        if (customLabels != null) {
            t1wp.addAll(customLabels);
        }

        registry.timer(new MetricNameAndLabels("http_requests", t1wp).toString()).update(duration, TimeUnit.MILLISECONDS);
    }
}
