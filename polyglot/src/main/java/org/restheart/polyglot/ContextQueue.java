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

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.restheart.configuration.Configuration;
import org.restheart.polyglot.spi.PluginModule;
import org.restheart.polyglot.spi.RhRuntime;
import org.restheart.polyglot.spi.SdkFileSystem;
import org.restheart.utils.ThreadsUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mongodb.client.MongoClient;

/**
 * Manages a pool of GraalVM Polyglot Context instances for executing JavaScript plugins.
 *
 * <p>Performance Optimizations:</p>
 * <ul>
 *   <li><b>Context Pooling:</b> a context is expensive to create, and takes one request at a time. The pool
 *       starts with one context per CPU core and grows to as many as the requests that run at the same time:
 *       a context that comes back is kept, not closed. A plugin that waits, for MongoDB or for an HTTP call,
 *       holds its context meanwhile, so its pool settles on the number of its concurrent requests. The
 *       contexts beyond the first ones are closed when they have not been used for a while, and their number
 *       can be limited: see {@link #IDLE_TIMEOUT_KEY} and {@link #MAX_CONTEXTS_KEY}</li>
 *   <li><b>Module Caching:</b> The plugin module is imported once per context and its namespace
 *       kept in the context bindings, see {@link PluginModule#namespace}</li>
 *   <li><b>Value Sharing:</b> Contexts are created with {@code allowValueSharing(true)} to enable
 *       efficient value passing between Java and JavaScript without expensive marshalling. This is
 *       safe because plugin code is immutable and contexts don't share mutable state.</li>
 *   <li><b>Virtual Thread Friendly:</b> with no limit a request never waits for a context; with a limit it
 *       waits for one to come back, which on a virtual thread holds no system thread</li>
 * </ul>
 *
 * <p>Every context gets the SDK: the {@link RhRuntime} of the plugin as the global
 * {@code __restheart}, and the {@link SdkFileSystem} that serves {@code restheart:sdk}. The
 * globals of the plugins written before the SDK, {@code LOGGER}, {@code mclient} and
 * {@code pluginArgs}, stay as deprecated aliases.</p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class ContextQueue {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContextQueue.class);

    /** The section of the configuration with the two options of the pool: the name of the plugin that deploys the plugins. */
    public static final String CONFIGURATION_SECTION = "polyglotDeployer";
    /** After how many seconds without use a context beyond the first ones is closed; not positive for never. */
    public static final String IDLE_TIMEOUT_KEY = "contexts-idle-timeout";
    /** The most contexts a plugin may have, the ones in use included; not positive for no limit. */
    public static final String MAX_CONTEXTS_KEY = "max-contexts";
    private static final int DEFAULT_IDLE_TIMEOUT = 300;
    private static final long SWEEP_EVERY_MILLIS = 10_000;

    /** A context of the pool, with the time it came back: the same object goes in and out, none is made at each request. */
    private static final class Pooled {
        final Context context;
        volatile long idleSince;

        Pooled(final Context context) {
            this.context = context;
        }
    }

    /** the queues with contexts that may have to be closed for inactivity */
    private static final Set<ContextQueue> QUEUES = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean SWEEPING = new AtomicBoolean();

    /** the contexts that are always kept, created at the start */
    private final int POOL_SIZE = 1 * Runtime.getRuntime().availableProcessors();
    // the last one that came back is the first one taken: those that are not needed stay at the end, and grow old
    private final ConcurrentLinkedDeque<Pooled> pool = new ConcurrentLinkedDeque<>();
    private final AtomicInteger idle = new AtomicInteger();
    private final long idleTimeoutMillis;
    /** one permit for each context the plugin may have; null with no limit */
    private final Semaphore permits;
    private volatile boolean closed;

    // Context creation parameters - stored for on-demand creation
    private final Engine engine;
    private final RhRuntime runtime;
    private final String name;
    private final Configuration conf;
    private final Logger logger;
    private final Optional<MongoClient> mclient;
    private final Map<String, String> OPTS;

    /**
     * A queue for a plugin that has no SDK runtime: the legacy globals only.
     *
     * @param modulesReplacements ignored, the option was removed in GraalVM 25.1
     */
    public ContextQueue(Engine engine, String name, Configuration conf, Logger logger, Optional<MongoClient> mclient, String modulesReplacements, Map<String, String> OPTS) {
        this(engine, null, name, conf, logger, mclient, OPTS);
    }

    /**
     * @param engine the shared engine
     * @param runtime the SDK runtime of the plugin, null for the legacy globals only
     * @param name the plugin name
     * @param conf the configuration, for {@code pluginArgs}
     * @param logger the {@code LOGGER} global
     * @param mclient the {@code mclient} global
     * @param OPTS the context options
     */
    public ContextQueue(Engine engine, RhRuntime runtime, String name, Configuration conf, Logger logger, Optional<MongoClient> mclient, Map<String, String> OPTS) {
        this(engine, runtime, name, conf, logger, mclient, OPTS, number(pooling(conf).get(IDLE_TIMEOUT_KEY), DEFAULT_IDLE_TIMEOUT), number(pooling(conf).get(MAX_CONTEXTS_KEY), -1));
    }

    private static Map<String, Object> pooling(final Configuration conf) {
        return conf == null ? Map.of() : conf.getOrDefault(CONFIGURATION_SECTION, Map.of());
    }

    /**
     * @param idleTimeoutSeconds after how long without use a context beyond the first ones is closed; not positive for never
     * @param maxContexts the most contexts of the plugin; not positive for no limit
     */
    ContextQueue(Engine engine, RhRuntime runtime, String name, Configuration conf, Logger logger, Optional<MongoClient> mclient, Map<String, String> OPTS, int idleTimeoutSeconds, int maxContexts) {
        this.engine = engine;
        this.runtime = runtime;
        this.name = name;
        this.conf = conf;
        this.logger = logger;
        this.mclient = mclient;
        this.OPTS = OPTS;
        this.idleTimeoutMillis = 1000L * idleTimeoutSeconds;
        this.permits = maxContexts > 0 ? new Semaphore(maxContexts) : null;

        // Pre-populate the pool: each Context is created, entered, bound, left and offered.
        // Truffle operations need the plugins classloader, see PolyglotThreadUtils.
        try {
            PolyglotThreadUtils.run(() -> {
                populatePool();
                return null;
            });
        } catch (Exception e) {
            throw new IllegalStateException("Error pre-populating polyglot context pool", e);
        }
    }

    private static int number(final Object value, final int otherwise) {
        return value instanceof Number n ? n.intValue() : otherwise;
    }

    private void populatePool() {
        for (var c = 0;c < POOL_SIZE;c++) {
            pool.addFirst(new Pooled(newContext()));
            idle.incrementAndGet();
        }
        if (idleTimeoutMillis > 0) {
            QUEUES.add(this);
            if (SWEEPING.compareAndSet(false, true)) {
                ThreadsUtils.virtualThreadsExecutor().execute(ContextQueue::sweep);
            }
        }
    }

    /** One thread for the queues of every plugin: closes the contexts that nobody has used for the time given. */
    private static void sweep() {
        try {
            while (true) {
                Thread.sleep(SWEEP_EVERY_MILLIS);
                final long now = System.currentTimeMillis();
                for (final var queue : QUEUES) {
                    queue.closeIdle(now);
                }
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Closes the contexts beyond the first ones that came back before {@code now} minus the idle timeout. */
    void closeIdle(final long now) {
        while (idle.get() > POOL_SIZE) {
            final var oldest = pool.peekLast();
            if (oldest == null || now - oldest.idleSince < idleTimeoutMillis || !pool.removeLastOccurrence(oldest)) {
                return; // the oldest one is not old, or a request took it meanwhile
            }
            idle.decrementAndGet();
            closeContext(oldest.context);
            LOGGER.trace("Closed a context of {} not used for {} ms", name, now - oldest.idleSince);
        }
    }

    /** @return how many contexts wait for a request */
    int idle() {
        return idle.get();
    }

    private static void closeContext(final Context ctx) {
        try {
            PolyglotThreadUtils.run(() -> {
                ctx.close(true);
                return null;
            });
        } catch (Exception e) {
            LOGGER.warn("Error closing context", e);
        }
    }

    /**
     * Takes a context from the pool, or creates one if the pool is empty. With a limit on the contexts of the
     * plugin, waits for one to come back when they are all in use.
     *
     * @return a context ready for use
     */
    private Pooled acquire() throws InterruptedException {
        if (permits != null) {
            permits.acquire();
        }
        final var pooled = pool.pollFirst();
        if (pooled != null) {
            idle.decrementAndGet();
            return pooled;
        }
        LOGGER.trace("Pool of {} empty, creating a context", name);
        try {
            return new Pooled(newContext());
        } catch (RuntimeException | Error e) {
            if (permits != null) {
                permits.release();
            }
            throw e;
        }
    }

    /**
     * Gives a context back to the pool, which keeps it: creating one costs far more than a request, and closing
     * the ones beyond a fixed size made a plugin that waits create a context at each request. Those that are no
     * longer needed are closed later, see {@link #closeIdle(long)}.
     *
     * @param pooled the context to give back
     */
    private void release(final Pooled pooled) {
        if (closed) {
            closeContext(pooled.context); // the plugin was undeployed while the request ran
        } else {
            pooled.idleSince = System.currentTimeMillis();
            pool.addFirst(pooled);
            idle.incrementAndGet();
            if (closed && pool.remove(pooled)) {
                idle.decrementAndGet();
                closeContext(pooled.context);
            }
        }
        if (permits != null) {
            permits.release();
        }
    }

    /**
     * Closes every pooled context, when the plugin is undeployed. A context in use is closed when its request
     * gives it back.
     */
    public void close() {
        closed = true;
        QUEUES.remove(this);
        Pooled pooled;
        while ((pooled = pool.pollFirst()) != null) {
            idle.decrementAndGet();
            closeContext(pooled.context);
        }
    }

    /**
     * Executes a task with a context following GraalVM's enter/leave pattern.
     * Gets context from pool (or creates on-demand), enters it, executes task, leaves and returns to pool.
     * This pattern ensures proper context lifecycle management as recommended by GraalVM documentation.
     *
     * @param task the task to execute with the context
     * @param <T> the return type
     * @return the result of the task
     * @throws Exception if the task throws an exception
     */
    public <T> T executeWithContext(ContextTask<T> task) throws Exception {
        // On the calling thread, the request's virtual thread included: only the classloader is
        // set around the Truffle operations, see PolyglotThreadUtils.
        return PolyglotThreadUtils.run(() -> {
            final var pooled = acquire();
            final var ctx = pooled.context;
            try {
                ctx.enter();
                try {
                    return task.run(ctx);
                } finally {
                    ctx.leave();
                }
            } finally {
                release(pooled);
            }
        });
    }

    /**
     * Executes a task with a context (void return variant).
     *
     * @param task the task to execute with the context
     * @throws Exception if the task throws an exception
     */
    public void executeWithContext(VoidContextTask task) throws Exception {
        PolyglotThreadUtils.run(() -> {
            final var pooled = acquire();
            final var ctx = pooled.context;
            try {
                ctx.enter();
                try {
                    task.run(ctx);
                } finally {
                    ctx.leave();
                }
            } finally {
                release(pooled);
            }
            return null;
        });
    }

    /**
     * Functional interface for tasks that take a context and return a value.
     */
    @FunctionalInterface
    public interface ContextTask<T> {
        T run(Context ctx) throws Exception;
    }

    /**
     * Functional interface for tasks that take a context and return void.
     */
    @FunctionalInterface
    public interface VoidContextTask {
        void run(Context ctx) throws Exception;
    }

    /**
     * The namespace of the plugin module in a context, imported once per context.
     *
     * @param ctx an entered context
     * @param moduleSource the source of {@link PluginModule#source}
     * @return the namespace
     */
    public static Value cacheModule(Context ctx, Source moduleSource) {
        return PluginModule.namespace(ctx, moduleSource);
    }

    private Context newContext() {
        return newContext(engine, runtime, name, conf, logger, mclient, OPTS);
    }

    /**
     * A context with the legacy globals only, no SDK.
     *
     * @param modulesReplacements ignored, the option was removed in GraalVM 25.1
     */
    public static Context newContext(Engine engine, String name, Configuration conf, Logger logger, Optional<MongoClient> mclient, String modulesReplacements, Map<String, String> OPTS) {
        return newContext(engine, null, name, conf, logger, mclient, OPTS);
    }

    /**
     * A new context with the default bindings ({@code LOGGER}, {@code mclient},
     * {@code pluginArgs}, {@code __restheart}) in place, left, ready to be entered by its user.
     *
     * <p>The bindings are added here, whoever asks for the context: the pool at start-up and
     * {@link #acquire()} when the pool is empty under load. A context created on demand without
     * them answered {@code ReferenceError: LOGGER is not defined} to the requests beyond the
     * pool size, and, once released, kept doing so from the pool.</p>
     *
     * @param engine the shared engine
     * @param runtime the SDK runtime of the plugin, null for the legacy globals only
     * @param name the plugin name
     * @param conf the configuration, for {@code pluginArgs}
     * @param logger the {@code LOGGER} global
     * @param mclient the {@code mclient} global
     * @param OPTS the context options
     * @return the context
     */
    public static Context newContext(Engine engine, RhRuntime runtime, String name, Configuration conf, Logger logger, Optional<MongoClient> mclient, Map<String, String> OPTS) {
        var io = runtime == null
                ? IOAccess.ALL
                : IOAccess.newBuilder()
                .fileSystem(new SdkFileSystem(runtime.pluginRoot(), runtime.sdkModuleSource()))
                .allowHostSocketAccess(true)
                .build();

        var ctx = Context.newBuilder().engine(engine)
                .allowAllAccess(true)
                .allowHostAccess(HostAccess.ALL)
                .allowHostClassLookup(className -> true)
                .allowIO(io)
                .allowExperimentalOptions(true)
                .allowValueSharing(true)  // Enable value sharing to reduce marshalling overhead
                .options(OPTS == null ? Map.of() : OPTS)
                .build();

        // the bindings need an entered context
        ctx.enter();
        try {
            addBindings(ctx, name, conf, logger, mclient);
            if (runtime != null) {
                ctx.getBindings("js").putMember(RhRuntime.GLOBAL, runtime);
            }
        } finally {
            ctx.leave();
        }

        return ctx;
    }

    /**
     * Adds the legacy bindings (LOGGER, mclient, pluginArgs) to an already-entered
     * context. Must only be called between ctx.enter() and ctx.leave().
     *
     * @deprecated the SDK replaces them: {@code logger}, {@code mongo} and {@code config}
     *             imported from {@code restheart:sdk}
     */
    @Deprecated
    public static void addBindings(Context ctx,
                                   String pluginName,
                                   Configuration conf,
                                   Logger logger,
                                   Optional<MongoClient> mclient) {
        ctx.getBindings("js").putMember("LOGGER", logger);

        if (mclient != null && mclient.isPresent()) {
            ctx.getBindings("js").putMember("mclient", mclient.get());
        }

        var args = conf != null
                ? conf.getOrDefault(pluginName, new HashMap<>())
                : new HashMap<String, Object>();

        ctx.getBindings("js").putMember("pluginArgs", args);
    }
}
