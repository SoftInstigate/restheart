/*-
 * ========================LICENSE_START=================================
 * restheart-polyglot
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
package org.restheart.polyglot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import org.graalvm.polyglot.Engine;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mongodb.client.MongoClient;

/**
 * The polyglot Context lifecycle on the calling thread, virtual threads included:
 *
 * <ul>
 *   <li>a Context is created, entered and evaluated on the thread that asks for it;</li>
 *   <li>bindings ({@code LOGGER}, {@code mclient}, {@code pluginArgs}) are accessible inside an
 *       entered context;</li>
 *   <li>a Context pooled by {@link ContextQueue} serves {@code executeWithContext()} called from
 *       a virtual thread, on that very thread;</li>
 *   <li>many concurrent virtual threads share one {@link ContextQueue} without corruption.</li>
 * </ul>
 */
class ContextLifecycleTest {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContextLifecycleTest.class);

    private static Engine engine;

    @BeforeAll
    static void createEngine() {
        engine = Engine.create();
    }

    @AfterAll
    static void closeEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void newContextReturnsBareContext() {
        var ctx = ContextQueue.newContext(engine, "test", null, LOGGER,
                Optional.<MongoClient>empty(), null, Map.of());
        assertNotNull(ctx);
        ctx.enter();
        try {
            var result = ctx.eval("js", "1+1").asInt();
            assertEquals(2, result);
        } finally {
            ctx.leave();
            ctx.close();
        }
    }

    @Test
    void addBindingsMakesValuesAccessibleFromJS() {
        var ctx = ContextQueue.newContext(engine, "test", null, LOGGER,
                Optional.<MongoClient>empty(), null, Map.of());
        ctx.enter();
        try {
            ContextQueue.addBindings(ctx, "test", null, LOGGER,
                    Optional.<MongoClient>empty());

            var hasLogger = ctx.eval("js", "typeof LOGGER !== 'undefined'").asBoolean();
            assertTrue(hasLogger, "LOGGER binding should be accessible");

            var hasArgs = ctx.eval("js", "typeof pluginArgs !== 'undefined'").asBoolean();
            assertTrue(hasArgs, "pluginArgs binding should be accessible");
        } finally {
            ctx.leave();
            ctx.close();
        }
    }

    @Test
    void pooledContextWorksFromVirtualThread() throws Exception {
        var cq = new ContextQueue(engine, "test-pool", null, LOGGER,
                Optional.<MongoClient>empty(), null, Map.of());

        var result = new AtomicReference<Object>();
        var failure = new AtomicReference<Throwable>();

        var vt = Thread.ofVirtual().unstarted(() -> {
            try {
                result.set(cq.executeWithContext((ContextQueue.ContextTask<Integer>) ctx ->
                        ctx.eval("js", "21*2").asInt()));
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        vt.start();
        vt.join();

        assertNull(failure.get(), () -> "virtual thread failed: " + failure.get());
        assertEquals(42, result.get());
    }

    @Test
    void concurrentVirtualThreadsUseSameContextQueue() throws Exception {
        var cq = new ContextQueue(engine, "test-concurrent", null, LOGGER,
                Optional.<MongoClient>empty(), null, Map.of());

        var failures = new AtomicReference<String>();

        var threads = IntStream.range(0, 20)
                .mapToObj(i -> Thread.ofVirtual().unstarted(() -> {
                    try {
                        var expected = i * i;
                        var actual = cq.executeWithContext((ContextQueue.ContextTask<Integer>) ctx ->
                                ctx.eval("js", i + "*" + i).asInt());
                        if (actual != expected) {
                            failures.compareAndSet(null,
                                    "expected " + expected + " but got " + actual);
                        }
                    } catch (Throwable t) {
                        failures.compareAndSet(null,
                                "thread " + i + " failed: " + t.getMessage());
                    }
                }))
                .toList();

        for (var t : threads) t.start();
        for (var t : threads) t.join();

        assertNull(failures.get(), failures::get);
    }

    @Test
    void executeWithContextRunsTheTaskOnTheCallingVirtualThread() throws Exception {
        var cq = new ContextQueue(engine, "test-thread", null, LOGGER,
                Optional.<MongoClient>empty(), null, Map.of());

        var seen = new AtomicReference<Thread>();
        var failure = new AtomicReference<Throwable>();

        var vt = Thread.ofVirtual().unstarted(() -> {
            try {
                cq.executeWithContext((ContextQueue.VoidContextTask) ctx -> seen.set(Thread.currentThread()));
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        vt.start();
        vt.join();

        assertNull(failure.get(), () -> "virtual thread failed: " + failure.get());
        assertSame(vt, seen.get());
    }

    @Test
    void aContextCreatedOnDemandUnderLoadHasTheBindings() throws Exception {
        // more concurrent users than the pool holds (one context per processor), each keeping
        // its context long enough for the others to find the pool empty
        var cq = new ContextQueue(engine, "test-load", null, LOGGER,
                Optional.<MongoClient>empty(), null, Map.of());
        var users = Runtime.getRuntime().availableProcessors() + 4;
        var gate = new CountDownLatch(users);

        var failures = new AtomicReference<String>();

        var threads = IntStream.range(0, users)
                .mapToObj(i -> Thread.ofVirtual().unstarted(() -> {
                    try {
                        var hasLogger = cq.executeWithContext((ContextQueue.ContextTask<Boolean>) ctx -> {
                            gate.countDown();
                            gate.await(10, TimeUnit.SECONDS);
                            return ctx.eval("js", "typeof LOGGER !== 'undefined' && typeof pluginArgs !== 'undefined'").asBoolean();
                        });
                        if (!hasLogger) {
                            failures.compareAndSet(null, "user " + i + " got a context without the bindings");
                        }
                    } catch (Throwable t) {
                        failures.compareAndSet(null, "user " + i + " failed: " + t.getMessage());
                    }
                }))
                .toList();

        for (var t : threads) t.start();
        for (var t : threads) t.join();

        assertNull(failures.get(), failures::get);

        // and the pool, once the burst is over, serves a context with the bindings too
        var afterwards = cq.executeWithContext((ContextQueue.ContextTask<Boolean>) ctx ->
                ctx.eval("js", "typeof LOGGER !== 'undefined'").asBoolean());
        assertTrue(afterwards);
    }

    @Test
    void engineCreatedByRunWorksForContextOps() throws Exception {
        var pltEngine = PolyglotThreadUtils.run(Engine::create);
        assertNotNull(pltEngine);

        try {
            var ctx = ContextQueue.newContext(pltEngine, "test", null, LOGGER,
                    Optional.<MongoClient>empty(), null, Map.of());
            ctx.enter();
            try {
                var result = ctx.eval("js", "'hello' + ' world'").asString();
                assertEquals("hello world", result);
            } finally {
                ctx.leave();
                ctx.close();
            }
        } finally {
            pltEngine.close();
        }
    }

    /** Runs as many tasks at once as {@code users}, each one holding its context until all have one. */
    private static java.util.Set<org.graalvm.polyglot.Context> together(ContextQueue cq, int users) throws Exception {
        var gate = new CountDownLatch(users);
        var used = java.util.concurrent.ConcurrentHashMap.<org.graalvm.polyglot.Context>newKeySet();
        var failure = new AtomicReference<Throwable>();
        var threads = IntStream.range(0, users).mapToObj(i -> Thread.ofVirtual().unstarted(() -> {
            try {
                cq.executeWithContext((ContextQueue.VoidContextTask) ctx -> {
                    used.add(ctx);
                    gate.countDown();
                    gate.await(10, TimeUnit.SECONDS);
                });
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        })).toList();
        for (var t : threads) t.start();
        for (var t : threads) t.join();
        assertNull(failure.get(), () -> "a task failed: " + failure.get());
        return used;
    }

    /**
     * A plugin that waits holds its context, so the requests that arrive meanwhile need one each. Those contexts
     * are kept: closed at the end of the request, as they were, each request of a busy plugin created one.
     */
    @Test
    void theContextsCreatedUnderLoadAreKept_andServeTheNextRequests() throws Exception {
        var cq = new ContextQueue(engine, null, "test-kept", null, LOGGER, Optional.<MongoClient>empty(), Map.of(), 300, -1);
        var users = Runtime.getRuntime().availableProcessors() + 6;
        try {
            var first = together(cq, users);
            assertEquals(users, first.size(), "a context for each task that runs at the same time");
            assertEquals(users, cq.idle(), "all of them are back in the pool");

            var second = together(cq, users);
            assertEquals(first, second, "the same contexts, none created");
            assertEquals(users, cq.idle());
        } finally {
            cq.close();
        }
        assertEquals(0, cq.idle());
    }

    @Test
    void theContextsNotUsedForAWhileAreClosed_butNotTheFirstOnes() throws Exception {
        var cq = new ContextQueue(engine, null, "test-idle", null, LOGGER, Optional.<MongoClient>empty(), Map.of(), 300, -1);
        var kept = Runtime.getRuntime().availableProcessors();
        try {
            together(cq, kept + 6);
            assertEquals(kept + 6, cq.idle());

            cq.closeIdle(System.currentTimeMillis() + 299_000);
            assertEquals(kept + 6, cq.idle(), "not old enough yet");

            cq.closeIdle(System.currentTimeMillis() + 301_000);
            assertEquals(kept, cq.idle(), "the ones of the start stay, whatever their age");

            // the pool still works, and grows again when needed
            assertEquals(kept + 2, together(cq, kept + 2).size());
        } finally {
            cq.close();
        }
    }

    /** With a limit, the tasks beyond it wait for a context to come back: the plugin never has more. */
    @Test
    void withALimitThePluginNeverHasMoreContexts_andTheOtherRequestsWait() throws Exception {
        var limit = 2;
        var cq = new ContextQueue(engine, null, "test-limit", null, LOGGER, Optional.<MongoClient>empty(), Map.of(), 300, limit);
        var running = new java.util.concurrent.atomic.AtomicInteger();
        var most = new java.util.concurrent.atomic.AtomicInteger();
        var used = java.util.concurrent.ConcurrentHashMap.<org.graalvm.polyglot.Context>newKeySet();
        var failure = new AtomicReference<Throwable>();
        try {
            var threads = IntStream.range(0, 12).mapToObj(i -> Thread.ofVirtual().unstarted(() -> {
                try {
                    cq.executeWithContext((ContextQueue.VoidContextTask) ctx -> {
                        used.add(ctx);
                        most.accumulateAndGet(running.incrementAndGet(), Math::max);
                        Thread.sleep(20);
                        running.decrementAndGet();
                    });
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            })).toList();
            for (var t : threads) t.start();
            for (var t : threads) t.join();

            assertNull(failure.get(), () -> "a task failed: " + failure.get());
            assertTrue(most.get() <= limit, "at most " + limit + " at once, they were " + most.get());
            assertTrue(used.size() <= limit, "at most " + limit + " contexts, they were " + used.size());
        } finally {
            cq.close();
        }
    }

    @Test
    void aContextGivenBackAfterThePluginIsUndeployedIsClosed() throws Exception {
        var cq = new ContextQueue(engine, null, "test-closed", null, LOGGER, Optional.<MongoClient>empty(), Map.of(), 300, -1);
        var held = new AtomicReference<org.graalvm.polyglot.Context>();
        cq.executeWithContext((ContextQueue.VoidContextTask) ctx -> {
            held.set(ctx);
            cq.close(); // the plugin is undeployed while its request runs
        });
        assertEquals(0, cq.idle(), "not kept by a pool that nobody will close again");
        // a closed context refuses to run
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> held.get().eval("js", "1"));
    }
}
