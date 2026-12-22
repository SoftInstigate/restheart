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
import java.nio.charset.StandardCharsets;

/**
 * The body of a request, as the server received it.
 *
 * <p>{@link #content()} returns the whole body as memory: when the server already holds it, as it
 * does for the bodies read before the pipeline, no copy is made. {@link #stream()} reads a body that
 * is too large to hold, as it arrives. A body is read once, by one of the two.</p>
 */
public interface RequestBody extends RequestBodySource {
    /**
     * Limits the size of this body, below the limit the server applies to every request. Reading a
     * larger body fails with a {@link BodyTooLargeException}, which RESTHeart answers with 413: at
     * once if the request declares its length, otherwise when the limit is passed.
     *
     * @param bytes the limit, in bytes; it has effect on what is read from now on
     */
    void maxSize(long bytes);

    /**
     * @return how many bytes of the body have been read until now; all of them, for a body the
     *         server read before the pipeline
     */
    long bytesRead();

    /**
     * @return the whole body decoded as UTF-8, empty if the request has none
     * @throws IOException if it cannot be read
     */
    default String text() throws IOException {
        return new String(bytes(), StandardCharsets.UTF_8);
    }
}
