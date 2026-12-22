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
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.restheart.http.SimpleHeaders;

public class EncodingTest {
    private static Encoding negotiate(final String accept) {
        return Encoding.negotiate(new SimpleHeaders().add("Accept-Encoding", accept));
    }

    @Test
    public void nothingAskedNothingDone() {
        assertNull(Encoding.negotiate(new SimpleHeaders()));
        assertNull(negotiate("br"));
        assertNull(negotiate("gzip;q=0"));
    }

    @Test
    public void thePreferredOne() {
        assertEquals(Encoding.GZIP, negotiate("gzip, deflate"));
        assertEquals(Encoding.DEFLATE, negotiate("gzip;q=0.5, deflate"));
        assertEquals(Encoding.GZIP, negotiate("identity;q=0.5, gzip"));
    }

    @Test
    public void identityWhenAskedByName() {
        assertEquals(Encoding.IDENTITY, negotiate("identity"));
        assertEquals(Encoding.IDENTITY, negotiate("gzip;q=0.1, identity"));
        assertNull(negotiate("identity;q=0"));
    }
}
