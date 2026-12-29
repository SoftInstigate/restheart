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

import io.undertow.util.PathTemplate;
import io.undertow.util.PathTemplateMatcher;
import io.undertow.util.PathTemplateMatcher.PathMatchResult;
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
import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.SharedMetricRegistries;
import com.codahale.metrics.Timer;
import io.undertow.util.AttachmentKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
    private final List<PathTemplateMatcher<Boolean>> include = new ArrayList<>();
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
        var exchange = request.getExchange();

        if (!exchange.isComplete()) {
            final var startTime = System.currentTimeMillis();
            final var uri = request.getPath();

            // template string /{db}/{coll}
            // uri /foo/bar

            // the path was matched with the templates by resolve(), which runs just before this for the same request
            final var matchedTemplates = matched(exchange, uri);

            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("Matched path templates {}", matchedTemplates.stream().map(t -> t.getMatchedTemplate()).collect(Collectors.toList()));
            }

            try {
                exchange.addExchangeCompleteListener((httpServerExchange, nextListener) -> {
                    for (final var mt : matchedTemplates) {
                        addMetrics(mt, startTime, request, response);
                    }
                    nextListener.proceed();
                });
            } catch (Throwable t) {
                LOGGER.warn("Error adding metric collector to request {} {}", request.getMethod(), request.getPath(), t);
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
        if (Exchange.isInProcess(request.getExchange())) {
            return false;
        }

        var uri = request.getPath();
        // all the templates that match are kept for handle(): the path is matched once for each request
        final var matchedTemplates = match(uri);
        request.getExchange().putAttachment(MATCHED, matchedTemplates);
        var matchInclude = !matchedTemplates.isEmpty();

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

    private static final AttachmentKey<List<PathMatchResult<Boolean>>> MATCHED = AttachmentKey.create(List.class);

    /** @return the templates of the included paths that the path matches */
    private List<PathMatchResult<Boolean>> match(final String uri) {
        List<PathMatchResult<Boolean>> ret = null;
        for (final var ptm : this.include) {
            final var pmr = ptm.match(uri);
            if (pmr != null) {
                if (ret == null) {
                    ret = new ArrayList<>(this.include.size());
                }
                ret.add(pmr);
            }
        }
        return ret == null ? List.of() : ret;
    }

    /** @return what resolve() matched for this request, or the match made now if it did not run */
    private List<PathMatchResult<Boolean>> matched(final io.undertow.server.HttpServerExchange exchange, final String uri) {
        final var matched = exchange.removeAttachment(MATCHED);
        return matched != null ? matched : match(uri);
    }

    /**
     * What makes a timer: a request with the same template, method, status, parameters of the path and custom
     * labels is timed by the same timer. It is the key that finds the timer, in place of its name, a string
     * that was built from these at each request.
     * The parameters are those in the name, so not the wildcard {@code *}, which is the rest of the path: with it
     * each path would have a key of its own, kept for ever.
     */
    private record TimerKey(String template, Object method, int status, Map<String, String> parameters, List<MetricLabel> customLabels) {
    }

    /** A timer and the registry it is in, to see that the registry is still the one in use. */
    private record RegisteredTimer(String registryName, MetricRegistry registry, Timer timer) {
    }

    private final ConcurrentHashMap<TimerKey, RegisteredTimer> timers = new ConcurrentHashMap<>();

    /** @return the parameters that are labels of the timer: all but the wildcard; the same map when it has none */
    static Map<String, String> namedParameters(final Map<String, String> parameters) {
        if (!parameters.containsKey("*")) {
            return parameters;
        }
        if (parameters.size() == 1) {
            return Map.of();
        }
        final var ret = new HashMap<>(parameters);
        ret.remove("*");
        return ret;
    }

    /** @return how many timers are known by their key */
    int knownTimers() {
        return timers.size();
    }

    private void addMetrics(PathMatchResult<Boolean> pathTemplate, long startTime, ServiceRequest<?> request, ServiceResponse<?> response) {
        var duration = System.currentTimeMillis() - startTime;
        var status = response.getStatusCode() > 0 ? response.getStatusCode() : 200;
        var customLabels = Metrics.getMetricLabels(request);

        final var key = new TimerKey(pathTemplate.getMatchedTemplate(), request.getMethod(), status, namedParameters(pathTemplate.getParameters()), customLabels);
        var registered = timers.get(key);

        // a registry that was removed and made again does not hold the timer any more
        if (registered == null || SharedMetricRegistries.getOrCreate(registered.registryName()) != registered.registry()) {
            final var registryName = METRICS_REGISTRIES_PREFIX.concat(pathTemplate.getMatchedTemplate());
            final var registry = SharedMetricRegistries.getOrCreate(registryName);
            final var name = timerName(pathTemplate.getMatchedTemplate(), pathTemplate.getParameters(), request.getMethod().toString(), status, customLabels);
            registered = new RegisteredTimer(registryName, registry, registry.timer(name));
            // the key that is kept does not share lists and maps with the request
            timers.put(new TimerKey(key.template(), key.method(), status, Map.copyOf(key.parameters()), customLabels == null ? null : List.copyOf(customLabels)), registered);
        }

        registered.timer().update(duration, TimeUnit.MILLISECONDS);
    }

    /**
     * @return the name of the timer of a request, with its labels: it is built once for each timer
     */
    static String timerName(String template, Map<String, String> parameters, String _method, int _status, List<MetricLabel> customLabels) {
        var status = new MetricLabel("response_status_code", _status + "");
        var method = new MetricLabel("request_method", _method);
        var matchedTemplate = new MetricLabel("path_template", template);

        var t1wp = new ArrayList<MetricLabel>();
        t1wp.addAll(MetricLabel.collect(method, matchedTemplate, status));
        t1wp.addAll(pathParamLabels(parameters));

        // custom labels
        if (customLabels != null) {
            t1wp.addAll(customLabels);
        }

        return new MetricNameAndLabels("http_requests", t1wp).toString();
    }

    /**
     * @param parameters the parameters of the path template that matched the request, with their values
     * @return a label for each parameter, the wildcard excluded, in the order of the names
     */
    static List<MetricLabel> pathParamLabels(Map<String, String> parameters) {
        return parameters.entrySet().stream()
                .filter(p -> !p.getKey().equals("*"))
                .sorted(Map.Entry.comparingByKey())
                .map(param -> new MetricLabel("path_template_param_".concat(param.getKey()), param.getValue()))
                .collect(Collectors.toList());
    }
}
