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

import org.restheart.http.MultipartForm;
import org.restheart.http.RequestBody;
import java.io.IOException;

import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.form.FormData;
import io.undertow.util.Headers;

/**
 * Request with a {@code multipart/form-data} body, parsed into Undertow's {@link FormData}.
 *
 * <p>The body is parsed by {@link MultipartForm}. Parts are kept in
 * memory with bulk copies up to {@link #DEFAULT_MEMORY_THRESHOLD} bytes; larger
 * file parts are written to a temporary file with bulk writes, deleted when the
 * exchange completes. Undertow's {@code MultiPartParserDefinition} is not used:
 * its in-memory path copies one byte at a time through a synchronized
 * {@code ByteArrayOutputStream.write(int)}, and its file path costs a temporary
 * file per upload (#797).</p>
 *
 * <p>The boundary is validated per RFC 2046 before parsing. A missing or invalid
 * boundary, or a malformed or incomplete body, is a {@link BadRequestException}
 * (400).</p>
 *
 * <p>The body comes from {@link BufferedContent} when the core read it in
 * advance, otherwise from the blocking input stream: services using this
 * request are expected to be blocking, see {@link org.restheart.plugins.MultipartService}.</p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @since 9.15.0
 */
public class MultipartRequest extends ServiceRequest<MultipartForm> {

    /** Parts up to this size, in bytes, are kept in memory. */
    public static final long DEFAULT_MEMORY_THRESHOLD = MultipartForm.MEMORY_THRESHOLD;

    /** RFC 2046: a boundary is 1 to 70 characters long. */
    private static final int MAX_BOUNDARY_LENGTH = 70;

    private final long memoryThreshold;

    protected MultipartRequest(org.restheart.http.HttpExchange exchange, long memoryThreshold) {
        super(exchange);
        this.memoryThreshold = memoryThreshold;
    }

    /**
     * @param exchange the exchange of the request
     * @return the same as {@link #init(io.undertow.server.HttpServerExchange)}
     */
    public static MultipartRequest init(final org.restheart.http.HttpExchange exchange) {
        return new MultipartRequest(exchange, DEFAULT_MEMORY_THRESHOLD);
    }

    /**
     * @param exchange the exchange
     * @return a new MultipartRequest keeping parts up to {@link #DEFAULT_MEMORY_THRESHOLD} in memory
     */
    public static MultipartRequest init(HttpServerExchange exchange) {
        return init(UndertowHttpExchange.of(exchange));
    }

    /**
     * @param exchange the exchange of the request
     * @return the same as {@link #init(io.undertow.server.HttpServerExchange, long)}
     */
    public static MultipartRequest init(final org.restheart.http.HttpExchange exchange, long memoryThreshold) {
        return new MultipartRequest(exchange, memoryThreshold);
    }

    /**
     * @param exchange the exchange
     * @param memoryThreshold parts larger than this, in bytes, are written to a temporary file
     * @return a new MultipartRequest
     */
    public static MultipartRequest init(HttpServerExchange exchange, long memoryThreshold) {
        return init(UndertowHttpExchange.of(exchange), memoryThreshold);
    }

    /**
     * @param exchange the exchange of the request
     * @return the same as {@link #of(io.undertow.server.HttpServerExchange)}
     */
    public static MultipartRequest of(final org.restheart.http.HttpExchange exchange) {
        return of(exchange, MultipartRequest.class);
    }

    /**
     * Parses the body as it is received, without buffering it.
     *
     * @param body the body of the request
     * @return the fields and the files of the form
     * @throws IOException if the body cannot be read
     * @throws BadRequestException if the body is not a well-formed form
     */
    @Override
    public MultipartForm parseContent(final RequestBody body) throws IOException, BadRequestException {
        final var boundary = boundary(contentType());

        if (boundary == null) {
            throw new BadRequestException("missing or invalid multipart boundary");
        }

        try {
            final var form = MultipartForm.parse(body.stream(), boundary, memoryThreshold);
            http.onComplete(form::close);
            return form;
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage(), e);
        }
    }

    /**
     * Extracts and validates the boundary parameter of a multipart Content-Type.
     *
     * <p>The parameter is parsed here, not with {@code Headers.extractQuotedValueFromHeader},
     * which throws {@code StringIndexOutOfBoundsException} when the header ends with an
     * empty {@code boundary=}.</p>
     *
     * @param contentType a Content-Type header value, possibly null
     * @return the boundary, or null if there is not exactly one valid boundary parameter (RFC 2046)
     */
    public static String boundary(String contentType) {
        if (contentType == null) {
            return null;
        }

        String boundary = null;

        // the boundary alphabet excludes ';', so splitting on it is safe
        final var params = contentType.split(";");
        for (int i = 1;i < params.length;i++) {
            final var param = params[i];
            final int eq = param.indexOf('=');

            if (eq < 0 || !"boundary".equalsIgnoreCase(param.substring(0, eq).trim())) {
                continue;
            }

            if (boundary != null) {
                return null; // repeated boundary parameter
            }

            boundary = unquote(param.substring(eq + 1).trim());

            if (boundary == null) {
                return null;
            }
        }

        return boundary != null && isValidBoundary(boundary) ? boundary : null;
    }

    /**
     * @return the value without the surrounding double quotes, or null if the quotes are unbalanced
     */
    private static String unquote(String value) {
        if (value.isEmpty() || value.charAt(0) != '"') {
            return value;
        }

        return value.length() >= 2 && value.charAt(value.length() - 1) == '"'
                ? value.substring(1, value.length() - 1)
                : null;
    }

    /**
     * RFC 2046: 1 to 70 characters from {@code bchars}, not ending with a space.
     */
    private static boolean isValidBoundary(String boundary) {
        final int len = boundary.length();

        if (len == 0 || len > MAX_BOUNDARY_LENGTH || boundary.charAt(len - 1) == ' ') {
            return false;
        }

        for (int i = 0;i < len;i++) {
            final char c = boundary.charAt(i);
            final boolean alnum = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');

            if (!alnum && "'()+_,-./:=? ".indexOf(c) < 0) {
                return false;
            }
        }

        return true;
    }
}
