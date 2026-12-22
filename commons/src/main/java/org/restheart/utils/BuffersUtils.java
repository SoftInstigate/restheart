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
package org.restheart.utils;

import java.io.IOException;
import java.nio.charset.Charset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/**
 * Utility class for handling buffer operations and conversions.
 * Provides methods for converting between different buffer types, managing
 * pooled byte buffers, and performing buffer operations safely with size limits.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class BuffersUtils {

    /** Logger instance for this class. */
    private static final Logger LOGGER = LoggerFactory.getLogger(BuffersUtils.class);

    /**
     * Converts a byte array to a string using the specified charset.
     *
     * @param src the byte array to convert
     * @param cs the charset to use for string conversion
     * @return a string representation of the byte array content
     * @throws IOException if the conversion fails
     */
    public static String toString(final byte[] src, Charset cs) throws IOException {
        return new String(src, cs);
    }
}
