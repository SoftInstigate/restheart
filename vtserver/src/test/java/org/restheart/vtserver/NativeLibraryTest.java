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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

public class NativeLibraryTest {
    @Test
    // not cleaned up by JUnit: on Windows the copy cannot be deleted while the library is loaded, and the cleanup fails
    public void isLoadedFromTheChosenDirectory(@TempDir(cleanup = CleanupMode.NEVER) final Path dir) throws Exception {
        assertTrue(NativeLibrary.open(dir).find("rh_h1_head").isPresent());
        try (var files = Files.list(dir)) {
            // Windows does not delete a library that is loaded: there the copy is deleted when the JVM exits
            final boolean windows = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
            assertEquals(windows ? 1 : 0, files.count(), "the copy is deleted");
        }
        if (!System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows")) {
            Files.delete(dir);
        }
    }

    @Test
    public void theErrorNamesTheDirectoryAndTheOption(@TempDir final Path dir) {
        final var missing = dir.resolve("missing");
        final var e = assertThrows(IllegalStateException.class, () -> NativeLibrary.open(missing));
        assertTrue(e.getMessage().contains(missing.toString()), e.getMessage());
        assertTrue(e.getMessage().contains("/vtServer/native-library-directory"), e.getMessage());
    }

    @Test
    public void eachPlatformHasItsFile() {
        assertEquals("/native/linux-x86_64/librhhttp.so", NativeLibrary.resource("Linux", "amd64"));
        assertEquals("/native/linux-aarch64/librhhttp.so", NativeLibrary.resource("Linux", "aarch64"));
        assertEquals("/native/mac-aarch64/librhhttp.dylib", NativeLibrary.resource("Mac OS X", "aarch64"));
        assertEquals("/native/mac-x86_64/librhhttp.dylib", NativeLibrary.resource("Mac OS X", "x86_64"));
        assertEquals("/native/windows-x86_64/rhhttp.dll", NativeLibrary.resource("Windows 11", "amd64"));
        assertEquals("/native/windows-aarch64/rhhttp.dll", NativeLibrary.resource("Windows 11", "aarch64"));
    }

    @Test
    public void aPlatformWithoutLibraryIsNamedInTheError() {
        assertEquals("/native/freebsd-riscv64/librhhttp.so", NativeLibrary.resource("FreeBSD", "riscv64"));
    }
}
