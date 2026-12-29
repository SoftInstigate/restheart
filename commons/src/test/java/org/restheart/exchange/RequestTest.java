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
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;

import org.restheart.http.BodyTooLargeException;
import org.restheart.http.InMemoryExchange;
import org.restheart.http.MeteredRequestBody;
import org.restheart.http.RequestBodySource;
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

    /** The body is read once: asked again, the content is refused for the same reason, not because the body is now empty. */
    @Test
    public void aRefusedBodyIsRefusedForTheSameReasonTheSecondTime() {
        var tooLarge = new RequestBodySource() {
            private boolean read;

            @Override
            public boolean isPresent() {
                return true;
            }

            @Override
            public long length() {
                return 2;
            }

            @Override
            public InputStream stream() {
                throw new UnsupportedOperationException();
            }

            @Override
            public MemorySegment content() throws IOException {
                if (read) {
                    return MemorySegment.ofArray(new byte[0]);
                }
                read = true;
                throw new BodyTooLargeException(1, null);
            }
        };
        var exchange = spy(new InMemoryExchange("POST", "/", null));
        when(exchange.requestBody()).thenReturn(new MeteredRequestBody(exchange, tooLarge));
        Request.pipelineInfo(exchange, new PipelineInfo(PipelineInfo.PIPELINE_TYPE.SERVICE, "/", "test"));
        JsonResponse.init(exchange);
        var req = JsonRequest.init(exchange);

        assertEquals(413, assertThrows(BadRequestException.class, req::content).status());
        assertEquals(413, assertThrows(BadRequestException.class, req::content).status());
    }
}
