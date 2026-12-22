/*-
 * ========================LICENSE_START=================================
 * restheart-undertow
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

import io.undertow.Version;

/**
 * Guards the copy of Undertow's {@code io.undertow.server.protocol.http.HttpReadListener} in
 * restheart-undertow (#879).
 *
 * <p>The copy is Undertow 2.4.4.Final's class with reads resumed after the request state is
 * released in {@code exchangeComplete()}. When Undertow is upgraded this test fails: compare the
 * new upstream class with the copy and align it, or remove the copy if upstream fixed the order.</p>
 */
public class HttpReadListenerShadowTest {
    private static final String SHADOWED_UNDERTOW_VERSION = "2.4.4.Final";

    @Test
    public void undertowVersionMatchesTheShadowedClass() {
        assertEquals(SHADOWED_UNDERTOW_VERSION, Version.getVersionString(),
                "Undertow was upgraded: align undertow/src/main/java/io/undertow/server/protocol/http/HttpReadListener.java "
                        + "with the new upstream class, or remove it if upstream resumes reads after releasing the state");
    }

    @Test
    public void restheartCopyIsTheLoadedClass() throws Exception {
        // the class is package-private: it is looked up by name
        var loaded = Class.forName("io.undertow.server.protocol.http.HttpReadListener");
        var location = loaded.getProtectionDomain().getCodeSource().getLocation().toString();

        assertFalse(location.contains("undertow-core"),
                "the loaded HttpReadListener is Undertow's, not RESTHeart's copy: check the class path order (" + location + ")");
    }
}
