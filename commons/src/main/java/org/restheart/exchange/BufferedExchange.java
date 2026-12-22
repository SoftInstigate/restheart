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

import java.io.IOException;

/**
 * A request or a response whose content goes through RESTHeart without being parsed, as those of a
 * proxied resource. The content is there, whole and in memory, only when an interceptor asks for it
 * with {@code @RegisterPlugin(requiresContent = true)}: otherwise it is passed on as it arrives.
 *
 * @param <T> the type the content is read and written as
 */
public interface BufferedExchange<T> {
    /**
     * @return the content
     * @throws IOException if it cannot be read as {@code T}
     * @throws IllegalStateException if it is not available, see {@link #isContentAvailable()}
     */
    T readContent() throws IOException;

    /**
     * Replaces the content.
     *
     * @param content the new content, or null to drop it
     * @throws IOException if it cannot be written
     */
    void writeContent(T content) throws IOException;

    /** @return whether the content is in memory */
    boolean isContentAvailable();
}
