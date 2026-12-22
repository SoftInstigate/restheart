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

package org.restheart.exchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.restheart.http.InMemoryExchange;
import org.junit.jupiter.api.Test;


public class RequestTest {

    @Test
    public void testGetPath() {
        var path = "/foo/bar";

        var req = ByteArrayRequest.init(new InMemoryExchange("GET", path, null));

        assertEquals(path, req.path());
        var params = req.pathParams("/{one}/{two}");
        assertEquals(params.get("one"), "foo");
        assertEquals(params.get("two"), "bar");

        var params2 = req.pathParams("/{one}/*");
        assertEquals(params2.get("one"), "foo");

        var params3 = req.pathParams("/{one}/{two}/*");
        assertNull(params3.get("one"));
        assertNull(params3.get("two"));
    }
}
