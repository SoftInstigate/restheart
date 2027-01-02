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
package org.restheart.polyglot;

import static org.fusesource.jansi.Ansi.ansi;
import static org.fusesource.jansi.Ansi.Color.GREEN;
import static org.restheart.configuration.Utils.findOrDefault;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import org.graalvm.home.Version;
import org.restheart.configuration.Configuration;
import org.restheart.emails.EmailSender;
import org.restheart.exchange.ServiceRequest;
import org.restheart.exchange.ServiceResponse;
import org.restheart.graal.ImageInfo;
import org.restheart.plugins.Initializer;
import org.restheart.plugins.Inject;
import org.restheart.plugins.OnInit;
import org.restheart.plugins.PluginRecord;
import org.restheart.plugins.PluginsRegistry;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.Service;
import org.restheart.polyglot.interceptors.JSInterceptor;
import org.restheart.polyglot.interceptors.JSInterceptorFactory;
import org.restheart.polyglot.services.JSBsonService;
import org.restheart.polyglot.services.JSByteArrayService;
import org.restheart.polyglot.services.JSJsonService;
import org.restheart.polyglot.services.JSService;
import org.restheart.polyglot.services.JSStringService;
import org.restheart.polyglot.services.NodeService;
import org.restheart.polyglot.spi.Capabilities;
import org.restheart.polyglot.spi.PluginDefinition.Kind;
import org.restheart.polyglot.spi.RhRuntime;
import org.restheart.utils.BootstrapLogger;
import org.restheart.utils.DirectoryWatcher;
import org.restheart.utils.ThreadsUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.base.Objects;
import com.google.common.collect.Lists;
import com.google.gson.JsonIOException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.mongodb.client.MongoClient;

/**
 * Deploys the JavaScript plugins found in the plugins directory, and keeps watching it.
 *
 * <p>A plugin directory has a {@code package.json} listing its modules in {@code rh:services}
 * and {@code rh:interceptors}. Each module is an SDK plugin ({@code defineService} or
 * {@code defineInterceptor} as the default export, importing from {@code restheart:sdk}) or a
 * legacy one ({@code options}, {@code handle}, {@code resolve}). The service variant comes
 * from {@code contentKind}.</p>
 *
 * <p>The capabilities of the SDK come from the providers injected here: {@code mclient} for
 * {@code mongo}, {@code http-client} for {@code http}, {@code emails} for {@code mail}, the
 * registry for {@code providers}. A plugin importing a capability that is not available is
 * not deployed, and the log says which one and why.</p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
@RegisterPlugin(
        name = "polyglotDeployer",
        description = "handles GraalVM polyglot plugins",
        enabledByDefault = true)
public class PolyglotDeployer implements Initializer {

    private static final Logger LOGGER = LoggerFactory.getLogger(PolyglotDeployer.class);
    private static final Map<Path, JSPlugin> DEPLOYEES = new HashMap<>();
    private JSInterceptorFactory jsInterceptorFactory;

    @Inject("registry")
    private PluginsRegistry registry;

    @Inject("rh-config")
    private Configuration config;

    @Inject(value = "mclient", required = false)
    private MongoClient mclientInjected;

    @Inject(value = "http-client", required = false)
    private HttpClient httpClient;

    @Inject(value = "emails", required = false)
    private EmailSender emailSender;

    private Optional<MongoClient> mclient;
    private Capabilities capabilities;

    @OnInit
    public void onInit() {
        if (!isRunningOnGraalVM()) {
            BootstrapLogger.standaloneWarn(LOGGER, "Not running on GraalVM, polyglot plugins deployer disabled!");
            return;
        }

        final Path pluginsDirectory = getPluginsDirectory(config.toMap());

        LOGGER.trace("pluginsDirectory: {}", pluginsDirectory);

        this.mclient = Optional.ofNullable(mclientInjected);
        this.capabilities = new Capabilities(this.mclient, httpClient, httpRequestTimeout(config), emailSender, registry, config);

        LOGGER.info("JavaScript SDK {} capabilities: {}", RhRuntime.SPI_VERSION,
                capabilities.available().entrySet().stream()
                        .map(e -> e.getKey() + (e.getValue() ? "" : " (not available)"))
                        .collect(Collectors.joining(", ")));

        this.jsInterceptorFactory = new JSInterceptorFactory(this.mclient, this.config, this.capabilities);
        deployAll(pluginsDirectory);
        watch(pluginsDirectory);
    }

    /**
     * The request timeout of the shared HTTP client, from the {@code http-client} configuration.
     */
    static Duration httpRequestTimeout(Configuration config) {
        var seconds = config == null ? null : findOrDefault(config.toMap(), "/http-client/request-timeout", (Object) null, true);
        return seconds instanceof Number n && n.longValue() > 0 ? Duration.ofSeconds(n.longValue()) : Duration.ofSeconds(30);
    }

    private boolean isRunningOnGraalVM() {
        try {
            return Version.getCurrent().isRelease();
        } catch (final Throwable cnfe) {
            return false;
        }
    }

    @Override
    public void init() {
        // nothing to do
    }

    private void deployAll(final Path pluginsDirectory) {
        for (final var pluginPath : findJsPluginDirectories(pluginsDirectory)) {
            try {
                if (!checkSpiVersion(pluginPath)) {
                    continue;
                }
                final var services = findServices(pluginPath);
                final var nodeServices = findNodeServices(pluginPath);
                final var interceptors = findInterceptors(pluginPath);
                deploy(services, nodeServices, interceptors);
            } catch (final IOException t) {
                LOGGER.error("Error deploying {}", pluginPath.toAbsolutePath(), t);
            } catch (final InterruptedException t) {
                Thread.currentThread().interrupt();
                LOGGER.error("Error deploying {}", pluginPath.toAbsolutePath(), t);
            }
        }
    }

    private Path pluginPathFromEvent(final Path pluginsDirectory, final Path path) {
        // Get the relative path between pluginsDirectory and subdirectory
        final var relativePath = pluginsDirectory.relativize(path);

        // Return the first element from the relative path (i.e., the pluginDirectory)
        return pluginsDirectory.resolve(relativePath.getName(0));
    }

    private void watch(final Path pluginsDirectory) {
        try {
            final var watcher = new DirectoryWatcher(pluginsDirectory, (path, kind) -> {
                try {
                    // A file or a directory is gone, with the plugins deployed from it. A directory that is deleted
                    // cannot be asked whether it was one, so this comes before the checks on what the path is
                    if ("ENTRY_DELETE".equals(kind.name())) {
                        undeployUnder(path);
                        return;
                    }

                    // Handle directory creation (e.g., copying a plugin directory)
                    if (Files.isDirectory(path) && "ENTRY_CREATE".equals(kind.name())) {
                        LOGGER.info("New plugin directory detected: {}", path);
                        // a directory that replaces one with the same name: what was deployed from the old one goes,
                        // also where the events of its deletion did not arrive, or the interceptors would run twice
                        undeployUnder(path);
                        if (!checkSpiVersion(path)) {
                            return;
                        }
                        final var services = findServices(path);
                        final var nodeServices = findNodeServices(path);
                        final var interceptors = findInterceptors(path);
                        deploy(services, nodeServices, interceptors);
                        return;
                    }

                    // Ignore other directory events (ENTRY_MODIFY, ENTRY_DELETE on directories)
                    if (Files.isDirectory(path)) {
                        return;
                    }

                    // package.json written or changed: a plugin file copied before it was skipped,
                    // since package.json did not declare it yet (#804)
                    if (isPackageJson(pluginsDirectory, path)
                            && ("ENTRY_CREATE".equals(kind.name()) || "ENTRY_MODIFY".equals(kind.name()))) {
                        deployDeclared(path.getParent());
                        return;
                    }

                    // Handle .mjs file events
                    if (path.toString().endsWith(".mjs")) {
                        switch (kind.name()) {
                            case "ENTRY_CREATE", "ENTRY_MODIFY" -> {
                                undeploy(path);
                                final var pluginDir = pluginPathFromEvent(pluginsDirectory, path);
                                if (!checkSpiVersion(pluginDir)) {
                                    return;
                                }
                                final var services = findServices(pluginDir);
                                final var interceptors = findInterceptors(pluginDir);

                                // Deploy all services
                                for (final Path service : services) {
                                    if (service.equals(path)) {
                                        deployService(path);
                                    }
                                }

                                // Deploy all interceptors
                                for (final Path interceptor : interceptors) {
                                    if (interceptor.equals(path)) {
                                        deployInterceptor(path);
                                    }
                                }
                            }
                            default -> {
                            }
                        }
                    }
                } catch (IOException | InterruptedException ex) {
                    LOGGER.error("Error handling fs event {} for file {}", kind, path, ex);
                }
            });

            ThreadsUtils.virtualThreadsExecutor().execute(watcher);
        } catch (final IOException ex) {
            LOGGER.error("Error watching: {}", pluginsDirectory.toAbsolutePath(), ex);
        }
    }

    /**
     * @return true if path is the package.json of a plugin directory, i.e. of a direct
     *         subdirectory of the plugins directory
     */
    private boolean isPackageJson(final Path pluginsDirectory, final Path path) {
        return "package.json".equals(path.getFileName().toString())
                && path.getParent() != null
                && path.getParent().equals(pluginPathFromEvent(pluginsDirectory, path));
    }

    /**
     * Aligns the deployed plugins of a directory with what its package.json declares:
     * deploys the declared plugins not deployed yet and undeploys the ones it no longer
     * declares. A deployed plugin is not deployed again.
     *
     * <p>Copying a plugin directory creates its files one by one: a plugin file that
     * appears before package.json is not declared yet and is skipped by its own event,
     * so it is deployed here, when package.json appears (#804).</p>
     */
    private void deployDeclared(final Path pluginDir) throws IOException, InterruptedException {
        if (!checkSpiVersion(pluginDir)) {
            return;
        }

        final var services = findServices(pluginDir);
        final var nodeServices = findNodeServices(pluginDir);
        final var interceptors = findInterceptors(pluginDir);

        final var declared = new HashSet<Path>();
        services.forEach(p -> declared.add(p.toAbsolutePath()));
        nodeServices.forEach(p -> declared.add(p.toAbsolutePath()));
        interceptors.forEach(p -> declared.add(p.toAbsolutePath()));

        final var dir = pluginDir.toAbsolutePath();

        final var noLongerDeclared = DEPLOYEES.keySet().stream()
                .filter(p -> p.startsWith(dir) && !declared.contains(p))
                .toList();

        for (final var p : noLongerDeclared) {
            undeploy(p);
        }

        deploy(notDeployed(services), notDeployed(nodeServices), notDeployed(interceptors));
    }

    private static List<Path> notDeployed(final List<Path> plugins) {
        return plugins.stream().filter(p -> !DEPLOYEES.containsKey(p.toAbsolutePath())).toList();
    }

    public static final String PLUGINS_DIRECTORY_XPATH = "/core/plugins-directory";

    private Path getPluginsDirectory(final Map<String, Object> args) {
        final var pluginsPath = Path.of(findOrDefault(args, PLUGINS_DIRECTORY_XPATH, "plugins", false));

        if (pluginsPath.isAbsolute()) {
            return pluginsPath;
        }
        // this is to allow specifying the plugins directory path
        // relative to the jar (also working when running from classes)
        final var location = this.getClass().getProtectionDomain().getCodeSource().getLocation();
        URI locationUri;

        try {
            // Handle Windows paths correctly
            if (location.getProtocol().equals("file")) {
                String path = location.getPath();
                // Remove leading slash from Windows paths
                if (path.matches("^/[A-Za-z]:/.*")) {
                    path = path.substring(1);
                }
                locationUri = new File(path).toURI();
            } else {
                locationUri = location.toURI();
            }

            if (ImageInfo.inImageRuntimeCode()) {
                // directory relative to the one containing the native image executable
                LOGGER.trace("Code is executing at image runtime");
                return Path.of(locationUri).toAbsolutePath().normalize().getParent().resolve(pluginsPath);
            } else {
                // the directory containing the plugin jar is the plugins directory
                LOGGER.trace("Code is executing at development time");
                return Path.of(locationUri).toAbsolutePath().normalize().getParent();
            }
        } catch (final URISyntaxException uee) {
            throw new IllegalStateException(uee);
        }

    }

    private List<Path> findJsPluginDirectories(final Path pluginsDirectory) {
        if (!checkPluginDirectory(pluginsDirectory)) {
            LOGGER.error("js plugins will not be deployed");
            return Lists.newArrayList();
        }

        final var paths = new ArrayList<Path>();

        try (DirectoryStream<Path> directoryStream = Files.newDirectoryStream(pluginsDirectory)) {
            for (final Path path : directoryStream) {
                final var services = findServices(path, false);
                final var interceptors = findInterceptors(path, false);
                final var nodeServices = findNodeServices(path, false);
                if (!services.isEmpty() || !nodeServices.isEmpty() || !interceptors.isEmpty()) {
                    paths.add(path);
                    LOGGER.info("Found js plugin directory {}", path);
                }
            }
        } catch (final IOException ex) {
            LOGGER.error("Cannot read js plugin directory {}", pluginsDirectory, ex);
        }

        return paths;
    }

    private boolean checkPluginDirectory(final Path pluginsDirectory) {
        if (pluginsDirectory == null) {
            LOGGER.error("Plugin directory {} configuration option not set");
            return false;
        }

        if (!Files.exists(pluginsDirectory)) {
            LOGGER.error("Plugin directory {} does not exist", pluginsDirectory);
            return false;
        }

        if (!Files.isReadable(pluginsDirectory)) {
            LOGGER.error("Plugin directory {} is not readable", pluginsDirectory);
            return false;
        }

        return true;
    }

    /**
     * A plugin built against a future SDK is refused: {@code "rh:spi"} in {@code package.json}
     * names the major it was written for.
     *
     * @return whether the plugin directory can be deployed
     */
    private boolean checkSpiVersion(final Path pluginDir) {
        final var pkg = readPackageJson(pluginDir);

        if (pkg == null || !pkg.has("rh:spi")) {
            return true;
        }

        final var spi = pkg.get("rh:spi");

        if (!spi.isJsonPrimitive() || !spi.getAsJsonPrimitive().isNumber()) {
            LOGGER.error("Plugin {} not deployed: rh:spi in package.json must be a number, got {}", pluginDir, spi);
            return false;
        }

        if (spi.getAsInt() > RhRuntime.SPI_VERSION) {
            LOGGER.error("Plugin {} not deployed: it needs SDK version {} (rh:spi in package.json), this RESTHeart has version {}",
                    pluginDir, spi.getAsInt(), RhRuntime.SPI_VERSION);
            return false;
        }

        return true;
    }

    private JsonObject readPackageJson(final Path pluginDir) {
        final var packagePath = pluginDir.resolve("package.json");

        if (!Files.isRegularFile(packagePath)) {
            return null;
        }

        try {
            final var p = JsonParser.parseReader(Files.newBufferedReader(packagePath));
            return p.isJsonObject() ? p.getAsJsonObject() : null;
        } catch (JsonIOException | JsonSyntaxException | IOException t) {
            LOGGER.error("Error reading {}", packagePath, t);
            return null;
        }
    }

    private List<Path> findServices(final Path path) {
        return findServices(path, true);
    }

    private List<Path> findServices(final Path path, final boolean checkPluginFiles) {
        return findDeclaredPlugins(path, "rh:services", checkPluginFiles);
    }

    private List<Path> findNodeServices(final Path path) {
        return findNodeServices(path, true);
    }

    private List<Path> findNodeServices(final Path path, final boolean checkPluginFiles) {
        return findDeclaredPlugins(path, "rh:node-services", checkPluginFiles);
    }

    private List<Path> findInterceptors(final Path path) {
        return findInterceptors(path, true);
    }

    private List<Path> findInterceptors(final Path path, final boolean checkPluginFiles) {
        return findDeclaredPlugins(path, "rh:interceptors", checkPluginFiles);
    }

    private List<Path> findDeclaredPlugins(final Path path, final String prop, final boolean checkPluginFiles) {
        if (!Files.isDirectory(path)) {
            return Lists.newArrayList();
        }

        final var pkg = readPackageJson(path);

        if (pkg == null || !pkg.has(prop) || !pkg.get(prop).isJsonArray() || pkg.getAsJsonArray(prop).size() == 0) {
            return Lists.newArrayList();
        }

        final List<Path> ret = Lists.newArrayList();
        final var packagePath = path.resolve("package.json");

        pkg.getAsJsonArray(prop).forEach(item -> {
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                final var pluginPath = path.resolve(item.getAsString());

                if (checkPluginFiles) {
                    if (Files.isRegularFile(pluginPath)) {
                        // files are already filtered to .mjs by the deployer, so
                        // Source.findLanguage() is not needed: it would need the
                        // plugins classloader to see js-language
                        ret.add(pluginPath);
                    } else {
                        LOGGER.warn("pluging not found {}, it is declared in {}", pluginPath.toAbsolutePath(),
                                packagePath.toAbsolutePath());
                    }
                } else {
                    ret.add(pluginPath);
                }
            }
        });

        return ret;
    }

    private void deploy(final List<Path> services, final List<Path> nodeServices, final List<Path> interceptors)
            throws IOException, InterruptedException {
        for (final Path service : services) {
            deployService(service);
        }

        for (final Path nodeService : nodeServices) {
            deployNodeService(nodeService);
        }

        for (final Path interceptor : interceptors) {
            deployInterceptor(interceptor);
        }
    }

    private void deployService(final Path pluginPath) throws IOException, InterruptedException {
        if (isRunningOnNode()) {
            throw new IllegalStateException("Cannot deploy a CommonJs service, RESTHeart is running on Node");
        }

        try {
            final var loaded = PluginLoader.load(pluginPath, Kind.SERVICE, this.capabilities, this.config, this.mclient);
            final var def = loaded.definition();

            final JSService srv = switch (def.contentKind()) {
                case JSON -> new JSJsonService(def, loaded.runtime(), this.config, this.mclient);
                case BSON -> new JSBsonService(def, loaded.runtime(), this.config, this.mclient);
                case BYTES -> new JSByteArrayService(def, loaded.runtime(), this.config, this.mclient);
                default -> new JSStringService(def, loaded.runtime(), this.config, this.mclient);
            };

            final var pluginRecord = new PluginRecord<Service<? extends ServiceRequest<?>, ? extends ServiceResponse<?>>>(
                    srv.name(),
                    srv.getDescription(),
                    srv.secured(),
                    true,
                    srv.getClass().getName(),
                    (Service<? extends ServiceRequest<?>, ? extends ServiceResponse<?>>) srv,
                    new HashMap<>());

            registry.plugService(pluginRecord, srv.uri(), srv.matchPolicy(), srv.secured());

            DEPLOYEES.put(pluginPath.toAbsolutePath(), srv);

            LOGGER.info(ansi().fg(GREEN)
                            .a("Service '{}' deployed at URI '{}' with description: '{}'. Secured: {}. Uri match policy: {}. Content: {}{}")
                            .reset().toString(), srv.name(), srv.uri(), srv.getDescription(), srv.secured(), srv.matchPolicy(),
                    def.contentKind().key(), def.sdk() ? "" : " (legacy plugin, see the JavaScript SDK docs)");
        } catch (PluginLoader.MissingCapabilityException e) {
            LOGGER.error("Service not deployed: {}", e.getMessage());
        } catch (IllegalArgumentException | IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().contains("require is not defined")) {
                LOGGER.error(
                        "Error deploying plugin {}. Resolution: Try running 'npm install' for required dependencies.",
                        pluginPath);
            } else {
                LOGGER.error("Error deploying plugin {}", pluginPath, e);
            }
        }
    }

    private void deployNodeService(final Path pluginPath) throws IOException {
        if (!isRunningOnNode()) {
            throw new IllegalStateException("Cannot deploy a node service, RESTHeart is not running on Node");
        }

        LOGGER.warn("Node JS plugins are experimental and are likely to change in future");
        final var executor = Executors.newSingleThreadExecutor();
        executor.submit(() -> {
            try {
                final var srvf = NodeService.get(pluginPath, this.mclient, this.config);

                final var srv = srvf.get(30, TimeUnit.SECONDS);

                final var pluginRecord = new PluginRecord<Service<? extends ServiceRequest<?>, ? extends ServiceResponse<?>>>(
                        srv.name(), "description", srv.secured(), true, srv.getClass().getName(), srv, new HashMap<>());

                registry.plugService(pluginRecord, srv.uri(), srv.matchPolicy(), srv.secured());

                DEPLOYEES.put(pluginPath.toAbsolutePath(), srv);

                LOGGER.info(ansi().fg(GREEN).a(
                                "Service '{}' deployed at URI '{}' with description: '{}'. Secured: {}. Uri match policy: {}")
                                .reset().toString(), srv.name(), srv.uri(), srv.getDescription(), srv.secured(),
                        srv.matchPolicy());
            } catch (IOException | InterruptedException | ExecutionException | TimeoutException ex) {
                LOGGER.error("Error deploying node service {}", pluginPath, ex);
                Thread.currentThread().interrupt();
                executor.shutdownNow();
            }
        });
        executor.shutdown();
    }

    private void deployInterceptor(final Path pluginPath) throws IOException, InterruptedException {
        if (isRunningOnNode()) {
            throw new IllegalStateException("Cannot deploy a CommonJs interceptor, RESTHeart is running on Node");
        }

        try {
            final var interceptorRecord = this.jsInterceptorFactory.create(pluginPath);
            final var interceptor = (JSInterceptor<?, ?>) interceptorRecord.getInstance();

            registry.addInterceptor(interceptorRecord);

            DEPLOYEES.put(pluginPath.toAbsolutePath(), interceptor);

            LOGGER.info(ansi().fg(GREEN).a("Interceptor '{}' deployed with description: '{}'. Intercept point: {}. Content: {}{}").reset().toString(),
                    interceptorRecord.getName(),
                    interceptorRecord.getDescription(),
                    interceptor.getInterceptPoint(),
                    interceptor.definition().contentKind().key(),
                    interceptor.definition().sdk() ? "" : " (legacy plugin, see the JavaScript SDK docs)");
        } catch (PluginLoader.MissingCapabilityException e) {
            LOGGER.error("Interceptor not deployed: {}", e.getMessage());
        } catch (IllegalArgumentException | IllegalStateException e) {
            LOGGER.error("Error deploying plugin {}", pluginPath, e);
        }
    }

    private void undeploy(final Path pluginPath) {
        // the plugins are known by their absolute path
        final var path = pluginPath.toAbsolutePath();
        undeployServices(path);
        undeployInterceptors(path);
    }

    /**
     * Undeploys the plugin deployed from a file, or every plugin deployed from the files of a directory.
     *
     * @param path a plugin file or a directory, that may no longer exist
     */
    private void undeployUnder(final Path path) {
        final var root = path.toAbsolutePath();

        for (final var deployed : DEPLOYEES.keySet().stream().filter(p -> p.startsWith(root)).toList()) {
            undeploy(deployed);
        }
    }

    private void undeployServices(final Path pluginPath) {
        final var pathsToUndeploy = DEPLOYEES.keySet().stream()
                .filter(path -> (DEPLOYEES.get(path) instanceof JSService))
                .filter(path -> path.equals(pluginPath))
                .collect(Collectors.toList());

        for (final var pathToUndeploy : pathsToUndeploy) {
            final var _toUndeploy = DEPLOYEES.remove(pathToUndeploy);

            if (_toUndeploy != null && _toUndeploy instanceof final JSService toUndeploy) {
                registry.unplug(toUndeploy.uri(), toUndeploy.matchPolicy());
                toUndeploy.close();

                LOGGER.info(ansi().fg(GREEN).a("Service '{}' bound to '{}' undeployed").reset().toString(),
                        toUndeploy.name(), toUndeploy.uri());
            }
        }
    }

    private void undeployInterceptors(final Path pluginPath) {
        final var pathsToUndeploy = DEPLOYEES.keySet().stream()
                .filter(path -> DEPLOYEES.get(path) instanceof JSInterceptor)
                .filter(path -> path.equals(pluginPath))
                .collect(Collectors.toList());

        for (final var pathToUndeploy : pathsToUndeploy) {
            final var toUndeploy = DEPLOYEES.remove(pathToUndeploy);
            final var removed = registry
                    .removeInterceptorIf(interceptor -> Objects.equal(interceptor.getName(), toUndeploy.name()));

            if (removed) {
                toUndeploy.close();
                LOGGER.info(ansi().fg(GREEN).a("Interceptor '{}' undeployed").reset().toString(), toUndeploy.name());
            } else {
                LOGGER.warn("Interceptor {} was not undeployed", toUndeploy.name());
            }
        }
    }

    private boolean isRunningOnNode() {
        return NodeQueue.instance().isRunningOnNode();
    }
}
