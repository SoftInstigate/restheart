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

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/** Finds the native library for this platform in the jar, and copies it to a directory to load it. */
final class NativeLibrary {
    private static volatile Path directory;

    private NativeLibrary() {
    }

    /**
     * Loads the library, once for the whole process.
     *
     * @param directory where to copy it, or null for the temporary directory
     * @throws IllegalStateException if it cannot be loaded
     */
    static void load(final Path directory) {
        NativeLibrary.directory = directory;
        try {
            Native.H1_SIZE.address();
        } catch (final ExceptionInInitializerError e) {
            if (e.getCause() instanceof IllegalStateException cause) {
                throw cause;
            }
            throw e;
        }
    }

    static SymbolLookup open() {
        return open(directory);
    }

    /**
     * @param osName the name of the operating system, as in the system property os.name
     * @param osArch the architecture, as in the system property os.arch
     * @return where in the jar the library for that platform is: native/&lt;os&gt;-&lt;arch&gt;/&lt;file&gt;
     */
    static String resource(final String osName, final String osArch) {
        final var name = osName.toLowerCase(Locale.ROOT);
        final var arch = switch (osArch.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64", "x64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            default -> osArch;
        };
        if (name.startsWith("linux")) {
            return "/native/linux-" + arch + "/librhhttp.so";
        } else if (name.startsWith("mac") || name.startsWith("darwin")) {
            return "/native/mac-" + arch + "/librhhttp.dylib";
        } else if (name.startsWith("windows")) {
            return "/native/windows-" + arch + "/rhhttp.dll";
        } else {
            return "/native/" + name.replace(' ', '-') + "-" + arch + "/librhhttp.so";
        }
    }

    static SymbolLookup open(final Path directory) {
        final var resource = resource(System.getProperty("os.name"), System.getProperty("os.arch"));
        final var target = directory == null ? Path.of(System.getProperty("java.io.tmpdir")) : directory;

        try (var in = NativeLibrary.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("The vtServer has no native library for this platform: " + resource + " is missing. Use the undertowServer");
            }
            final var file = Files.createTempFile(target, "rhhttp", resource.substring(resource.lastIndexOf('.')));
            try {
                Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                return SymbolLookup.libraryLookup(file, Arena.global());
            } finally {
                try {
                    Files.delete(file); // once loaded, it stays mapped
                } catch (final IOException e) {
                    file.toFile().deleteOnExit(); // Windows does not delete a library that is loaded
                }
            }
        } catch (final IOException | IllegalArgumentException e) {
            throw new IllegalStateException("The vtServer cannot load its native library from " + target
                    + ". The directory must be writable, and not mounted with noexec. Choose another one with /vtServer/native-library-directory", e);
        }
    }
}
