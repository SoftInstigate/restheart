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

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

import org.restheart.configuration.Configuration;

/** What the server reads from the configuration of RESTHeart: {@code http-options}, and {@code core} for the compression. */
record Settings(int bufferSize, long maxBodySize, long maxMultipartSize, int maxHeaderSize, int maxHeaders, int maxParameters, int maxCookies,
                Charset urlCharset, boolean allowUnescaped,
                long idleTimeout, long parseTimeout, long noRequestTimeout, boolean compression, boolean forceCompression) {
    static final int BUFFER_SIZE = 16 * 1024;

    /** @return the size, in bytes, up to which the body is read in advance for a non-blocking service */
    static int nonBlockingContentLimit(final Configuration configuration) {
        return configuration.toMap().get("vtServer") instanceof Map<?, ?> section && section.get("non-blocking-content-limit") instanceof Number limit
                ? limit.intValue()
                : 1024 * 1024;
    }

    /** @return the size, in bytes, of the largest message a client can send on a WebSocket */
    static int webSocketMaxMessageSize(final Configuration configuration) {
        return configuration.toMap().get("vtServer") instanceof Map<?, ?> section && section.get("web-socket-max-message-size") instanceof Number limit && limit.intValue() > 0
                ? limit.intValue()
                : 1024 * 1024;
    }

    /** @return how many threads wait for the connections, each one for its part of them */
    static int selectors(final Configuration configuration) {
        final int ret = configuration.toMap().get("vtServer") instanceof Map<?, ?> section && section.get("selectors") instanceof Number n ? n.intValue() : 0;
        return ret > 0 ? Math.min(ret, systemThreads(configuration)) : systemThreads(configuration);
    }

    /** @return how many threads of the system run the virtual threads */
    static int systemThreads(final Configuration configuration) {
        final int ret = configuration.coreModule().workersSchedulerParallelism();
        return ret > 0 ? ret : Runtime.getRuntime().availableProcessors();
    }

    /** @return true if the thread that waits for the connections also runs the non-blocking services */
    static boolean nonBlockingOnSelector(final Configuration configuration) {
        return !(configuration.toMap().get("vtServer") instanceof Map<?, ?> section && Boolean.FALSE.equals(section.get("non-blocking-on-selector")));
    }

    /** @return the directory the native library is copied to before it is loaded, or null for the temporary one */
    static Path nativeLibraryDirectory(final Configuration configuration) {
        return configuration.toMap().get("vtServer") instanceof Map<?, ?> section && section.get("native-library-directory") instanceof String directory
                ? Path.of(directory)
                : null;
    }

    /**
     * @return true if the configuration asks for HTTP/2 where it was a common option: this server speaks
     * HTTP/1.1, and who set it has to know
     */
    static boolean http2Asked(final Configuration configuration) {
        return configuration.toMap().get("http-options") instanceof Map<?, ?> http && Boolean.TRUE.equals(http.get("http2"))
                || configuration.toMap().get("connection-options") instanceof Map<?, ?> old && Boolean.TRUE.equals(old.get("ENABLE_HTTP2"));
    }

    /** how many headers a request may have when max-headers says no limit */
    static final int MAX_HEADERS_WITH_NO_LIMIT = 1000;

    private static int none(final int limit, final int whenNone) {
        return limit > 0 ? limit : whenNone;
    }

    static Settings of(final Configuration configuration) {
        final var http = configuration.httpOptions();
        final var core = configuration.coreModule();
        // a limit that is not positive means none, as HttpOptions says. The headers have one anyway: each connection
        // keeps the memory for the positions of as many headers as the limit
        return new Settings(BUFFER_SIZE, http.maxBodySize(), http.maxMultipartBodySize(), none(http.maxHeaderSize(), Integer.MAX_VALUE),
                none(http.maxHeaders(), MAX_HEADERS_WITH_NO_LIMIT), none(http.maxParameters(), Integer.MAX_VALUE),
                none(http.maxCookies(), Integer.MAX_VALUE), StandardCharsets.UTF_8, http.allowUnescapedCharsInUrl(),
                http.idleTimeout(), http.requestParseTimeout(), http.noRequestTimeout(), core.responseCompression(), core.forceGzipEncoding());
    }
}
