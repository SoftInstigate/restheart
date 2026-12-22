/*-
 * ========================LICENSE_START=================================
 * restheart-graphql
 * %%
 * Copyright (C) 2020 - 2026 SoftInstigate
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
package org.restheart.graphql;

import org.restheart.http.HttpExchange;
import static org.restheart.exchange.GraphQLResponse.GRAPHQL_RESPONSE_CONTENT_TYPE;
import static org.restheart.utils.BsonUtils.document;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.bson.BsonNull;
import org.dataloader.DataLoaderRegistry;
import org.restheart.configuration.Configuration;
import org.restheart.configuration.ConfigurationException;
import org.restheart.exchange.BadRequestException;
import org.restheart.exchange.ExchangeKeys;
import org.restheart.exchange.GraphQLRequest;
import org.restheart.exchange.GraphQLResponse;
import org.restheart.exchange.Request;
import org.restheart.graphql.cache.AppDefinitionLoader;
import org.restheart.graphql.cache.AppDefinitionLoadingCache;
import org.restheart.graphql.cache.AppDefinitionRef;
import org.restheart.graphql.datafetchers.GraphQLDataFetcher;
import org.restheart.graphql.dataloaders.AggregationBatchLoader;
import org.restheart.graphql.dataloaders.QueryBatchLoader;
import org.restheart.graphql.instrumentation.MaxQueryTimeInstrumentation;
import org.restheart.graphql.mcp.GraphqlMcpAwareImpl;
import org.restheart.graphql.models.FieldMapping;
import org.restheart.graphql.models.AggregationMapping;
import org.restheart.graphql.models.GraphQLApp;
import org.restheart.graphql.models.QueryMapping;
import org.restheart.graphql.models.TypeMapping;
import org.restheart.graphql.models.builder.AppBuilder;
import org.restheart.graphql.scalars.bsonCoercing.CoercingUtils;
import org.restheart.metrics.MetricLabel;
import org.restheart.metrics.Metrics;
import org.restheart.plugins.Inject;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.Service;
import org.restheart.plugins.mcp.McpAware;
import org.restheart.plugins.mcp.McpContext;
import org.restheart.plugins.mcp.McpResource;
import org.restheart.security.AggregationPipelineSecurityChecker;
import org.restheart.security.MongoRealmAccount;
import org.restheart.security.WithProperties;
import org.restheart.utils.BsonUtils;
import org.restheart.utils.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.google.gson.stream.MalformedJsonException;
import com.mongodb.MongoTimeoutException;
import com.mongodb.client.MongoClient;

import graphql.ErrorType;
import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResultImpl;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.analysis.MaxQueryComplexityInstrumentation;
import graphql.analysis.MaxQueryDepthInstrumentation;
import graphql.execution.ValueUnboxer;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.Instrumentation;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.OperationDefinition;
import graphql.language.OperationDefinition.Operation;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import io.undertow.server.HttpServerExchange;

@RegisterPlugin(name = "graphql", description = "Service that handles GraphQL requests", secure = true, enabledByDefault = true, defaultURI = "/graphql")
public class GraphQLService implements Service<GraphQLRequest, GraphQLResponse>, McpAware {
    public static final String DEFAULT_APP_DEF_DB = "restheart";
    public static final String DEFAULT_APP_DEF_COLLECTION = "gqlapps";
    public static final Boolean DEFAULT_VERBOSE = false;
    public static final int DEFAULT_DEFAULT_LIMIT = 100;
    public static final int DEFAULT_MAX_LIMIT = 1_000;
    public static final long DEFAULT_QUERY_TIME_LIMIT = 0l; // disabled
    /** max-query-depth: how deep a query may nest; 0 means no cap (restheart#782). */
    public static final int DEFAULT_MAX_QUERY_DEPTH = 0;
    /** max-query-complexity: how many fields a query may select, nested ones weighed; 0 means no cap (restheart#782). */
    public static final int DEFAULT_MAX_QUERY_COMPLEXITY = 0;
    public static final Boolean DEFAULT_RESTRICT_MAPPING_DB = false;
    public static final Boolean DEFAULT_CHECK_OPERATORS = true;

    private static final Logger LOGGER = LoggerFactory.getLogger(GraphQLService.class);

    private String defaultAppDefDb = DEFAULT_APP_DEF_DB;
    private String collection = DEFAULT_APP_DEF_COLLECTION;
    private Boolean verbose = DEFAULT_VERBOSE;
    private long queryTimeLimit = DEFAULT_QUERY_TIME_LIMIT;
    private int maxQueryDepth = DEFAULT_MAX_QUERY_DEPTH;
    private int maxQueryComplexity = DEFAULT_MAX_QUERY_COMPLEXITY;

    @Inject("mclient")
    private MongoClient mclient;

    @Inject("config")
    private Map<String, Object> config;

    @Inject("rh-config")
    private Configuration rhConfig;

    private GraphqlMcpAwareImpl mcpAware;

    @OnInit
    public void init() throws ConfigurationException, NoSuchFieldException, IllegalAccessException {
        CoercingUtils.replaceBuiltInCoercing();

        this.defaultAppDefDb = argOrDefault(config, "db", DEFAULT_APP_DEF_DB);
        this.collection = argOrDefault(config, "collection", DEFAULT_APP_DEF_COLLECTION);
        this.verbose = argOrDefault(config, "verbose", DEFAULT_VERBOSE);
        this.verbose = argOrDefault(config, "verbose", DEFAULT_VERBOSE);

        var defaultLimit = argOrDefault(config, "default-limit", DEFAULT_DEFAULT_LIMIT);
        var maxLimit = argOrDefault(config, "max-limit", DEFAULT_MAX_LIMIT);

        this.queryTimeLimit = ((Number) argOrDefault(config, "query-time-limit", DEFAULT_QUERY_TIME_LIMIT)).longValue();
        this.maxQueryDepth = ((Number) argOrDefault(config, "max-query-depth", DEFAULT_MAX_QUERY_DEPTH)).intValue();
        this.maxQueryComplexity = ((Number) argOrDefault(config, "max-query-complexity", DEFAULT_MAX_QUERY_COMPLEXITY)).intValue();
        var restrictMappingDb = argOrDefault(config, "restrict-mapping-db", DEFAULT_RESTRICT_MAPPING_DB);
        var checkOperators = argOrDefault(config, "check-operators", DEFAULT_CHECK_OPERATORS);

        QueryBatchLoader.setMongoClient(mclient);
        AggregationBatchLoader.setMongoClient(mclient);
        GraphQLDataFetcher.setMongoClient(mclient);

        // Initialize aggregation security checker for GraphQL

        Map<String, Object> securityConfig = rhConfig.getOrDefault("aggregationSecurity", new HashMap<>());
        var securityChecker = new AggregationPipelineSecurityChecker(securityConfig);
        AggregationBatchLoader.setSecurityChecker(securityChecker);
        GraphQLDataFetcher.setSecurityChecker(securityChecker);

        AppDefinitionLoader.setup(mclient, restrictMappingDb);
        AppBuilder.setDefaultLimit(defaultLimit);
        AppBuilder.setMaxLimit(maxLimit);
        QueryMapping.setMaxLimit(maxLimit);
        FieldMapping.setCheckOperators(checkOperators);

        this.mcpAware = GraphqlMcpAwareImpl.create(mclient, defaultAppDefDb, collection);
    }

    @Override
    public List<McpResource> describeMcp(McpContext ctx) {
        return mcpAware.describeMcp(ctx);
    }

    private static final Parser GQL_PARSER = new Parser();

    /** The caller's roles, empty when unauthenticated — which sees only the fields no {@code @visible} restricts. */
    private static Set<String> rolesOf(GraphQLRequest req) {
        var account = req.account();
        return account == null || account.roles() == null ? Set.of() : account.roles();
    }

    @Override
    @SuppressWarnings("unchecked")
    public void handle(GraphQLRequest req, GraphQLResponse res) throws Exception {
        GraphQL gql;
        if (req.isOptions()) {
            handleOptions(req);
            return;
        }

        var graphQLApp = gqlApp(req.getExchange());

        var dataLoaderRegistry = setDataloaderRegistry(graphQLApp.objectsMappings());

        if (req.getQuery() == null) {
            // no query -> 400
            // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
            // If the GraphQL response does not contain the {data} entry then
            // the server MUST reply with a 4xx or 5xx status code as appropriate.
            var errorResult = new ExecutionResultImpl.Builder<>().addError(GraphQLError.newError().message("Query cannot be null").build()).build();
            res.status(HttpStatus.SC_BAD_REQUEST);
            res.content(BsonUtils.toBsonDocument(errorResult.toSpecification()));
            return;
        } else {
            try {
                // check query syntax
                var doc = GQL_PARSER.parseDocument(req.getQuery());

                var queryNames = queryNames(doc);
                // add metric label
                Metrics.attachMetricLabel(req, new MetricLabel("query", queryNames));
                LOGGER.debug("Executing GraphQL query: {}", queryNames);
            } catch (InvalidSyntaxException ise) {
                // invalid syntax -> 400
                // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                // If the GraphQL response does not contain the {data} entry then
                // the server MUST reply with a 4xx or 5xx status code as appropriate.
                res.status(HttpStatus.SC_BAD_REQUEST);
                res.content(BsonUtils.toBsonDocument(ise.toInvalidSyntaxError().toSpecification()));
                return;
            }
        }

        var localContext = document();

        // add authenticated account properties to local context
        // used by AggregationMapping to interpolate args as @user and @user._id
        switch (req.account()) {
            case MongoRealmAccount ma -> localContext.put("@user", ma.properties());
            case WithProperties<?> awp -> localContext.put("@user", BsonUtils.toBsonDocument(awp.propertiesAsMap()));
            case null, default -> localContext.put("@user", BsonUtils.document());
        }

        // add the query-time-limit to the local context
        if (this.queryTimeLimit > 0) {
            localContext.put("query-time-limit", this.queryTimeLimit);
        }

        var inputBuilder = ExecutionInput.newExecutionInput()
                .query(req.getQuery())
                .localContext(localContext.get())
                // The request itself, not a BSON copy of parts of it: it is what the @-variable
                // resolvers need to answer who is asking (restheart#727). localContext cannot carry
                // it — it is a BsonDocument — which is why only @user, copied in as BSON above, used
                // to be available inside a mapping.
                .graphQLContext(ctx -> ctx.put(FieldMapping.REQUEST_CONTEXT_KEY, req))
                .dataLoaderRegistry(dataLoaderRegistry);

        inputBuilder.operationName(req.getOperationName());

        if (req.hasVariables()) {
            inputBuilder.variables((new Gson()).fromJson(req.getVariables(), Map.class));
        }

        var chainedInstrumentations = new ArrayList<Instrumentation>();
        chainedInstrumentations.add(new MaxQueryTimeInstrumentation(this.queryTimeLimit));

        // the shape of the query is bounded before any resolver runs (restheart#782): a query too
        // deep or too wide is a validation error, data null, answered 400 below
        if (this.maxQueryDepth > 0) {
            chainedInstrumentations.add(new MaxQueryDepthInstrumentation(this.maxQueryDepth));
        }
        if (this.maxQueryComplexity > 0) {
            chainedInstrumentations.add(new MaxQueryComplexityInstrumentation(this.maxQueryComplexity));
        }

        // the schema this caller may see: a field their roles exclude is not in it at all, so
        // asking for it is a validation error and introspection never mentions it (restheart#478)
        gql = GraphQL.newGraphQL(graphQLApp.getExecutableSchema(rolesOf(req)))
                .valueUnboxer((Object object) -> object instanceof BsonNull ? null : ValueUnboxer.DEFAULT.unbox(object))
                .instrumentation(new ChainedInstrumentation(chainedInstrumentations))
                .build();

        try {
            var result = gql.execute(inputBuilder.build());
            var resultContent = toResponseContent(result, dataLoaderRegistry);

            //  The graphql specification specifies:
            //  If an error was encountered during the execution that prevented a valid response, the data entry in the response should be null.
            if (result.getErrors() != null && !result.getErrors().isEmpty()) {

                var graphQLQueryTimeoutException = result.getErrors().stream()
                        .filter(ExceptionWhileDataFetching.class::isInstance)
                        .map(e -> (ExceptionWhileDataFetching) e)
                        .map(e -> containsGraphQLQueryTimeoutException(e))
                        .filter(e -> e != null)
                        .findFirst();

                if (graphQLQueryTimeoutException.isPresent()) {
                    // timeout during a mongodb query -> 408
                    // If we got a timeout, just response with 408 Request Timeout
                    // this GraphQLQueryTimeoutException is added to errors if a single query or aggregation breaks the query-time-limit
                    var errorResult = new ExecutionResultImpl.Builder<>().addError(graphQLQueryTimeoutException.get()).build();
                    res.content(BsonUtils.toBsonDocument(errorResult.toSpecification()));
                    res.status(HttpStatus.SC_REQUEST_TIMEOUT);
                } else if (result.getData() == null) {
                    // errors and no data -> 400
                    // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                    // If the GraphQL response does not contain the {data} entry then
                    // the server MUST reply with a 4xx or 5xx status code as appropriate.
                    res.status(HttpStatus.SC_BAD_REQUEST);
                    res.content(resultContent);
                } else {
                    // errors and data -> 200 (partial result)
                    res.content(resultContent);
                }
            } else {
                res.content(resultContent);
            }

            if (Boolean.TRUE.equals(this.verbose)) {
                logDataLoadersStatistics(dataLoaderRegistry);
            }
        } catch (GraphQLQueryTimeoutException t) {
            // this exception can be thrown by MaxQueryTimeInstrumentation
            res.status(HttpStatus.SC_REQUEST_TIMEOUT);
            var errorResult = new ExecutionResultImpl.Builder<>().addError(t).build();
            res.content(BsonUtils.toBsonDocument(errorResult.toSpecification()));
        } catch (Throwable t) {
            if (containsMongoTimeoutException(t)) {
                // db down -> 500
                // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                // If the GraphQL response does not contain the {data} entry then
                // the server MUST reply with a 4xx or 5xx status code as appropriate.
                LOGGER.error("Unable to establish a connection to the database", t);
                var errorResult = new ExecutionResultImpl.Builder<>()
                        .addError(GraphQLError.newError()
                                .errorType(ErrorType.ExecutionAborted)
                                .message("Unable to establish a connection to the database: " + t.getCause().getMessage()).build()).build();

                res.status(HttpStatus.SC_INTERNAL_SERVER_ERROR);
                res.content(BsonUtils.toBsonDocument(errorResult.toSpecification()));
            } else {
                // other errors down -> 400
                // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                // If the GraphQL response does not contain the {data} entry then
                // the server MUST reply with a 4xx or 5xx status code as appropriate.

                if (t instanceof GraphQLError gqle) {
                    var errorResult = new ExecutionResultImpl.Builder<>().addError(gqle).build();
                    res.content(BsonUtils.toBsonDocument(errorResult.toSpecification()));
                } else {
                    var errorResult = new ExecutionResultImpl.Builder<>()
                            .addError(GraphQLError.newError()
                                    .errorType(ErrorType.ExecutionAborted)
                                    .message("Runtime Error: " + t.getMessage()).build()).build();

                    res.content(BsonUtils.toBsonDocument(errorResult.toSpecification()));
                }

                res.status(HttpStatus.SC_BAD_REQUEST);
            }
        }
    }

    private boolean containsMongoTimeoutException(Throwable t) {
        if (t == null) {
            return false;
        } else if (t instanceof MongoTimeoutException) {
            return true;
        } else if (t.getCause() != null) {
            return containsMongoTimeoutException(t.getCause());
        }

        return false;
    }

    private GraphQLQueryTimeoutException containsGraphQLQueryTimeoutException(ExceptionWhileDataFetching e) {
        if (e == null || e.getException() == null) {
            return null;
        } else if (e.getException() instanceof GraphQLQueryTimeoutException gqle) {
            return gqle;
        } else {
            return null;
        }
    }

    private void logDataLoadersStatistics(DataLoaderRegistry dataLoaderRegistry) {
        dataLoaderRegistry.getKeys().forEach(key -> LOGGER.debug("{}: {}", key.toUpperCase(), dataLoaderRegistry.getDataLoader(key).getStatistics()));
    }

    private org.bson.BsonDocument toResponseContent(graphql.ExecutionResult result, DataLoaderRegistry dataLoaderRegistry) {
        var specification = new LinkedHashMap<>(result.toSpecification());

        if (Boolean.TRUE.equals(this.verbose)) {
            @SuppressWarnings("unchecked")
            var extensions = (Map<String, Object>) specification.computeIfAbsent("extensions", key -> new LinkedHashMap<String, Object>());
            var dataLoaderExtensions = new LinkedHashMap<String, Object>();
            dataLoaderExtensions.put("overall-statistics", dataLoaderRegistry.getStatistics().toMap());
            extensions.put("dataloader", dataLoaderExtensions);
        }

        return BsonUtils.toBsonDocument(specification);
    }

    private DataLoaderRegistry setDataloaderRegistry(Map<String, TypeMapping> mappings) {
        var dataLoaderRegistry = new DataLoaderRegistry();

        mappings.forEach((String type, TypeMapping typeMapping) -> {
            typeMapping.getFieldMappingMap().forEach((field, fieldMapping) -> {
                if (fieldMapping instanceof QueryMapping queryMapping) {
                    var dataLoader = queryMapping.getDataloader();
                    if (dataLoader != null) {
                        dataLoaderRegistry.register(type + "_" + field, dataLoader);
                    }
                }
                // register dataLoaders for Aggregation Mapping
                if (fieldMapping instanceof AggregationMapping aggregationMapping) {
                    var dataLoader = aggregationMapping.getDataloader();
                    if (dataLoader != null) {
                        dataLoaderRegistry.register(type + "_" + field, dataLoader);
                    }
                }
            });
        });

        return dataLoaderRegistry;

    }

    @Override
    public Consumer<HttpExchange> requestInitializer() {
        // TODO: set the response content type in case of error
        return e -> {
            try {
                if (e.method().equals(ExchangeKeys.METHOD.POST.name()) || e.method().equals(ExchangeKeys.METHOD.OPTIONS.name())) {
                    var appURI = appURI(org.restheart.exchange.UndertowHttpExchange.undertow(e));
                    gqlApp(org.restheart.exchange.UndertowHttpExchange.undertow(e)); 					  // throws GraphQLAppDefNotFoundException when uri is not bound to an app definition
                    // throws GraphQLIllegalAppDefinitionException is app def is invalid
                    GraphQLRequest.init(e, appURI); // throws BadRequestException when content type is not valid or query field is missing
                    // throws JsonSyntaxException when content is not valid JSON
                } else {
                    // wrong method -> 405
                    throw new BadRequestException(HttpStatus.SC_METHOD_NOT_ALLOWED);
                }
            } catch (BadRequestException brex) {
                if (brex.status() == HttpStatus.SC_METHOD_NOT_ALLOWED) {
                    // wrong method -> 405
                    var errorResult = new ExecutionResultImpl.Builder<>()
                            .addError(GraphQLError.newError()
                                    .errorType(ErrorType.ExecutionAborted)
                                    .message("Method Not Allowed").build()).build();

                    throw new BadRequestException(BsonUtils.toBsonDocument(errorResult.toSpecification()).toJson(), HttpStatus.SC_METHOD_NOT_ALLOWED, true, GRAPHQL_RESPONSE_CONTENT_TYPE);
                } else {
                    // wrong content type or query field is missing -> 400
                    // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                    // Requests that the server cannot interpret SHOULD result in status code 400 (Bad Request).
                    var errorResult = new ExecutionResultImpl.Builder<>()
                            .addError(GraphQLError.newError()
                                    .errorType(ErrorType.ValidationError)
                                    .message(brex.getMessage()).build()).build();

                    throw new BadRequestException(BsonUtils.toBsonDocument(errorResult.toSpecification()).toJson(), HttpStatus.SC_BAD_REQUEST, true, GRAPHQL_RESPONSE_CONTENT_TYPE);
                }
            } catch (JsonSyntaxException jse) {
                // invalid json -> 400
                // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                // Requests that the server cannot interpret SHOULD result in status code 400 (Bad Request).

                var errorResult = new ExecutionResultImpl.Builder<>()
                        .addError(GraphQLError.newError()
                                .errorType(ErrorType.ValidationError)
                                .message(jseCleanMessage(jse)).build()).build();

                throw new BadRequestException(BsonUtils.toBsonDocument(errorResult.toSpecification()).toJson(), HttpStatus.SC_BAD_REQUEST, true, GRAPHQL_RESPONSE_CONTENT_TYPE);
            } catch (GraphQLAppDefNotFoundException nfe) {
                // GraphQL app not found -> 404
                // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                // If the GraphQL response does not contain the {data} entry then
                // the server MUST reply with a 4xx or 5xx status code as appropriate.
                var errorResult = new ExecutionResultImpl.Builder<>()
                        .addError(GraphQLError.newError()
                                .errorType(ErrorType.ExecutionAborted)
                                .message("GraphQL app not found").build()).build();
                throw new BadRequestException(BsonUtils.toBsonDocument(errorResult.toSpecification()).toJson(), HttpStatus.SC_NOT_FOUND, true, GRAPHQL_RESPONSE_CONTENT_TYPE);
            } catch (GraphQLIllegalAppDefinitionException ie) {
                if (containsMongoTimeoutException(ie)) {
                    // db down -> 500
                    // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                    // If the GraphQL response does not contain the {data} entry then
                    // the server MUST reply with a 4xx or 5xx status code as appropriate.
                    LOGGER.error("Unable to establish a connection to the database", ie);
                    var errorResult = new ExecutionResultImpl.Builder<>()
                            .addError(GraphQLError.newError()
                                    .errorType(ErrorType.ExecutionAborted)
                                    .message("Unable to establish a connection to the database: " + ie.getCause().getMessage()).build()).build();

                    throw new BadRequestException(BsonUtils.toBsonDocument(errorResult.toSpecification()).toJson(), HttpStatus.SC_INTERNAL_SERVER_ERROR, true, GRAPHQL_RESPONSE_CONTENT_TYPE);
                } else {
                    // this should never happen unless the app definition was not created via API when is checked (e.g. when created directly in the db with mongosh or similar)
                    // invalid app definition -> 400
                    // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                    // If the GraphQL response does not contain the {data} entry then
                    // the server MUST reply with a 4xx or 5xx status code as appropriate.
                    LOGGER.error("Illegal GraphQL App definition", ie);
                    var errorResult = new ExecutionResultImpl.Builder<>()
                            .addError(GraphQLError.newError()
                                    .errorType(ErrorType.ExecutionAborted)
                                    .message("Invalid GraphQL app definition: " + ie.getMessage()).build()).build();
                    throw new BadRequestException(BsonUtils.toBsonDocument(errorResult.toSpecification()).toJson(), HttpStatus.SC_BAD_REQUEST, true, GRAPHQL_RESPONSE_CONTENT_TYPE);
                }
            } catch (IOException ioe) {
                // network error -> 400
                // GraphQL over HTTP specs https://github.com/graphql/graphql-over-http/blob/main/spec/GraphQLOverHTTP.md
                // If the GraphQL response does not contain the {data} entry then
                // the server MUST reply with a 4xx or 5xx status code as appropriate.
                var errorResult = new ExecutionResultImpl.Builder<>()
                        .addError(GraphQLError.newError()
                                .errorType(ErrorType.ExecutionAborted)
                                .message("Network error: " + ioe.getMessage()).build()).build();
                throw new BadRequestException(BsonUtils.toBsonDocument(errorResult.toSpecification()).toJson(), HttpStatus.SC_BAD_REQUEST, true, GRAPHQL_RESPONSE_CONTENT_TYPE);
            }
        };
    }

    private static String jseCleanMessage(JsonSyntaxException ex) {
        if (ex.getCause() instanceof MalformedJsonException mje) {
            return "Bad Request: " + mje.getMessage();
        } else if (ex.getMessage() != null) {
            if (ex.getMessage().indexOf("MalformedJsonException") > 0) {
                var index = ex.getMessage().indexOf("MalformedJsonException" + "MalformedJsonException".length());
                return "Bad Request: " + ex.getMessage().substring(index);
            } else {
                return "Bad Request: " + ex.getMessage();
            }
        } else {
            return "Bad Request";
        }
    }

    private String appURI(HttpServerExchange e) {
        var splitPath = e.getRequestPath().split("/");
        return String.join("/", Arrays.copyOfRange(splitPath, 2, splitPath.length));
    }

    private GraphQLApp gqlApp(HttpServerExchange e) throws GraphQLAppDefNotFoundException, GraphQLIllegalAppDefinitionException {
        var appURI = appURI(e);

        Map<String, Object> attachedParams = ((Map<String, Object>) org.restheart.exchange.UndertowHttpExchange.of(e).attachments().get(Request.ATTACHED_PARAMS_KEY));
        var overrideGQLAppsDb = (String) attachedParams.get("override-gql-apps-db");

        return overrideGQLAppsDb == null
                ? AppDefinitionLoadingCache.getLoading(new AppDefinitionRef(this.defaultAppDefDb, this.collection, appURI))
                : AppDefinitionLoadingCache.getLoading(new AppDefinitionRef(overrideGQLAppsDb, this.collection, appURI));
    }

    @Override
    public Consumer<HttpExchange> responseInitializer() {
        return GraphQLResponse::init;
    }

    @Override
    public Function<HttpExchange, GraphQLRequest> request() {
        return GraphQLRequest::of;
    }

    @Override
    public Function<HttpExchange, GraphQLResponse> response() {
        return GraphQLResponse::of;
    }

    /**
     * collect first level query fields are return a comma separated list of their names
     * @param doc
     * @return
     */
    static String queryNames(Document doc) {
        // collect query root fields
        var rootFields = doc.getDefinitionsOfType(OperationDefinition.class).stream()
                .filter(d -> d.getOperation() == Operation.QUERY)
                .map(d -> d.getSelectionSet().getSelectionsOfType(Field.class)
                        .stream()
                        .filter(f -> f.getSelectionSet() != null)
                        .collect(Collectors.toList())).findFirst().orElse(new ArrayList<>());

        // add metric label with queries names
        return rootFields.stream()
                .filter(f -> f.getName() != null)
                .map(Field::getName)
                .collect(Collectors.joining(","));
    }

    public static final String GQL_ACCESS_CONTROL_ALLOW_METHODS = "POST";

    @Override
    public String accessControlAllowMethods(Request<?> r) {
        return GQL_ACCESS_CONTROL_ALLOW_METHODS;
    }
}
