/*-
 * ========================LICENSE_START=================================
 * restheart-mongodb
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
package org.restheart.mongodb.handlers.changestreams;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.http.HttpExchange;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.bson.json.JsonMode;
import org.restheart.exchange.IllegalQueryVariableException;
import org.restheart.exchange.InvalidMetadataException;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.MongoResponse;
import org.restheart.exchange.QueryNotFoundException;
import org.restheart.exchange.QueryVariableNotBoundException;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.mongodb.MongoServiceConfiguration;
import org.restheart.security.AclVarsInterpolator;
import org.restheart.security.AggregationPipelineSecurityChecker;
import org.restheart.security.EvaluationScope;
import org.restheart.security.MongoPermissions;
import org.restheart.mongodb.utils.StagesInterpolator;
import org.restheart.mongodb.utils.StagesInterpolator.STAGE_OPERATOR;
import org.restheart.mongodb.utils.VarsInterpolator;
import org.restheart.mongodb.utils.VarsInterpolator.VAR_OPERATOR;
import org.restheart.utils.HttpStatus;
import org.restheart.utils.ThreadsUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.sse.ServerSentEventHandler;
import io.undertow.util.AttachmentKey;
import io.undertow.util.Headers;

/**
 * Handles change stream requests over WebSocket or SSE.
 *
 * <p>Branches on the request type:
 * <ul>
 *   <li>{@code Upgrade: websocket} — existing WebSocket path (unchanged)</li>
 *   <li>{@code Accept: text/event-stream} — new SSE path</li>
 *   <li>neither — {@code 400 Bad Request}</li>
 * </ul>
 *
 * <p>Both paths share the same {@link ChangeStreamWorker} cursor-sharing
 * infrastructure: one MongoDB cursor per unique {@link ChangeStreamWorkerKey}
 * fans out to all connected WebSocket and SSE sessions.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @author Omar Trasatti {@literal <omar@softinstigate.com>}
 * @author Maurizio Turatti {@literal <maurizio@softinstigate.com>}
 */
public class GetChangeStreamHandler extends PipelinedHandler {
    private static final String CONNECTION_HEADER_KEY = "connection";
    private static final String CONNECTION_HEADER_VALUE = "upgrade";
    private static final String UPGRADE_HEADER_KEY = "upgrade";
    private static final String UPGRADE_HEADER_VALUE = "websocket";

    private static final Logger LOGGER = LoggerFactory.getLogger(GetChangeStreamHandler.class);
    private final AggregationPipelineSecurityChecker securityChecker;

    public static final AttachmentKey<BsonDocument> AVARS_ATTACHMENT_KEY = AttachmentKey.create(BsonDocument.class);
    public static final AttachmentKey<JsonMode> JSON_MODE_ATTACHMENT_KEY = AttachmentKey.create(JsonMode.class);
    /** Bound variables for {@code notify_when} filtering, keyed by variable name. */
    public static final AttachmentKey<Map<String, BsonValue>> BOUND_VARS_EXCHANGE_KEY = AttachmentKey.create(Map.class);

    /** The resolved stages of the stream, part of the {@link ChangeStreamWorkerKey}. */
    public static final AttachmentKey<BsonArray> STAGES_ATTACHMENT_KEY = AttachmentKey.create(BsonArray.class);

    /** What the client is told when a stream is refused for not segregating its events. */
    static final String NOT_ALLOWED = "not allowed";

    /** The reason a stream under a permission with a readFilter is refused when it does not segregate, for the log. */
    static final String NOT_SEGREGATED = "this change stream is allowed by a permission with a readFilter, which change "
            + "streams do not apply since 9.16: segregate the events with notify_when on a variable of the session, as @user._id, or in the stages, "
            + "or declare \"segregation\": \"none\" for a stream meant for every event";

    private static final HttpHandler WEBSOCKET_HANDLER = Handlers.websocket((exchange, channel) -> {
        var csKey = new ChangeStreamWorkerKey(exchange);
        var csw$ = ChangeStreamWorkers.getInstance().get(csKey);

        if (csw$.isPresent()) {
            var csw = csw$.get();
            var boundVars = exchange.getAttachment(BOUND_VARS_EXCHANGE_KEY);
            var wss = new WebSocketSession(channel, csw, boundVars);
            csw.websocketSessions().add(wss);
            LOGGER.debug("New Change Stream WebSocket session, sessionkey={} for changeStreamKey={}", wss.getId(), csKey);
        } else {
            LOGGER.error("Cannot find Change Stream Worker changeStreamKey={}", csKey);
            try {
                channel.close();
            } catch (IOException ignored) {
                // nothing to do — channel is already gone
            }
        }
    });

    public GetChangeStreamHandler() {
        super();
        var config = MongoServiceConfiguration.get().getAggregationSecurityConfiguration();
        this.securityChecker = new AggregationPipelineSecurityChecker(config);
    }

    @Override
    public void handleRequest(final HttpExchange httpExchange) throws Exception {
        final var exchange = UndertowHttpExchange.undertow(httpExchange);
        var request = MongoRequest.of(httpExchange);
        var response = MongoResponse.of(httpExchange);

        if (request.isInError()) {
            next(httpExchange);
            return;
        }

        try {
            // Resolve the stream operation early — needed for notify_when and bound vars
            var operation = findOperation(request);
            var evaluator = NotifyWhenEvaluator.from(operation.getNotifyWhen());
            checkSegregation(request, operation, evaluator);
            var boundVars = extractBoundVars(request, evaluator);
            exchange.putAttachment(BOUND_VARS_EXCHANGE_KEY, boundVars);

            if (isWebSocketHandshakeRequest(exchange)) {
                exchange.putAttachment(JSON_MODE_ATTACHMENT_KEY, request.jsonMode());

                var _avars = request.aggregationVars();
                if (_avars == null) {
                    _avars = new BsonDocument();
                }
                StagesInterpolator.injectAvars(request, _avars);
                exchange.putAttachment(AVARS_ATTACHMENT_KEY, _avars);
                exchange.putAttachment(STAGES_ATTACHMENT_KEY, asArray(getResolvedStagesAsList(request)));

                initChangeStreamWorker(exchange, null, evaluator);
                WEBSOCKET_HANDLER.handleRequest(org.restheart.exchange.UndertowHttpExchange.undertow(httpExchange));

            } else if (isSseRequest(exchange)) {
                exchange.putAttachment(JSON_MODE_ATTACHMENT_KEY, request.jsonMode());

                var _avars = request.aggregationVars();
                if (_avars == null) {
                    _avars = new BsonDocument();
                }
                StagesInterpolator.injectAvars(request, _avars);
                exchange.putAttachment(AVARS_ATTACHMENT_KEY, _avars);
                exchange.putAttachment(STAGES_ATTACHMENT_KEY, asArray(getResolvedStagesAsList(request)));

                // Last-Event-ID is not supported when notify_when is defined
                BsonDocument resumeToken = null;
                if (evaluator != null) {
                    if (exchange.getRequestHeaders().getFirst("Last-Event-ID") != null) {
                        LOGGER.warn("Last-Event-ID is not supported when notify_when is defined; ignoring");
                    }
                } else {
                    resumeToken = parseResumeToken(exchange);
                }

                initChangeStreamWorker(exchange, resumeToken, evaluator);
                sseHandlerFor(exchange).handleRequest(exchange);

            } else {
                response.error(HttpStatus.SC_BAD_REQUEST,
                        "Change Stream requires WebSocket or SSE — send either 'Upgrade: websocket' or 'Accept: text/event-stream'");
                next(httpExchange);
            }
        } catch (QueryNotFoundException ex) {
            response.error(HttpStatus.SC_NOT_FOUND, "Change Stream does not exist");
            LOGGER.debug("Requested Change Stream {} does not exist", request.mongoResourceUri());
            next(httpExchange);
        } catch (QueryVariableNotBoundException ex) {
            response.error(HttpStatus.SC_BAD_REQUEST, ex.getMessage());
            LOGGER.warn("Cannot open change stream, the request does not specify the required variables "
                    + "in the avars query parameter: {}", ex.getMessage());
            next(httpExchange);
        } catch (IllegalStateException ise) {
            if (ise.getMessage() != null && ise.getMessage().contains("transport does not support HTTP upgrade")) {
                var error = "Cannot open change stream: the AJP listener does not support WebSocket";
                LOGGER.warn(error);
                response.error(HttpStatus.SC_INTERNAL_SERVER_ERROR, error);
            }
        } catch (IllegalQueryVariableException iqve) {
            // a query parameter the stream reads contains operators
            response.error(HttpStatus.SC_BAD_REQUEST, iqve.getMessage());
            LOGGER.debug("Cannot open change stream: {}", iqve.getMessage());
            next(httpExchange);
        } catch (SecurityException se) {
            var error = "Cannot open change stream: " + se.getMessage();
            LOGGER.warn(error, se);
            response.error(HttpStatus.SC_FORBIDDEN, error);
        } catch (Throwable t) {
            LOGGER.error("Error handling the Change Stream request", t);
            response.error(HttpStatus.SC_INTERNAL_SERVER_ERROR, t.getMessage());
        }
    }

    private boolean isWebSocketHandshakeRequest(HttpServerExchange exchange) {
        var chVals = exchange.getRequestHeaders().get(CONNECTION_HEADER_KEY);
        var uhVals = exchange.getRequestHeaders().get(UPGRADE_HEADER_KEY);

        return chVals != null && uhVals != null &&
                Arrays.stream(chVals.toArray()).anyMatch(val -> val.toLowerCase().contains(CONNECTION_HEADER_VALUE)) &&
                Arrays.stream(uhVals.toArray()).anyMatch(val -> val.toLowerCase().contains(UPGRADE_HEADER_VALUE));
    }

    private boolean isSseRequest(HttpServerExchange exchange) {
        var accept = exchange.getRequestHeaders().getFirst(Headers.ACCEPT);
        return accept != null && accept.contains("text/event-stream");
    }

    /**
     * Returns a {@link ServerSentEventHandler} for the given exchange.
     *
     * <p>When a client connects, the callback looks up the already-initialised
     * {@link ChangeStreamWorker} by key, registers the SSE connection in
     * {@code sseSessions}, and adds a close task that removes the connection and
     * interrupts the worker when all sessions (WebSocket and SSE) are gone.
     */
    private static HttpHandler sseHandlerFor(HttpServerExchange exchange) {
        return new ServerSentEventHandler((connection, lastEventId) -> {
            // A stream with nothing to report sends nothing at all, and a proxy or load balancer
            // closes a connection idle for its timeout - often a minute. Undertow sends a comment
            // line at this interval, which keeps the connection in use and lets the server notice
            // a peer that went away without saying so.
            var keepAliveMs = MongoServiceConfiguration.get().getChangeStreamsKeepAliveMs();
            if (keepAliveMs > 0) {
                connection.setKeepAliveTime(keepAliveMs);
            }

            // Attach bound vars so the worker can evaluate notify_when per-connection
            var boundVars = exchange.getAttachment(BOUND_VARS_EXCHANGE_KEY);
            connection.putAttachment(ChangeStreamWorker.BOUND_VARS_KEY, boundVars != null ? boundVars : Map.of());

            var csKey = new ChangeStreamWorkerKey(exchange);
            var csw$ = ChangeStreamWorkers.getInstance().get(csKey);

            if (csw$.isPresent()) {
                var csw = csw$.get();
                csw.sseSessions().add(connection);

                connection.addCloseTask(c -> {
                    csw.sseSessions().remove(connection);

                    if (csw.websocketSessions().isEmpty() && csw.sseSessions().isEmpty()
                            && csw.handlingVirtualThread() != null) {
                        LOGGER.debug("Terminating worker {} (last SSE session closed)", csw.handlingVirtualThread().getName());
                        csw.handlingVirtualThread().interrupt();
                    }
                });

                LOGGER.debug("New Change Stream SSE session for changeStreamKey={}", csKey);
            } else {
                LOGGER.error("Cannot find Change Stream Worker changeStreamKey={}", csKey);
                connection.shutdown();
            }
        });
    }

    /**
     * Parses the {@code Last-Event-ID} request header as a BSON resume token.
     * Returns {@code null} when the header is absent or cannot be parsed.
     */
    private BsonDocument parseResumeToken(HttpServerExchange exchange) {
        var lastEventId = exchange.getRequestHeaders().getFirst("Last-Event-ID");
        if (lastEventId == null || lastEventId.isBlank()) {
            return null;
        }
        try {
            return BsonDocument.parse(lastEventId);
        } catch (Exception e) {
            LOGGER.warn("Invalid Last-Event-ID resume token '{}', starting stream from head", lastEventId);
            return null;
        }
    }

    private List<BsonDocument> getResolvedStagesAsList(MongoRequest request)
            throws InvalidMetadataException, QueryVariableNotBoundException, QueryNotFoundException, SecurityException {
        var avars = request.getExchange().getAttachment(GetChangeStreamHandler.AVARS_ATTACHMENT_KEY);
        var resolvedStages = resolveStages(request, avars);

        var stagesArray = new BsonArray();
        resolvedStages.forEach(stagesArray::add);
        securityChecker.validatePipelineOrThrow(stagesArray, request.dbName());

        // the readFilter and projectResponse of the permission are not applied (since 9.16): the
        // stream's stages and notify_when segregate the events, and the cursor is one per stream
        return resolvedStages;
    }

    private static BsonArray asArray(List<BsonDocument> stages) {
        var array = new BsonArray();
        stages.forEach(array::add);
        return array;
    }

    /**
     * Refuses a stream allowed by a permission with a {@code readFilter} when it does not segregate
     * visibly: change streams do not apply the {@code readFilter} since 9.16, and a stream that
     * relied on it would send every event to everyone, with no error. Segregating visibly means a
     * {@code notify_when} on a variable the server resolves from the session (see
     * {@link #segregatesBySession(String)}), stages that use {@code @user} or
     * {@code @mongoPermissions}, or {@code "segregation": "none"} for a stream meant for every event.
     *
     * <p>It looks at the definition, not at what the stages do: a guard for the upgrade, not a proof.
     *
     * @throws SecurityException when the stream is refused
     */
    static void checkSegregation(MongoRequest request, ChangeStreamOperation operation, NotifyWhenEvaluator evaluator) {
        var permissions = MongoPermissions.of(request);
        var readFilter = permissions == null ? null : permissions.getReadFilter();

        if (readFilter == null || readFilter.isEmpty() || operation.declaresNoSegregation()) {
            return;
        }

        if (evaluator != null && segregatesBySession(evaluator.getVarName())) {
            return;
        }

        var stages = org.restheart.utils.BsonUtils.toJson(operation.getStages());
        if (stages.contains("\"@user") || stages.contains("\"@mongoPermissions")) {
            return;
        }

        LOGGER.warn("Change stream {} refused: {}", request.path(), NOT_SEGREGATED);
        throw new SecurityException(NOT_ALLOWED);
    }

    /** Finds the matching {@link ChangeStreamOperation} for the current request. */
    /**
     * Whether a {@code notify_when} on {@code varName} keeps clients apart: its value is resolved
     * by the server from the session alone, never from the request, as {@code @user._id} or, with
     * restheart-accounts, {@code @team._id}. A resolver says so with
     * {@link EvaluationScope.Scope#LISTING}; one that reads the call, as {@code @qparams}, does not
     * segregate, since the client chooses its value.
     */
    static boolean segregatesBySession(String varName) {
        return varName != null
                && varName.startsWith("@")
                && AclVarsInterpolator.scopeOfVar(varName).orElse(EvaluationScope.Scope.CALL) == EvaluationScope.Scope.LISTING;
    }

    /**
     * The stages of the requested stream, with its variables resolved from {@code avars}.
     */
    static List<BsonDocument> resolveStages(MongoRequest request, BsonDocument avars)
            throws InvalidMetadataException, QueryVariableNotBoundException, QueryNotFoundException {
        var pipeline = findOperation(request);
        return StagesInterpolator.interpolate(VAR_OPERATOR.$var, STAGE_OPERATOR.$ifvar, pipeline.getStages(), avars, request,
                MongoServiceConfiguration.get().getAggregationCheckOperators());
    }

    private static ChangeStreamOperation findOperation(MongoRequest request)
            throws InvalidMetadataException, QueryNotFoundException {
        var changesStreamOperation = request.changeStreamOperation();
        var streams = ChangeStreamOperation.getFromJson(request.collectionProps());

        return streams.stream()
                .filter(q -> q.getUri().equals(changesStreamOperation))
                .findFirst()
                .orElseThrow(() -> new QueryNotFoundException(
                        "Stream " + request.mongoResourceUri() + " does not exist"));
    }

    /**
     * Binds the single variable required by the {@code notify_when} evaluator. It is resolved
     * like a stage variable: from {@code avars} or from the plain query parameter, the
     * {@code avars} entry winning. Returns an empty map when {@code evaluator} is {@code null}.
     *
     * @throws QueryVariableNotBoundException when the stream defines {@code notify_when} and
     *         the request does not bind its variable to a string: the stream fails closed,
     *         never broadcasting to a client that did not say which events are its own
     */
    private static Map<String, BsonValue> extractBoundVars(MongoRequest request, NotifyWhenEvaluator evaluator)
            throws QueryVariableNotBoundException {
        if (evaluator == null) return Map.of();
        var varName = evaluator.getVarName();

        // a variable the server resolves (@user._id, @user.<property>) is never taken from the
        // request: resolved for the session when it opens, and unbound refuses the connection
        if (evaluator.usesServerVariable()) {
            var value = AclVarsInterpolator.resolveRegisteredVar(request, varName).filter(v -> !v.isNull());
            if (value.isEmpty()) {
                throw new QueryVariableNotBoundException("variable " + varName + " not bound for this session");
            }
            return Map.of(varName, value.get());
        }

        // notify_when reads its variable here, not through the stages
        VarsInterpolator.checkOperatorQueryParameters(varName, request);
        var vars = request.aggregationVars();
        var value = vars != null ? vars.get(varName) : null;
        if (value == null) {
            throw new QueryVariableNotBoundException("variable " + varName + " not bound");
        }
        if (value.isString()) {
            return Map.of(varName, value);
        }
        // a plain parameter that parses as JSON (?tid=123) is bound as that JSON value:
        // notify_when compares strings, so it gets the parameter as written
        var params = request.qparams().get(varName);
        if (params != null && !params.isEmpty()) {
            return Map.of(varName, new BsonString(params.getFirst()));
        }
        throw new QueryVariableNotBoundException("variable " + varName + " must be a string to be used in notify_when");
    }

    /**
     * Ensures a {@link ChangeStreamWorker} exists for the given exchange.
     *
     * <p>If a worker with the same {@link ChangeStreamWorkerKey} already exists it
     * is reused (the {@code resumeToken} and {@code evaluator} are ignored — the
     * shared cursor continues from its current position). Otherwise a new worker is
     * created and started.
     */
    private synchronized void initChangeStreamWorker(HttpServerExchange exchange,
                                                     BsonDocument resumeToken, NotifyWhenEvaluator evaluator)
            throws QueryVariableNotBoundException, QueryNotFoundException, InvalidMetadataException {
        var csKey = new ChangeStreamWorkerKey(exchange);
        var request = MongoRequest.of(exchange);
        var resolvedStages = exchange.getAttachment(STAGES_ATTACHMENT_KEY).stream().map(BsonValue::asDocument).toList();

        var existingWorker$ = ChangeStreamWorkers.getInstance().get(csKey);

        if (existingWorker$.isEmpty()) {
            var changeStreamWorker = new ChangeStreamWorker(csKey,
                    resolvedStages,
                    request.dbName(),
                    request.collectionName(),
                    resumeToken,
                    evaluator);

            ChangeStreamWorkers.getInstance().put(changeStreamWorker);
            ThreadsUtils.virtualThreadsExecutor().execute(changeStreamWorker);
            LOGGER.debug("Started Change Stream Worker, {}", csKey);
        } else {
            LOGGER.debug("Change Stream Worker already exists, {}", csKey);
        }
    }
}
