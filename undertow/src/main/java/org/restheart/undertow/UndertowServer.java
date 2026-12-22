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
package org.restheart.undertow;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.restheart.buffers.ThreadAwareByteBufferPool;
import org.restheart.configuration.Configuration;
import org.restheart.configuration.Utils;
import org.restheart.exchange.Exchange;
import org.restheart.exchange.ExchangeKeys;
import org.restheart.utils.InProcessDispatcher;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.utils.BootstrapLogger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.restheart.utils.ThreadsUtils;
import org.xnio.OptionMap;
import org.xnio.Options;
import org.xnio.Xnio;
import org.xnio.XnioWorker;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.connector.ByteBufferPool;
import io.undertow.server.handlers.AllowedMethodsHandler;
import io.undertow.server.handlers.GracefulShutdownHandler;
import io.undertow.server.handlers.HttpContinueAcceptingHandler;
import io.undertow.util.HttpString;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.http.HttpServer;

/**
 * The HTTP server of RESTHeart on Undertow: the listeners, the XNIO worker whose tasks run on
 * virtual threads, the buffer pool, the connection options, and the Undertow handlers around the
 * pipeline of RESTHeart (graceful shutdown, allowed methods, error, 100-continue).
 *
 * <p>Moved out of the Bootstrapper as the first step of the server as a plugin (#868).</p>
 */
@RegisterPlugin(name = "undertowServer",
        description = "the HTTP server of RESTHeart on Undertow",
        enabledByDefault = true)
public final class UndertowServer implements HttpServer {
    private static final Logger LOGGER = LoggerFactory.getLogger(UndertowServer.class);

    private Configuration configuration;
    private GracefulShutdownHandler handlers;
    private Undertow undertow;
    private XnioWorker worker;
    private ByteBufferPool bufferPool;
    private OptionMap options = OptionMap.EMPTY;
    // it asks for the worker and the handlers at the first dispatch, when the server is up
    private final InProcessDispatcher inProcessDispatcher = new UndertowInProcessDispatcher(() -> worker, () -> bufferPool, () -> options, () -> handlers);


    @Override
    public void start(final PipelinedHandler root, final Configuration configuration) {
        this.configuration = configuration;
        final var builder = Undertow.builder();

        // set the byte buffer pool
        // since the undertow default byte buffer is not good for virtual threads
        bufferPool = new ThreadAwareByteBufferPool(
                configuration.coreModule().directBuffers(),
                configuration.coreModule().bufferSize(),
                configuration.coreModule().buffersPooling());
        builder.setByteBufferPool(bufferPool);

        final var httpsListener = configuration.httpsListener();
        if (httpsListener.enabled()) {
            builder.addHttpsListener(httpsListener.port(), httpsListener.host(), initSSLContext());
            if (httpsListener.host().equals("127.0.0.1") || httpsListener.host().equalsIgnoreCase("localhost")) {
                BootstrapLogger.standaloneWarn(LOGGER,
                        "HTTPS listener bound to localhost:{}. Remote systems will be unable to connect to this server.",
                        httpsListener.port());
            } else {
                BootstrapLogger.standalone(LOGGER, "HTTPS listener bound at {}:{}", httpsListener.host(),
                        httpsListener.port());
            }
        }

        final var httpListener = configuration.httpListener();
        if (httpListener.enabled()) {
            builder.addHttpListener(httpListener.port(), httpListener.host());

            if (httpListener.host().equals("127.0.0.1") || httpListener.host().equalsIgnoreCase("localhost")) {
                BootstrapLogger.standaloneWarn(LOGGER,
                        "HTTP listener bound to localhost:{}. Remote systems will be unable to connect to this server.",
                        httpListener.port());
            } else {
                BootstrapLogger.standalone(LOGGER, "HTTP listener bound at {}:{}", httpListener.host(),
                        httpListener.port());
            }
        }

        final var ajpListener = configuration.ajpListener();
        if (ajpListener.enabled()) {
            builder.addAjpListener(ajpListener.port(), ajpListener.host());

            if (ajpListener.host().equals("127.0.0.1") || ajpListener.host().equalsIgnoreCase("localhost")) {
                BootstrapLogger.standaloneWarn(LOGGER,
                        "AJP listener bound to localhost:{}. Remote systems will be unable to connect to this server.",
                        ajpListener.port());
            } else {
                BootstrapLogger.standalone(LOGGER, "AJP listener bound at {}:{}", ajpListener.host(),
                        ajpListener.port());
            }
        }

        handlers = basePipeline(root);

        // update buffer size
        Exchange.updateBufferSize(configuration.coreModule().bufferSize());

        // io threads
        // use value in configuration, or auto detect values if io-threads <= 0
        final var autoConfigIoThreads = configuration.coreModule().ioThreads() <= 0;
        final var ioThreads = autoConfigIoThreads
                ? Runtime.getRuntime().availableProcessors()
                : configuration.coreModule().ioThreads();

        // virtual threads carriers
        // use value in configuration, or auto detect values if virtual-threads-carriers <= 0
        final var autoConfigWorkersSchedulerParallelism = configuration.coreModule().workersSchedulerParallelism() <= 0;
        final var workersSchedulerParallelism = autoConfigWorkersSchedulerParallelism
                ? Math.round(Runtime.getRuntime().availableProcessors() * 1.5)
                : configuration.coreModule().workersSchedulerParallelism();

        // apply workersSchedulerParallelism and workersSchedulerMaxPoolSize
        System.setProperty("jdk.virtualThreadScheduler.parallelism", String.valueOf(workersSchedulerParallelism));
        System.setProperty("jdk.virtualThreadScheduler.maxPoolSize",
                String.valueOf(configuration.coreModule().workersSchedulerMaxPoolSize()));

        BootstrapLogger.standalone(LOGGER,
                "Available processors: {}, IO threads{}: {}, worker scheduler parallelism{}: {}, worker scheduler max pool size: {}",
                Runtime.getRuntime().availableProcessors(), autoConfigIoThreads
                        ? " (auto detected)"
                        : "",
                ioThreads,
                autoConfigWorkersSchedulerParallelism
                        ? " (auto detected)"
                        : "",
                workersSchedulerParallelism,
                configuration.coreModule().workersSchedulerMaxPoolSize());

        // Starting v8, RESTHeart runs blocking requests on virtual threads and Undertow has no worker
        // threads. Undertow still submits tasks to its XNIO worker: the dispatch after 100 Continue
        // (HttpContinueAcceptingHandler) and the deletion of multipart temporary files. A worker whose
        // tasks run on virtual threads runs them (#795, #796), with the options Undertow uses for its own.
        try {
            worker = Xnio.getInstance(Undertow.class.getClassLoader()).createWorkerBuilder()
                    .populateFromOptions(OptionMap.builder()
                            .set(Options.WORKER_IO_THREADS, ioThreads)
                            .set(Options.CONNECTION_HIGH_WATER, 1000000)
                            .set(Options.CONNECTION_LOW_WATER, 1000000)
                            .set(Options.TCP_NODELAY, true)
                            .set(Options.CORK, true)
                            .getMap())
                    .setExternalExecutorService(ThreadsUtils.virtualThreadsExecutor())
                    .build();
        } catch (IllegalArgumentException iae) {
            throw new IllegalStateException("Cannot create the XNIO worker", iae);
        }

        builder
                .setWorker(worker)
                .setDirectBuffers(configuration.coreModule().directBuffers())
                .setBufferSize(configuration.coreModule().bufferSize())
                .setHandler(handlers);

        // starting from undertow 1.4.23 URL checks become much stricter
        // (undertow commit 09d40a13089dbff37f8c76d20a41bf0d0e600d9d)
        // allow unescaped chars in URL (otherwise not allowed by default);
        // the connection-options, applied after, can still set it
        builder.setServerOption(UndertowOptions.ALLOW_UNESCAPED_CHARACTERS_IN_URL,
                configuration.coreModule().allowUnescapedCharsInUrl());

        Utils.setConnectionOptions(builder, configuration);

        // the in-process dispatcher opens its own server connections, with the same options:
        // an in-process request has the limits of a request from the network, MAX_ENTITY_SIZE included
        options = OptionMap.builder()
                .set(UndertowOptions.ALLOW_UNESCAPED_CHARACTERS_IN_URL, configuration.coreModule().allowUnescapedCharsInUrl())
                .addAll(Utils.connectionOptions(configuration))
                .getMap();

        undertow = builder.build();
        undertow.start();
    }

    @Override
    public void shutdown(final long timeoutMillis) throws InterruptedException {
        if (handlers != null) {
            handlers.shutdown();
            handlers.awaitShutdown(timeoutMillis);
        }
    }

    @Override
    public void stop() {
        if (undertow != null) {
            undertow.stop();
        }

        // Undertow does not shut down a worker it did not create
        if (worker != null) {
            worker.shutdown();
        }
    }

    @Override
    public java.util.List<PipelinedHandler> serviceEntry(final boolean blocking, final Configuration configuration) {
        final var coreModule = configuration.coreModule();
        final var ret = new java.util.ArrayList<PipelinedHandler>();
        if (blocking) {
            // small bodies with a Content-Length are read on the IO thread, without blocking, before
            // the dispatch, so the virtual thread never waits for the client (#800)
            var buffer = org.restheart.handlers.RequestContentBuffer.forBlockingService(coreModule.blockingContentPrebufferLimit());
            if (buffer != null) {
                ret.add(buffer);
            }
            ret.add(new org.restheart.handlers.WorkingThreadsPoolDispatcher());
        } else {
            // non-blocking services run on the IO thread: the body is read for them without blocking (#799)
            ret.add(org.restheart.handlers.RequestContentBuffer.forNonBlockingService(coreModule.nonBlockingContentLimit()));
        }
        return ret;
    }

    @Override
    public PipelinedHandler aroundService(final PipelinedHandler service, final PipelinedHandler sender, final Configuration configuration) {
        return org.restheart.handlers.PipelinedWrappingHandler.wrap(new org.restheart.handlers.ConfigurableEncodingHandler(PipelinedHandler.undertow(service), configuration, sender));
    }

    @Override
    public PipelinedHandler proxy(final org.restheart.configuration.ProxiedResource resource, final java.util.List<java.net.URI> targets,
                                  final PipelinedHandler onResponse, final boolean needsContent, final PipelinedHandler sender,
                                  final Configuration configuration) throws java.security.GeneralSecurityException {
        return new UndertowProxy(resource, targets, onResponse, needsContent, sender, configuration);
    }

    @Override
    public PipelinedHandler staticResources(final java.nio.file.Path directory, final String welcomeFile) {
        return org.restheart.handlers.PipelinedWrappingHandler.wrap(
                io.undertow.Handlers.resource(new io.undertow.server.handlers.resource.FileResourceManager(directory.toFile(), 3))
                        .addWelcomeFiles(welcomeFile)
                        .setDirectoryListingEnabled(false));
    }

    @Override
    public InProcessDispatcher inProcessDispatcher() {
        return inProcessDispatcher;
    }

    private SSLContext initSSLContext() {
        try {
            final var sslContext = SSLContext.getInstance("TLSv1.2");

            final var kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            final var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());

            final var ks = KeyStore.getInstance(KeyStore.getDefaultType());

            final var httpsListener = configuration.httpsListener();
            if (httpsListener.keystorePath() != null && httpsListener.keystorePwd() != null
                    && httpsListener.certificatePwd() != null) {
                try (var fis = new FileInputStream(new File(httpsListener.keystorePath()))) {
                    ks.load(fis, httpsListener.keystorePwd().toCharArray());
                    kmf.init(ks, httpsListener.certificatePwd().toCharArray());
                }
            } else {
                throw new IllegalStateException("Cannot enable the HTTPS listener: the keystore is not configured. Generate a keystore and set the configuration options keystore-path, keystore-password and certificate-password. More information at https://restheart.org/docs/security/tls/");
            }

            tmf.init(ks);

            sslContext.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);

            return sslContext;
        } catch (KeyManagementException | NoSuchAlgorithmException | KeyStoreException | CertificateException
                | UnrecoverableKeyException ex) {
            throw new IllegalStateException("Couldn't start RESTHeart, error with specified keystore. Check the keystore-path, keystore-password and certificate-password options. Exiting..", ex);
        } catch (final FileNotFoundException ex) {
            throw new IllegalStateException("Couldn't start RESTHeart, keystore file not found. Check the keystore-path, keystore-password and certificate-password options. Exiting..", ex);
        } catch (final IOException ex) {
            throw new IllegalStateException("Couldn't start RESTHeart, error reading the keystore file. Check the keystore-path, keystore-password and certificate-password options. Exiting..", ex);
        }
    }

    private static GracefulShutdownHandler basePipeline(final PipelinedHandler root) {
        return new GracefulShutdownHandler(
                new AllowedMethodsHandler(
                        // RESTHeart's ErrorHandler is around the root already: the server only adds Undertow's handlers
                        new HttpContinueAcceptingHandler(PipelinedHandler.undertow(root)),
                        // allowed methods
                        HttpString.tryFromString(ExchangeKeys.METHOD.GET.name()),
                        HttpString.tryFromString(ExchangeKeys.METHOD.HEAD.name()),
                        HttpString.tryFromString(ExchangeKeys.METHOD.POST.name()),
                        HttpString.tryFromString(ExchangeKeys.METHOD.PUT.name()),
                        HttpString.tryFromString(ExchangeKeys.METHOD.DELETE.name()),
                        HttpString.tryFromString(ExchangeKeys.METHOD.PATCH.name()),
                        HttpString.tryFromString(ExchangeKeys.METHOD.OPTIONS.name())));
    }
}
