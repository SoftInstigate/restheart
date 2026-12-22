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

/** The body of a request is larger than the server accepts. */
public class BodyTooLargeException extends IOException {
    private static final long serialVersionUID = 1L;

    private final long maxSize;

    /**
     * @param maxSize the limit, in bytes
     * @param cause   the error of the server, or null
     */
    public BodyTooLargeException(final long maxSize, final Throwable cause) {
        super("request exceeds the maximum size of " + maxSize + " bytes", cause);
        this.maxSize = maxSize;
    }

    /** @return the limit, in bytes */
    public long maxSize() {
        return maxSize;
    }
}
