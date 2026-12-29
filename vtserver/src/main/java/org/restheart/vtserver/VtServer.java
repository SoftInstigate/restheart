/*-
 * ========================LICENSE_START=================================
 * restheart-vtserver
 * %%
 * Copyright (C) 2026 SoftInstigate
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
package org.restheart.vtserver;

import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.net.URI;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.restheart.configuration.Configuration;
import org.restheart.configuration.ProxiedResource;
import org.restheart.exchange.ByteArrayProxyResponse;
import org.restheart.exchange.Exchange;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.handlers.WorkingThreadsPoolDispatcher;
import org.restheart.http.HttpExchange;
import org.restheart.http.HttpServer;
import org.restheart.http.WebSocketConnection;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.utils.BootstrapLogger;
import org.restheart.utils.HttpStatus;
import org.restheart.utils.InProcessDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The HTTP server of RESTHeart on virtual threads. When a request arrives, one reads it, runs the pipeline and
 * writes the response with blocking calls; an idle connection has none, see {@link Readiness}.
 * The protocols come from libraries that only work on bytes, see {@link Native}.
 */
@RegisterPlugin(name = "vtServer",
        description = "the HTTP server of RESTHeart on virtual threads",
        enabledByDefault = false)
public final class VtServer implements HttpServer {
    private static final Logger LOGGER = LoggerFactory.getLogger(VtServer.class);
    private static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS");
    private static final int BACKLOG = 1024;

    static {
        Proxy.allowHostHeader();
    }

    private final List<ServerSocketChannel> listeners = new ArrayList<>(2);
    private final Deadline.Watch deadlines = new Deadline.Watch();
    /** the requests in progress; a stream of events or a WebSocket is not one */
    private final AtomicInteger inProgress = new AtomicInteger();
    private final InProcessDispatcher inProcessDispatcher = new MemoryDispatcher(this);
    private volatile Settings settings;
    private volatile int webSocketMaxMessageSize = 1024 * 1024;
    private volatile PipelinedHandler root;
    private volatile boolean stopping;
    private volatile Readiness[] readiness = {};
    /** the connections accepted so far: each one goes to the next selector */
    private final AtomicInteger accepted = new AtomicInteger();

    @Override
    public void start(final PipelinedHandler root, final Configuration configuration) throws Exception {
        prepareVirtualThreads(configuration);
        this.root = root;
        this.settings = Settings.of(configuration);
        this.webSocketMaxMessageSize = Settings.webSocketMaxMessageSize(configuration);
        if (Settings.http2Asked(configuration)) {
            LOGGER.warn("The configuration enables HTTP/2, but vtServer speaks HTTP/1.1: for HTTP/2 enable undertowServer, and set it with undertowServer/http2");
        }

        // now, not at the first request: a server that cannot read a request must not start
        NativeLibrary.load(Settings.nativeLibraryDirectory(configuration));
        deadlines.start();
        final var selectors = new Readiness[Settings.selectors(configuration)];
        for (int i = 0;i < selectors.length;i++) {
            selectors[i] = new Readiness(Settings.nonBlockingOnSelector(configuration));
        }
        readiness = selectors;

        final var https = configuration.httpsListener();
        if (https.enabled()) {
            listen("HTTPS", https.host(), https.port(), sslContext(https.keystorePath(), https.keystorePwd(), https.certificatePwd()));
        }
        final var http = configuration.httpListener();
        if (http.enabled()) {
            listen("HTTP", http.host(), http.port(), null);
        }
    }

    /** These properties count only if they are set before the first virtual thread runs, or waits for a socket. */
    private static void prepareVirtualThreads(final Configuration configuration) {
        System.setProperty("jdk.virtualThreadScheduler.parallelism", String.valueOf(Settings.systemThreads(configuration)));
        System.setProperty("jdk.virtualThreadScheduler.maxPoolSize", String.valueOf(configuration.coreModule().workersSchedulerMaxPoolSize()));
    }

    private void listen(final String name, final String host, final int port, final SSLContext tls) throws IOException {
        final var listener = ServerSocketChannel.open();
        listener.setOption(StandardSocketOptions.SO_REUSEADDR, true);
        listener.bind(new InetSocketAddress(host, port), BACKLOG);
        listeners.add(listener);
        Thread.ofPlatform().name("vtServer " + name).start(() -> accept(listener, tls));

        if (host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost")) {
            BootstrapLogger.standaloneWarn(LOGGER, "{} listener bound to localhost:{}. Remote systems will be unable to connect to this server.", name, port);
        } else {
            BootstrapLogger.standalone(LOGGER, "{} listener bound at {}:{}", name, host, port);
        }
    }

    private void accept(final ServerSocketChannel listener, final SSLContext tls) {
        while (listener.isOpen()) {
            try {
                final var channel = listener.accept();
                connection(channel, tls);
            } catch (final IOException e) {
                if (listener.isOpen()) {
                    // for instance too many open files: other connections have to close first
                    LOGGER.error("Cannot accept a connection", e);
                    pause();
                }
            }
        }
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void connection(final SocketChannel channel, final SSLContext tls) {
        try {
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            final var selector = readiness[Math.floorMod(accepted.getAndIncrement(), readiness.length)];
            final Transport transport = tls == null ? new Transport.Plain(channel, selector) : new TlsTransport(channel, selector, tls, "http/1.1");
            final var deadline = deadlines.add(transport);
            transport.deadline(deadline);
            deadline.in(settings.noRequestTimeout());
            transport.onReadable(() -> open(transport, deadline));
        } catch (final Throwable t) {
            LOGGER.debug("Cannot serve a connection", t);
            try {
                channel.close();
            } catch (final IOException e) {
                // the client is gone
            }
        }
    }

    /** The first bytes of the connection have arrived. */
    private void open(final Transport transport, final Deadline deadline) {
        final Http1Connection connection;
        try {
            if (transport instanceof TlsTransport t) {
                t.mayWait(); // other messages of the client are needed, and the keys take time
                deadline.in(settings.parseTimeout());
                t.handshake();
            }
            connection = new Http1Connection(this, transport, deadline);
        } catch (final Throwable t) {
            ended(transport, deadline, t);
            return;
        }
        serve(connection, transport, deadline);
    }

    private void serve(final Http1Connection connection, final Transport transport, final Deadline deadline) {
        final boolean open;
        try {
            open = connection.serve();
        } catch (final Throwable t) {
            ended(transport, deadline, t);
            return;
        }
        if (open) {
            transport.onReadable(() -> serve(connection, transport, deadline));
        } else {
            ended(transport, deadline, null);
        }
    }

    private void ended(final Transport transport, final Deadline deadline, final Throwable error) {
        deadlines.remove(deadline);
        transport.close();
        if (error instanceof IOException) {
            LOGGER.debug("A connection ended: {}", error.toString());
        } else if (error != null) {
            LOGGER.error("Error on a connection", error);
        }
    }

    Settings settings() {
        return settings;
    }

    /** To be called before anything that may wait, by a thread that may be serving a request. */
    void mayWait() {
        for (final var selector : readiness) {
            selector.handOver();
        }
    }

    boolean isStopping() {
        return stopping;
    }

    /** Runs the pipeline and ends the exchange, if it has not. The thread stays here as long as a stream is open. */
    void handle(final AbstractExchange exchange) throws IOException {
        inProgress.incrementAndGet();
        try {
            if (stopping) {
                exchange.status(HttpStatus.SC_SERVICE_UNAVAILABLE);
            } else if (!METHODS.contains(exchange.method())) {
                exchange.status(HttpStatus.SC_METHOD_NOT_ALLOWED);
            } else {
                root.handleRequest(exchange);
            }
        } catch (final Throwable t) {
            LOGGER.error("Error handling the request {} {}", exchange.method(), exchange.path(), t);
            if (!exchange.isResponseStarted()) {
                exchange.status(HttpStatus.SC_INTERNAL_SERVER_ERROR);
            } else if (!exchange.isComplete()) {
                // the client must not take a response cut in the middle for a whole one
                exchange.broken();
                exchange.completed();
            }
        } finally {
            try {
                if (exchange.upgrade() == null) {
                    exchange.end();
                }
            } finally {
                inProgress.decrementAndGet();
            }
        }

        if (exchange.upgrade() != null) {
            exchange.mayWait();
            try {
                exchange.upgrade().run();
            } finally {
                exchange.completed();
            }
        }
    }

    void webSocket(final HttpExchange exchange, final java.io.InputStream in, final java.io.OutputStream out, final Runnable closer, final Consumer<WebSocketConnection> onConnect) {
        final var stream = new WebSocketStream(exchange, in, out, closer, webSocketMaxMessageSize, (text, message) -> {
        });
        onConnect.accept(stream);
        stream.receive();
    }

    @Override
    public void shutdown(final long timeoutMillis) throws InterruptedException {
        stopping = true;
        final long end = System.nanoTime() + timeoutMillis * 1_000_000;
        while (inProgress.get() > 0 && System.nanoTime() < end) {
            Thread.sleep(10);
        }
    }

    @Override
    public void stop() {
        stopping = true;
        for (final var listener : listeners) {
            try {
                listener.close();
            } catch (final IOException e) {
                LOGGER.debug("Cannot close a listener", e);
            }
        }
        listeners.clear();
        deadlines.stop();
        for (final var selector : readiness) {
            selector.stop();
        }
    }

    /** @return the port of each listener, in the order they were opened */
    List<Integer> ports() {
        return listeners.stream().map(l -> l.socket().getLocalPort()).toList();
    }

    /**
     * A non-blocking service finds a small body in memory, with {@code BufferedContent}, whatever the server.
     * The others read it when they need it: a virtual thread can wait.
     */
    @Override
    public List<PipelinedHandler> serviceEntry(final boolean blocking, final Configuration configuration) {
        if (blocking) {
            return List.of(new WorkingThreadsPoolDispatcher());
        }
        final int limit = Settings.nonBlockingContentLimit(configuration);
        return List.of(new PipelinedHandler() {
            @Override
            protected String name() {
                return "NonBlockingRequestBody";
            }

            @Override
            public void handleRequest(final HttpExchange exchange) throws Exception {
                if (exchange instanceof AbstractExchange e) {
                    e.bufferBody(limit);
                }
                next(exchange);
            }
        });
    }

    @Override
    public PipelinedHandler aroundService(final PipelinedHandler service, final PipelinedHandler sender, final Configuration configuration) {
        return compressed(service, sender, configuration);
    }

    static PipelinedHandler compressed(final PipelinedHandler service, final PipelinedHandler sender, final Configuration configuration) {
        final boolean force = configuration.coreModule().forceGzipEncoding();
        if (!configuration.coreModule().responseCompression()) {
            return service;
        }
        return new PipelinedHandler() {
            @Override
            protected String name() {
                return "ResponseCompression";
            }

            @Override
            protected PipelinedHandler inner() {
                return service;
            }

            @Override
            public void handleRequest(final HttpExchange exchange) throws Exception {
                final var encoding = Encoding.negotiate(exchange.requestHeaders());
                if (force && (encoding == null || encoding == Encoding.IDENTITY)) {
                    Exchange.markInError(exchange);
                    ByteArrayProxyResponse.of(exchange).error(HttpStatus.SC_BAD_REQUEST, "Accept-Encoding header must include gzip or deflate");
                    sender.handleRequest(exchange);
                    return;
                }
                if (encoding != null && exchange instanceof AbstractExchange e) {
                    e.compress(encoding);
                }
                service.handleRequest(exchange);
                if (!exchange.isResponseComplete()) {
                    next(exchange);
                }
            }
        };
    }

    @Override
    public PipelinedHandler proxy(final ProxiedResource resource, final List<URI> targets, final PipelinedHandler onResponse, final boolean needsContent,
                                  final PipelinedHandler sender, final Configuration configuration) {
        return compressed(new Proxy(resource, targets, onResponse, needsContent), sender, configuration);
    }

    @Override
    public PipelinedHandler staticResources(final Path directory, final String welcomeFile) {
        return new StaticFiles(directory, welcomeFile);
    }

    @Override
    public InProcessDispatcher inProcessDispatcher() {
        return inProcessDispatcher;
    }

    private static SSLContext sslContext(final String keystore, final String keystorePassword, final String certificatePassword) {
        if (keystore == null || keystorePassword == null || certificatePassword == null) {
            throw new IllegalStateException("Cannot enable the HTTPS listener: the keystore is not configured. Generate a keystore and set the configuration options keystore-path, keystore-password and certificate-password. More information at https://restheart.org/docs/security/tls/");
        }
        try (var in = new FileInputStream(keystore)) {
            final var store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(in, keystorePassword.toCharArray());
            final var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, certificatePassword.toCharArray());
            final var ret = SSLContext.getInstance("TLS");
            ret.init(keys.getKeyManagers(), null, null);
            return ret;
        } catch (final GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Couldn't start RESTHeart, error with the keystore. Check the keystore-path, keystore-password and certificate-password options. Exiting..", e);
        }
    }
}
