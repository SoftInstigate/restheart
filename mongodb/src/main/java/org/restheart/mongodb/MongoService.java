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
package org.restheart.mongodb;

import org.restheart.http.HttpExchange;
import static io.undertow.util.Headers.ETAG_STRING;
import static io.undertow.util.Headers.LOCATION_STRING;
import static org.restheart.mongodb.MongoServiceConfigurationKeys.MONGO_MOUNT_WHAT_KEY;
import static org.restheart.mongodb.MongoServiceConfigurationKeys.MONGO_MOUNT_WHERE_KEY;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import org.restheart.configuration.ConfigurationException;
import org.restheart.exchange.BadRequestException;
import org.restheart.exchange.MongoRequest;
import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.exchange.MongoResponse;
import org.restheart.exchange.Request;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.handlers.PipelinedWrappingHandler;
import org.restheart.mongodb.exchange.MongoRequestPropsInjector;
import org.restheart.mongodb.handlers.ErrorHandler;
import org.restheart.mongodb.handlers.RequestDispatcherHandler;
import org.restheart.mongodb.handlers.injectors.ClientSessionInjector;
import org.restheart.mongodb.handlers.injectors.ETagPolicyInjector;
import org.restheart.mongodb.mcp.MongoMcpAwareImpl;
import org.restheart.mongodb.utils.MongoMountResolverImpl;
import org.restheart.mongodb.utils.MongoURLUtils;
import org.restheart.plugins.Inject;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.PluginsRegistry;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.Service;
import org.restheart.plugins.mcp.McpAware;
import org.restheart.plugins.mcp.McpContext;
import org.restheart.plugins.mcp.McpResource;
import org.restheart.utils.BootstrapLogger;
import org.restheart.utils.HttpStatus;
import org.restheart.utils.PluginUtils;
import org.restheart.utils.URLUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mongodb.client.MongoClient;

import io.undertow.server.HttpServerExchange;
import org.restheart.handlers.PathRouter;
import org.restheart.handlers.PathTemplateRouter;
import org.restheart.path.PathMatcher;
import org.restheart.path.PathTemplate;
import org.restheart.path.PathTemplateMatcher;

/**
 * The Service that handles requests to mongodb resources
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
@RegisterPlugin(
        name = "mongo",
        description = "handles requests to mongodb resources",
        secure = true,
        enabledByDefault = true,
        defaultURI = "/",
        priority = Integer.MIN_VALUE)
public class MongoService implements Service<MongoRequest, MongoResponse>, McpAware {
    private static final Logger LOGGER = LoggerFactory.getLogger(MongoService.class);

    private String myURI = null;

    private PipelinedHandler pipeline;

    @Inject("mclient")
    private MongoClient mclient;

    @Inject("registry")
    private PluginsRegistry registry;

    /**
     * PathMatcher is used by the root PathHandler to route the call. Here we
     * use the same logic to identify the correct MongoMount in order to
     * correctly init the BsonRequest
     */
    private PathMatcher<MongoMount> mongoMounts = null;
    private PathTemplateMatcher<MongoMount> templateMongoMounts = null;

    private MongoMcpAwareImpl mcpAware;

    @OnInit
    public void init() {
        this.myURI = myURI();
        this.pipeline = getBasePipeline();

        // check that all mounts are either all paths or all path templates
        boolean allPathTemplates = MongoServiceConfiguration.get().getMongoMounts()
                .stream()
                .map(m -> (String) m.get(MONGO_MOUNT_WHERE_KEY))
                .allMatch(MongoService::isPathTemplate);

        if (!allPathTemplates) {
            // init mongoMounts
            this.mongoMounts = new PathMatcher<>();
            getMongoMounts().stream().forEachOrdered(mm -> mongoMounts.addPrefixPath(mm.uri, mm));
        } else {
            // init templateMongoMounts
            this.templateMongoMounts = new PathTemplateMatcher<>();
            getMongoMounts().stream().forEachOrdered(mm -> templateMongoMounts.add(mm.uri, mm));
        }

        this.mcpAware = MongoMcpAwareImpl.create(registry);
    }

    @Override
    public List<McpResource> describeMcp(McpContext ctx) {
        return mcpAware.describeMcp(ctx);
    }

    // No describeTemplates() override: McpService.syncResourceRegistry() now derives a
    // resource-specific template directly from each readable action's own declared params, so
    // there's no mount-wide shape left to contribute here — falls through to McpAware's own
    // default (no templates). See MongoMcpAwareImpl's comment for the full reasoning.

    @Override
    public Optional<AutoCloseable> watch(McpContext ctx, String resourceUri, Runnable onChange) {
        return mcpAware.watch(ctx, resourceUri, onChange);
    }

    @Override
    public void handle(MongoRequest request, MongoResponse response) throws Exception {
        // Handle OPTIONS requests for CORS preflight
        if (request.isOptions()) {
            handleOptions(request);
            return;
        }

        // see method javadoc for more information
        resetRelativePath(request);

        if (mclient != null) {
            this.pipeline.handleRequest(request.getExchange());
        } else {
            final var error = "MongoDB is not available";

            response.error(500, error);
            LOGGER.error(error);
        }
    }

    /**
     * getHandlersPipe
     *
     * @return a GracefulShutdownHandler
     */
    private PipelinedHandler getBasePipeline() throws ConfigurationException {
        var rootHandler = new PathRouter();

        var _pipeline = PipelinedWrappingHandler.wrap(new ErrorHandler(
                PipelinedHandler.pipe(
                        ClientSessionInjector.build(),
                        new ETagPolicyInjector(),
                        RequestDispatcherHandler.getInstance())));

        // check that all mounts are either all paths or all path templates
        var allPathTemplates = MongoServiceConfiguration.get().getMongoMounts()
                .stream()
                .map(m -> (String) m.get(MONGO_MOUNT_WHERE_KEY))
                .allMatch(MongoService::isPathTemplate);

        var allPaths = MongoServiceConfiguration.get().getMongoMounts()
                .stream()
                .map(m -> (String) m.get(MONGO_MOUNT_WHERE_KEY))
                .noneMatch(MongoService::isPathTemplate);

        var pathsTemplates = new PathTemplateRouter();

        if (!allPathTemplates && !allPaths) {
            LOGGER.error("No mongo resource mounted! Check your mongo-mounts."
                    + " where url must be either all absolute paths"
                    + " or all path templates");
        } else {
            var mongoEndpointMappings = MongoServiceConfiguration.get().getMongoMounts();

            if (mongoEndpointMappings.isEmpty()) {
                BootstrapLogger.startPhase(LOGGER, "MONGODB RESOURCE BINDING");
                BootstrapLogger.debugInfo(LOGGER, "No MongoDB resources configured");
                BootstrapLogger.endPhase(LOGGER, "MONGODB RESOURCE BINDING COMPLETED");
            } else {
                BootstrapLogger.startPhase(LOGGER, "MONGODB RESOURCE BINDING");
                var startTime = System.currentTimeMillis();

                mongoEndpointMappings.stream().forEach(m -> {
                    var uri = resolveURI((String) m.get(MONGO_MOUNT_WHERE_KEY));
                    var resource = (String) m.get(MONGO_MOUNT_WHAT_KEY);

                    if (allPathTemplates) {
                        pathsTemplates.add(uri, _pipeline);
                    } else {
                        rootHandler.addPrefixPath(uri, _pipeline);
                    }

                    BootstrapLogger.debugItem(LOGGER, "URI {} bound to MongoDB resource {}", uri, resource);
                });

                if (allPathTemplates) {
                    rootHandler.addPrefixPath(myURI(), pathsTemplates);
                }

                var duration = System.currentTimeMillis() - startTime;
                BootstrapLogger.endPhase(LOGGER, "MONGODB RESOURCE BINDING COMPLETED in {}ms", duration);
            }
        }

        return PipelinedWrappingHandler.wrap(rootHandler);
    }

    private static boolean isPathTemplate(final String url) {
        return !PathTemplate.create(url).getParameterNames().isEmpty();
    }

    /**
     * Return the MongoRequest initializer
     *
     * @return
     */
    @Override
    public Consumer<HttpExchange> requestInitializer() {
        return e -> {
            var path = e.path();

            var mm = mongoMountsMatch(UndertowHttpExchange.undertow(e), path);

            if (mm != null) {
                MongoRequest.init(e, mm.uri, mm.resource);
            } else {
                LOGGER.warn("No MongoDB resource bound for {}. "
                        + "Check mongo service configuration: "
                        + "'mongo-mounts' and plugin arg 'uri'", path);
                throw new BadRequestException("No MongoDB resource bound for " + path, HttpStatus.SC_BAD_GATEWAY);
            }
        };
    }

    private MongoMount mongoMountsMatch(HttpServerExchange exchange, String path) {
        if (mongoMounts != null) {
            var mm = mongoMounts.match(path);
            return mm != null
                    ? mm.getValue()
                    : null;
        } else if (templateMongoMounts != null) {
            var tmm = templateMongoMounts.match(path);
            exchange.putAttachment(PathTemplateRouter.PATH_TEMPLATE_MATCH, tmm);
            return tmm != null
                    ? tmm.getValue()
                    : null;
        } else {
            return null;
        }
    }

    @Override
    public Consumer<HttpExchange> responseInitializer() {
        return e -> {
            MongoResponse.init(e);

            // MongoRequestPropsInjector requires
            // that both MongoRequest and MongoResponse are initialized
            // so we need to inject propertis here

            MongoRequestPropsInjector.inject(UndertowHttpExchange.undertow(e));
        };
    }

    @Override
    public Function<HttpExchange, MongoRequest> request() {
        return e -> {
            var req = MongoRequest.of(e);

            // Set the resolver for lazy initialization of resolved context
            req.resolver(MongoMountResolverImpl.getInstance());

            return req;
        };
    }

    @Override
    public Function<HttpExchange, MongoResponse> response() {
        return MongoResponse::of;
    }

    private Set<MongoMount> getMongoMounts() {
        final var ret = new LinkedHashSet<MongoMount>();

        MongoServiceConfiguration.get().getMongoMounts()
                .stream()
                .forEachOrdered(e -> ret.add(new MongoMount((String) e.get(MONGO_MOUNT_WHAT_KEY),
                        resolveURI((String) e.get(MONGO_MOUNT_WHERE_KEY)))));

        return ret;
    }

    /**
     *
     * @param uri
     * @return the URI composed of serviceUri + uri
     */
    private String resolveURI(String uri) {
        if ("".equals(myURI) || "/".equals(myURI)) {
            return uri;
        } else if (uri == null) {
            return MongoURLUtils.removeTrailingSlashes(myURI);
        } else {
            return MongoURLUtils.removeTrailingSlashes(myURI.concat(uri));
        }
    }

    private String myURI() {
        var uri = MongoServiceConfiguration.get().getUri();

        if (uri == null || "/".equals(uri)) {
            return PluginUtils.defaultURI(this);
        } else {
            return MongoURLUtils.removeTrailingSlashes(uri);
        }
    }

    /**
     * helper class to store mongo mounts info
     *
     * @param resource the mongo resource (eg. /db/coll)
     * @param uri the mount uri (eg. /myapp/data)
     */
    public static record MongoMount(String resource, String uri) {
        public MongoMount(String resource, String uri) {
            if (uri == null) {
                throw new IllegalArgumentException("'where' cannot be null. check your 'mongo-mounts'.");
            }

            if (!uri.startsWith("/")) {
                throw new IllegalArgumentException("'where' must start with \"/\". check your 'mongo-mounts'");
            }

            if (resource == null) {
                throw new IllegalArgumentException("'what' cannot be null. check your 'mongo-mounts'.");
            }

            if (!uri.startsWith("/") && !uri.equals("*")) {
                throw new IllegalArgumentException(
                        "'what' must be * (all db resorces) or start with \"/\". (eg. /db/coll) check your 'mongo-mounts'");
            }

            this.resource = resource;
            this.uri = URLUtils.removeTrailingSlashes(uri);
        }

        @Override
        public String toString() {
            return "MongoMount(" + uri + " -> " + resource + ")";
        }
    }

    /**
     * reset the exchange relative path to the request path
     *
     * this is needed because undertow PathHandler first uses the relative path
     * to match the request and then updates it. MongoService uses a second
     * instance of PathHandler that will fail matching the relative path that
     * was updated by restheart-core's root PathHandler
     *
     * @param request
     */
    @SuppressWarnings("rawtypes")
    private void resetRelativePath(Request request) {
        request.getExchange().setRelativePath(request.path());
    }

    private final static String LOCATION_ETAG = LOCATION_STRING + ", " + ETAG_STRING;
    // an aggregation may answer with Warning: 299 when a plugin bounded what its stage asked for
    // ($vectorScan's max-candidates-cap, restheart/#755); a browser reads it only if exposed
    private final static String ETAG_WARNING = ETAG_STRING + ", Warning";

    // Optimized: only non-CORS-safelisted headers
    // Note: Content-Type is safelisted only for form values, not for application/json
    private final static String ALLOW_HEADERS_BASE = "Authorization, Content-Type, X-Requested-With, No-Auth-Challenge";
    private final static String ALLOW_HEADERS_WITH_IF_MATCH = ALLOW_HEADERS_BASE + ", If-Match";
    private final static String ALLOW_HEADERS_WITH_IF_MATCH_AND_IF_NONE_MATCH = ALLOW_HEADERS_BASE + ", If-Match, If-None-Match";

    @Override
    public String accessControlAllowHeaders(Request<?> r) {
        var defaultHeaders = Service.super.accessControlAllowHeaders(r);

        if (r instanceof MongoRequest mr) {
            return switch (mr.type()) {
                case INVALID -> "";

                case ROOT, ROOT_SIZE, AGGREGATION, COLLECTION_INDEXES, FILE_BINARY, CHANGE_STREAM -> ALLOW_HEADERS_BASE;

                case DOCUMENT, FILE, SCHEMA -> ALLOW_HEADERS_WITH_IF_MATCH_AND_IF_NONE_MATCH;

                default -> ALLOW_HEADERS_WITH_IF_MATCH;
            };
        } else {
            return defaultHeaders;
        }
    }

    @Override
    public String accessControlExposeHeaders(Request<?> r) {
        // Only return expose headers for MongoRequest, not for other services
        if (!(r instanceof MongoRequest mr)) {
            return "";
        }

        return switch (mr.type()) {
            case ROOT -> "";

            case COLLECTION, FILES_BUCKET, SCHEMA_STORE, SESSIONS, TRANSACTIONS ->
                mr.isPost() ? LOCATION_ETAG : ETAG_STRING;

            case AGGREGATION -> ETAG_WARNING;

            default -> ETAG_STRING;
        };
    }

    private final static String GET = "GET";
    private final static String POST = "POST";
    private final static String DELETE = "DELETE";
    private final static String GET_POST = "GET, POST";
    private final static String PUT_DELETE = "PUT, DELETE";
    private final static String PATCH_DELETE = "PATCH, DELETE";
    private final static String GET_PUT_DELETE = "GET, PUT, DELETE";
    private final static String GET_PUT_PATCH_DELETE = "GET, PUT, PATCH, DELETE";
    private final static String GET_PUT_PATCH_POST_DELETE = "GET, PUT, PATCH, POST, DELETE";

    @Override
    public String accessControlAllowMethods(Request<?> r) {
        if (r instanceof MongoRequest mr) {
            return switch (mr.type()) {
                case INVALID -> "";

                case ROOT, ROOT_SIZE, DB_SIZE, DB_META, COLLECTION_META, COLLECTION_SIZE, CHANGE_STREAM,
                    COLLECTION_INDEXES, FILES_BUCKET_SIZE, FILES_BUCKET_META, FILE_BINARY, AGGREGATION,
                    SCHEMA_STORE_SIZE, SCHEMA_STORE_META -> GET;

                case DB, DOCUMENT, FILE -> GET_PUT_PATCH_DELETE;

                case SCHEMA -> GET_PUT_DELETE;

                case COLLECTION, FILES_BUCKET, SCHEMA_STORE -> GET_PUT_PATCH_POST_DELETE;

                case BULK_DOCUMENTS, TRANSACTION -> PATCH_DELETE;

                case BULK_FILES -> DELETE;

                case INDEX -> PUT_DELETE;

                case SESSION -> DELETE;

                case SESSIONS -> POST;

                case TRANSACTIONS -> GET_POST;
            };

        } else {
            return Service.super.accessControlAllowMethods(r);
        }
    }
}
