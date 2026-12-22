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
package org.restheart.http;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

/**
 * The body of a request, as the server received it.
 *
 * <p>{@link #content()} returns the whole body as memory: when the server already holds it, as it
 * does for the bodies read before the pipeline, no copy is made. {@link #stream()} reads a body that
 * is too large to hold, as it arrives. A body is read once, by one of the two.</p>
 */
public interface RequestBody {
    /**
     * @return true if the request has a body: a Content-Length above 0, or a chunked transfer
     *         encoding, whose length is not known in advance
     */
    boolean isPresent();

    /**
     * @return the length declared by the request, or -1 if it is not known in advance
     */
    long length();

    /**
     * @return the whole body, empty if the request has none
     * @throws IOException if it cannot be read, or it is larger than the server allows
     */
    MemorySegment content() throws IOException;

    /**
     * @return the body as it arrives, for bodies too large to hold
     * @throws IOException if it cannot be read
     */
    InputStream stream() throws IOException;

    /**
     * @return the whole body as an array; when the server holds it in an array of the same size, that array
     * @throws IOException if it cannot be read
     */
    default byte[] bytes() throws IOException {
        final var content = content();
        if (content.heapBase().orElse(null) instanceof byte[] array && array.length == content.byteSize()) {
            return array;
        }
        return content.toArray(ValueLayout.JAVA_BYTE);
    }

    /**
     * @return the whole body decoded as UTF-8, empty if the request has none
     * @throws IOException if it cannot be read
     */
    default String text() throws IOException {
        return new String(bytes(), StandardCharsets.UTF_8);
    }
}
