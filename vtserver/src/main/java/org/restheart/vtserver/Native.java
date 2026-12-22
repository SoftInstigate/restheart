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

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * The native library of the server, called through the Foreign Function and Memory API: llhttp, with the
 * callbacks kept on the C side, see {@code src/main/native}.
 */
final class Native {
    /**
     * The handles, without the address of the function: it is their first argument. This class is
     * initialized when the native image is built, so that the image has them compiled: a handle
     * created at run time is interpreted there, and costs microseconds instead of nanoseconds.
     */
    static final class Handles {
        private static final Linker LINKER = Linker.nativeLinker();
        // none of these functions blocks or calls back: the thread stays in Java for the time of the call
        private static final Linker.Option CRITICAL = Linker.Option.critical(false);

        static final MethodHandle H1_SIZE = LINKER.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_INT), CRITICAL);
        static final MethodHandle H1_RESET = LINKER.downcallHandle(FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS), CRITICAL);
        static final MethodHandle H1_HEAD = LINKER.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT), CRITICAL);
        static final MethodHandle H1_CHUNKS = LINKER.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS), CRITICAL);

        private Handles() {
        }
    }

    private static final SymbolLookup LIBRARY = NativeLibrary.open();

    static final MemorySegment H1_SIZE = LIBRARY.findOrThrow("rh_h1_size");
    static final MemorySegment H1_RESET = LIBRARY.findOrThrow("rh_h1_reset");
    static final MemorySegment H1_HEAD = LIBRARY.findOrThrow("rh_h1_head");
    static final MemorySegment H1_CHUNKS = LIBRARY.findOrThrow("rh_h1_chunks");

    private Native() {
    }
}
