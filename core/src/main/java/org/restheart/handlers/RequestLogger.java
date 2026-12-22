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
package org.restheart.handlers;

import org.restheart.http.HttpExchange;
import static org.fusesource.jansi.Ansi.ansi;
import static org.fusesource.jansi.Ansi.Color.GREEN;
import static org.fusesource.jansi.Ansi.Color.RED;
import static org.restheart.plugins.security.TokenManager.AUTH_TOKEN_HEADER;

import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.restheart.Bootstrapper;
import org.restheart.configuration.Configuration;
import org.restheart.exchange.Exchange;
import org.restheart.exchange.PipelineInfo;
import org.restheart.exchange.Request;
import org.restheart.exchange.Response;
import org.restheart.logging.RequestPhaseContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import org.restheart.security.SecurityContext;

/**
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
 */
public class RequestLogger extends PipelinedHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(RequestLogger.class);

    // Last logged time for excluded requests per pattern (in milliseconds)
    private static final ConcurrentHashMap<String, Long> LAST_LOGGED_TIME = new ConcurrentHashMap<>();

    // Cache compiled regex patterns to avoid recompilation
    private static final ConcurrentHashMap<String, Pattern> PATTERN_CACHE = new ConcurrentHashMap<>();

    // Constants for time calculations to avoid repeated multiplication
    private static final long MINUTES_TO_MS = 60 * 1000;

    // Cache color formatting strings to avoid repeated ansi() object creation
    private static final String RED_BOLD_FORMAT = ansi().fg(RED).bold().toString();
    private static final String GREEN_BOLD_FORMAT = ansi().fg(GREEN).bold().toString();
    private static final String RESET_FORMAT = ansi().reset().toString();

    // Cache immutable configuration values to avoid repeated access
    private final int requestsLogMode;
    private final List<String> requestsLogExcludePatterns;
    private final long requestsLogExcludeInterval;
    private final long requestsLogExcludeIntervalMs; // Pre-calculated interval in milliseconds

    // Optimization flag: true if there are exclusion patterns to check
    private final boolean hasExclusionPatterns;

    /**
     * Creates a new instance of RequestLoggerHandler
     *
     */
    public RequestLogger() {
        this(null);
    }

    /**
     * Creates a new instance of RequestLoggerHandler
     *
     * @param next
     */
    public RequestLogger(final PipelinedHandler next) {
        super(next);
        // Cache immutable configuration values at startup
        final Configuration config = Bootstrapper.getConfiguration();
        if (config != null) {
            this.requestsLogMode = config.logging().requestsLogMode();
            this.requestsLogExcludePatterns = config.logging().requestsLogExcludePatterns();
            this.requestsLogExcludeInterval = config.logging().requestsLogExcludeInterval();
            this.requestsLogExcludeIntervalMs = requestsLogExcludeInterval * MINUTES_TO_MS; // Pre-calculate
            this.hasExclusionPatterns = !requestsLogExcludePatterns.isEmpty();
        } else {
            // Fallback for testing scenarios where configuration is not available
            this.requestsLogMode = 0;
            this.requestsLogExcludePatterns = java.util.Collections.emptyList();
            this.requestsLogExcludeInterval = 0;
            this.requestsLogExcludeIntervalMs = 0;
            this.hasExclusionPatterns = false;
        }
    }

    /**
     *
     * @param exchange
     * @throws Exception
     */
    @Override
    public void handleRequest(final HttpExchange exchange) throws Exception {
        // Use ScopedValue to set the exchange for the entire request processing pipeline
        RequestPhaseContext.runWithExchange(exchange, () -> {
            // an in-process request is the server calling itself: its outer request is already logged
            if (requestsLogMode > 0 && LOGGER.isInfoEnabled() && !Exchange.isInProcess(exchange)) {
                // Optimization: only check for exclusion patterns if any are configured
                if (hasExclusionPatterns) {
                    // Check if the request path should be excluded from logging
                    final String requestPath = exchange.path();
                    final String matchedPattern = findMatchingPattern(requestPath);

                    if (matchedPattern != null) {
                        // Request matches an exclusion pattern
                        handleExcludedRequest(exchange, matchedPattern);
                    } else {
                        // Normal request - log it
                        dumpExchange(exchange, requestsLogMode);
                    }
                } else {
                    // No exclusion patterns configured - always log
                    dumpExchange(exchange, requestsLogMode);
                }
            }

            next(exchange);
        });
    }

    /**
     * Finds the first pattern that matches the request path
     * 
     * @param requestPath
     * the request path to check
     * @return the matching pattern or null if no match
     */
    private String findMatchingPattern(final String requestPath) {
        // Early exit optimization for empty patterns (should not happen due to hasExclusionPatterns check)
        if (requestsLogExcludePatterns.isEmpty()) {
            return null;
        }

        // Optimize for single pattern case (very common scenario)
        if (requestsLogExcludePatterns.size() == 1) {
            final String pattern = requestsLogExcludePatterns.get(0);
            return matchesPattern(requestPath, pattern)
                    ? pattern
                    : null;
        }

        // Multiple patterns - use stream for flexibility
        return requestsLogExcludePatterns.stream()
                .filter(pattern -> matchesPattern(requestPath, pattern))
                .findFirst()
                .orElse(null);
    }

    /**
     * Handles an excluded request with time-based logging
     * 
     * @param exchange
     * the HTTP exchange
     * @param requestPath
     * the request path
     * @param matchedPattern
     * the pattern that matched
     */
    private void handleExcludedRequest(final HttpExchange exchange, final String matchedPattern) {
        final long now = System.currentTimeMillis();

        // Use putIfAbsent for thread-safe first-time detection
        final Long previousValue = LAST_LOGGED_TIME.putIfAbsent(matchedPattern, now);

        if (previousValue == null) {
            // This thread was first to add the pattern
            if (requestsLogExcludeInterval <= 0) {
                LOGGER.info("First excluded request for pattern '{}' (logging disabled for subsequent requests):",
                        matchedPattern);
            } else {
                LOGGER.info("First excluded request for pattern '{}' (will log again every {} minutes):",
                        matchedPattern, requestsLogExcludeInterval);
            }
            dumpExchange(exchange, requestsLogMode);
        } else if (requestsLogExcludeInterval > 0 && (now - previousValue) >= requestsLogExcludeIntervalMs
                && LAST_LOGGED_TIME.replace(matchedPattern, previousValue, now)) {
            final long minutesElapsed = (now - previousValue) / MINUTES_TO_MS;
            LOGGER.info("Excluded request for pattern '{}' (last logged {} minutes ago):",
                    matchedPattern, minutesElapsed);
            dumpExchange(exchange, requestsLogMode);
        }
    }

    /**
     * Checks if a request path matches an exclusion pattern.
     * Supports exact matches and simple wildcard patterns with '*'.
     * 
     * @param requestPath
     * the request path to check
     * @param pattern
     * the exclusion pattern
     * @return true if the path matches the pattern
     */
    private boolean matchesPattern(final String requestPath, final String pattern) {
        if (pattern.equals(requestPath)) {
            // Exact match
            return true;
        }

        // Check for wildcard patterns more efficiently using indexOf instead of contains
        final int wildcardIndex = pattern.indexOf('*');
        if (wildcardIndex >= 0) {
            // Use cached compiled patterns to avoid recompilation
            final Pattern compiledPattern = PATTERN_CACHE.computeIfAbsent(pattern, p -> {
                final String regexPattern = p
                        .replace(".", "\\.")
                        .replace("*", ".*");
                return Pattern.compile(regexPattern);
            });
            return compiledPattern.matcher(requestPath).matches();
        }
        return false;
    }

    /**
     * dumpExchange
     *
     * Log a complete dump of the HttpExchange (both Request and Response)
     *
     * @param exchange
     * the HttpExchange
     * @param logLevel
     * it can be 0, 1 or 2
     */
    protected void dumpExchange(final HttpExchange exchange, final Integer logLevel) {
        if (logLevel < 1) {
            return;
        }

        // Pre-allocate StringBuilder with appropriate capacity based on log level
        final StringBuilder sb = new StringBuilder(logLevel == 1
                ? 256
                : 2048);
        final var startTime = Request.startTime(exchange);
        final long start = startTime != null
                ? startTime
                : System.currentTimeMillis();

        if (logLevel == 1) {
            logRequestSummary(exchange, sb);
        } else if (logLevel >= 2) {
            logRequestPipelineInfo(exchange, sb);

            final Map<String, Deque<String>> pnames = getQueryParameters(exchange, sb);
            appendQueryParameters(sb, pnames);

            sb.append("          protocol=").append(exchange.protocol()).append("\n");
            sb.append("       queryString=").append(exchange.queryString()).append("\n");
            sb.append("        remoteAddr=").append(exchange.remoteAddress()).append("\n");
            sb.append("        remoteHost=").append(exchange.remoteAddress().getHostName()).append("\n");
            sb.append("            scheme=").append(exchange.scheme()).append("\n");
            sb.append("              host=").append(exchange.requestHeaders().first("Host")).append("\n");
            sb.append("        serverPort=").append(exchange.localAddress().getPort()).append("\n");
        }

        addExchangeCompleteListener(exchange, logLevel, sb, start);
    }

    private Map<String, Deque<String>> getQueryParameters(final HttpExchange exchange, final StringBuilder sb) {
        exchange.requestHeaders().all("Cookie").stream()
                .flatMap(cookies -> Arrays.stream(cookies.split(";")))
                .map(String::strip)
                .filter(cookie -> !cookie.isEmpty())
                .forEach(cookie -> sb.append("            cookie=").append(cookie).append("\n"));
        exchange.requestHeaders().forEach((name, value) -> appendHeader(sb, name, value, "Authorization"));
        sb.append("            locale=")
                .append(locales(exchange.requestHeaders().first("Accept-Language")))
                .append("\n");
        sb.append("            method=").append(exchange.method()).append("\n");
        return exchange.queryParameters();
    }

    private void appendQueryParameters(final StringBuilder sb, final Map<String, Deque<String>> pnames) {
        pnames.entrySet().stream().map(entry -> {
            final String pname = entry.getKey();
            final Iterator<String> pvalues = entry.getValue().iterator();
            sb.append("         parameter=");
            sb.append(pname);
            sb.append('=');
            while (pvalues.hasNext()) {
                sb.append(pvalues.next());
                if (pvalues.hasNext()) {
                    sb.append(", ");
                }
            }
            return entry;
        }).forEach(_item -> sb.append("\n"));
    }

    private void logRequestPipelineInfo(final HttpExchange exchange, final StringBuilder sb) {
        sb.append("\n----------------------------REQUEST---------------------------\n");

        sb.append("               URI=").append(exchange.uri()).append("\n");

        final PipelineInfo pb = Request.pipelineInfo(exchange);

        if (pb != null) {
            sb.append("          servedBy=").append(pb.getType().name().toLowerCase()).append(" ");

            if (pb.getName() != null) {
                sb.append("'").append(pb.getName()).append("' ");
            }

            sb.append("bound to '").append(pb.getUri()).append("'\n");
        }

        sb.append(" characterEncoding=").append(values(exchange, "Content-Encoding"))
                .append("\n");
        sb.append("     contentLength=").append(exchange.requestContentLength()).append("\n");
        sb.append("       contentType=").append(values(exchange, "Content-Type"))
                .append("\n");
    }

    private void logRequestSummary(final HttpExchange exchange, final StringBuilder sb) {
        sb.append(exchange.method()).append(" ").append(exchange.url());

        if (exchange.queryString() != null && !exchange.queryString().isEmpty()) {
            sb.append("?").append(exchange.queryString());
        }

        sb.append(" from ").append(exchange.remoteAddress());
    }

    private void addExchangeCompleteListener(final HttpExchange exchange, final Integer logLevel,
                                             final StringBuilder sb,
                                             final long start) {
        exchange.onComplete(() -> {
                    if (logLevel < 1) {
                        return;
                    }

                    // restore MDC context
                    // MDC context is put in the thread context
                    // A thread switch in the request handling pipeline loses the MDC context.
                    // TracingInstrumentationHandler adds it to the
                    // exchange as an Attachment
                    final var mdcCtx = Response.mdcContext(exchange);
                    if (mdcCtx != null) {
                        MDC.setContextMap(mdcCtx);
                    }

                    // note sc is always null if this handler is chained before
                    // SecurityHandler
                    final SecurityContext sc = org.restheart.exchange.Exchange.securityContext(exchange);

                    if (logLevel == 1) {
                        logResponseDetails(exchange, sb, start, sc);
                    } else if (logLevel >= 2) {
                        logResponseAuthDetails(sb, exchange, sc);

                        exchange.responseHeaders().forEach((name, value) -> appendHeader(sb, name, value, AUTH_TOKEN_HEADER.toString()));
                        logResponseSummary(exchange, sb, start);
                    }

                    RequestPhaseContext.setPhase(RequestPhaseContext.Phase.STANDALONE);
                    LOGGER.info(sb.toString());
                });
    }

    private void logResponseSummary(final HttpExchange exchange, final StringBuilder sb, final long start) {
        sb.append("            status=");

        if (exchange.status() >= 300) {
            sb.append(RED_BOLD_FORMAT).append(exchange.status()).append(RESET_FORMAT);
        } else {
            sb.append(GREEN_BOLD_FORMAT).append(exchange.status()).append(RESET_FORMAT);
        }

        sb.append("\n");

        sb.append("           elapsed=").append(System.currentTimeMillis() - start).append("ms\n");
        sb.append("==============================================================");
    }

    private void logResponseAuthDetails(final StringBuilder sb, final HttpExchange exchange,
                                        final SecurityContext sc) {
        sb.append("--------------------------RESPONSE--------------------------\n");
        if (sc != null) {
            if (sc.isAuthenticated()) {
                sb.append("          authType=").append(sc.mechanismName()).append("\n");
                sb.append("          account=").append(sc.account().toString())
                        .append("\n");
            } else {
                sb.append("          authType=none").append("\n");
            }
        }

        sb.append("     contentLength=").append(responseContentLength(exchange)).append("\n");
        sb.append("       contentType=")
                .append(exchange.responseHeaders().first("Content-Type")).append("\n");
    }

    private void logResponseDetails(final HttpExchange exchange, final StringBuilder sb, final long start, final SecurityContext sc) {
        sb.append(" =>").append(" status=");

        if (exchange.status() >= 300 && exchange.status() != 304) {
            sb.append(RED_BOLD_FORMAT).append(exchange.status()).append(RESET_FORMAT);
        } else {
            sb.append(GREEN_BOLD_FORMAT).append(exchange.status()).append(RESET_FORMAT);
        }

        sb.append(" elapsed=").append(System.currentTimeMillis() - start).append("ms")
                .append(" contentLength=").append(responseContentLength(exchange));

        if (sc != null && sc.account() != null) {
            sb.append(" ").append(sc.account().toString());
        }
    }

    /** One line per header, the value of {@code secret} masked. */
    private static void appendHeader(final StringBuilder sb, final String name, final String value, final String secret) {
        sb.append("            header=").append(name).append("=")
                .append(secret.equalsIgnoreCase(name) ? "**********" : value)
                .append("\n");
    }

    /** The values of a header of the request, or null when it has none. */
    private static List<String> values(final HttpExchange exchange, final String header) {
        final var values = exchange.requestHeaders().all(header);
        return values.isEmpty() ? null : values;
    }

    /** What the response declares, or -1. */
    private static String responseContentLength(final HttpExchange exchange) {
        final var length = exchange.responseHeaders().first("Content-Length");
        return length == null ? "-1" : length;
    }

    /** The languages the client accepts, the preferred first; none when the header is missing or malformed. */
    private static List<Locale> locales(final String acceptLanguage) {
        if (acceptLanguage == null) {
            return List.of();
        }
        try {
            return Locale.LanguageRange.parse(acceptLanguage).stream()
                    .map(range -> Locale.forLanguageTag(range.getRange()))
                    .toList();
        } catch (final IllegalArgumentException malformed) {
            return List.of();
        }
    }
}
