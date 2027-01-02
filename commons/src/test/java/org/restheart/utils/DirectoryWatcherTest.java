/*-
 * ========================LICENSE_START=================================
 * restheart-commons
 * %%
 * Copyright (C) 2019 - 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The events of a directory that is deleted: every file deleted with it is reported, also when the handler of an
 * event takes longer than the deletion of the directory.
 */
class DirectoryWatcherTest {
    private static final int FILES = 30;

    @TempDir
    Path root;

    private final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();

    private Thread watch() throws IOException, InterruptedException {
        var watcher = new DirectoryWatcher(root, (path, kind) -> {
            events.add(kind.name() + " " + root.relativize(path));

            try {
                // as undeploying a plugin: the directory is gone before the first event is handled
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        var thread = Thread.ofPlatform().daemon().start(watcher);
        Thread.sleep(200);
        return thread;
    }

    private static Path fill(Path dir) throws IOException {
        Files.createDirectories(dir);

        for (var i = 0; i < FILES; i++) {
            Files.writeString(dir.resolve("plugin-" + i + ".mjs"), "export default {}");
        }

        return dir;
    }

    private static void delete(Path dir) throws IOException {
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    private List<String> await(String last) throws InterruptedException {
        var deadline = System.nanoTime() + 10_000_000_000L;

        while (!events.contains(last) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }

        // what may still come after the last expected event
        Thread.sleep(300);
        return new ArrayList<>(events);
    }

    @Test
    void everyFileDeletedWithItsDirectoryIsReported() throws Exception {
        var dir = fill(root.resolve("plugin"));
        var thread = watch();

        delete(dir);

        var seen = await("ENTRY_DELETE plugin");
        thread.interrupt();

        for (var i = 0; i < FILES; i++) {
            assertTrue(seen.contains("ENTRY_DELETE plugin/plugin-" + i + ".mjs"), "plugin-" + i + ".mjs of " + seen);
        }

        assertEquals("ENTRY_DELETE plugin", seen.getLast(), "the directory comes after its files");
        assertEquals(FILES + 1, seen.size());
    }

    @Test
    void aDirectoryReplacedByOneWithTheSameNameIsDeletedThenCreatedAndStillWatched() throws Exception {
        var dir = fill(root.resolve("plugin"));
        var staging = fill(Files.createTempDirectory("staging").resolve("plugin"));
        var thread = watch();

        delete(dir);
        Files.move(staging, dir, StandardCopyOption.ATOMIC_MOVE);

        var seen = await("ENTRY_CREATE plugin");

        assertEquals(FILES, seen.stream().filter(e -> e.startsWith("ENTRY_DELETE plugin/")).count(), seen.toString());
        assertTrue(seen.indexOf("ENTRY_DELETE plugin") < seen.indexOf("ENTRY_CREATE plugin"), seen.toString());
        assertTrue(seen.indexOf("ENTRY_DELETE plugin") > seen.lastIndexOf("ENTRY_DELETE plugin/plugin-0.mjs"), seen.toString());

        // the new directory is watched
        events.clear();
        Files.writeString(dir.resolve("new.mjs"), "export default {}");
        seen = await("ENTRY_CREATE plugin/new.mjs");
        thread.interrupt();

        assertTrue(seen.contains("ENTRY_CREATE plugin/new.mjs"), seen.toString());
    }
}
