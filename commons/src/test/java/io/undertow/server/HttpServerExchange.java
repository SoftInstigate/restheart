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
package io.undertow.server;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.Map;
import java.util.TreeMap;

import org.xnio.channels.StreamSourceChannel;

import io.undertow.security.api.SecurityContext;
import io.undertow.util.AbstractAttachable;
import io.undertow.util.HeaderMap;
import io.undertow.util.HttpString;

/**
 * A mock for io.undertow.server.HttpServerExchange The original class is final
 * so it can't be mocked directly. Then use Mockito:
 * <code>HttpServerExchange ex = mock(HttpServerExchange.class);</code>
 *
 * @author Maurizio Turatti <info@maurizioturatti.com>
 */
public class HttpServerExchange extends AbstractAttachable {

    private int statusCode = 0;
    private String queryString;
    private String requestPath;
    private String relativePath;
    private HttpString requestMethod;
    private Map<String, Deque<String>> queryParameters;

    public HttpServerExchange() {
    }

    public HttpServerExchange(ServerConnection conn) {
    }

    public HttpServerExchange endExchange() {
        return this;
    }

    /**
     * Returns a mutable map of query parameters.
     *
     * @return The query parameters
     */
    public Map<String, Deque<String>> getQueryParameters() {
        if (queryParameters == null) {
            queryParameters = new TreeMap<>();
        }
        return Collections.unmodifiableMap(queryParameters);
    }

    public HttpServerExchange addQueryParam(final String name, final String param) {
        if (queryParameters == null) {
            queryParameters = new TreeMap<>();
        }
        Deque<String> list = queryParameters.get(name);
        if (list == null) {
            queryParameters.put(name, list = new ArrayDeque<>(2));
        }
        list.add(param);
        return this;
    }

    void addExchangeCompleteListener(ExchangeCompletionListener listener) {
    }

    /**
     * @return the statusCode
     */
    public int getResponseCode() {
        return statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }

    /**
     * @param statusCode the statusCode to set
     * @return
     */
    public HttpServerExchange setStatusCode(final int statusCode) {
        this.statusCode = statusCode;
        return this;
    }

    /**
     * @return the queryString
     */
    public String getQueryString() {
        return queryString;
    }

    /**
     * @param queryString the queryString to set
     * @return
     */
    public HttpServerExchange setQueryString(final String queryString) {
        this.queryString = queryString;
        return this;
    }

    /**
     * @return the requestPath
     */
    public String getRequestPath() {
        return requestPath;
    }

    /**
     * @param requestPath the requestPath to set
     */
    public HttpServerExchange setRequestPath(String requestPath) {
        this.requestPath = requestPath;
        return this;
    }

    /**
     * @return the requestMethod
     */
    public HttpString getRequestMethod() {
        return requestMethod;
    }

    /**
     * @param requestMethod the requestMethod to set
     */
    public void setRequestMethod(HttpString requestMethod) {
        this.requestMethod = requestMethod;
    }

    public InputStream getInputStream() {
        return new ByteArrayInputStream("FAKE_STREAM".getBytes());
    }

    private final HeaderMap responseHeaders = new HeaderMap();

    public HeaderMap getResponseHeaders() {
        return responseHeaders;
    }

    public HeaderMap getRequestHeaders() {
        var ret = new HeaderMap();
        ret.put(HttpString.tryFromString("header"), "value");
        return ret;
    }

    private String requestScheme = "http";

    public String getRequestScheme() {
        return requestScheme;
    }

    public HttpServerExchange setRequestScheme(String requestScheme) {
        this.requestScheme = requestScheme;
        return this;
    }

    public SecurityContext getSecurityContext() {
        return null;
    }

    /**
     * @return the relativePath
     */
    public String getRelativePath() {
        return relativePath;
    }

    /**
     * @param relativePath the relativePath to set
     */
    public HttpServerExchange setRelativePath(String relativePath) {
        this.relativePath = relativePath;
        return this;
    }

    public StreamSourceChannel getRequestChannel() {
        return null;
    }

    public long getRequestContentLength() {
        return 0;
    }

    public String getHostName() {
        return "localhost";
    }

    private String resolvedPath = "";

    public String getResolvedPath() {
        return resolvedPath;
    }

    public HttpServerExchange setResolvedPath(final String resolvedPath) {
        this.resolvedPath = resolvedPath;
        return this;
    }

    // what follows serves the attributes of the predicate language, which read these values

    private String requestURI;
    private HttpString protocol = HttpString.tryFromString("HTTP/1.1");
    private java.net.InetSocketAddress sourceAddress;
    private String hostAndPort = "localhost";

    public String getRequestURI() {
        return requestURI;
    }

    public HttpServerExchange setRequestURI(final String requestURI) {
        this.requestURI = requestURI;
        return this;
    }

    public String getDecodedQueryString() {
        return queryString == null ? "" : queryString;
    }

    public HttpString getProtocol() {
        return protocol;
    }

    public HttpServerExchange setProtocol(final HttpString protocol) {
        this.protocol = protocol;
        return this;
    }

    public java.net.InetSocketAddress getSourceAddress() {
        return sourceAddress;
    }

    public HttpServerExchange setSourceAddress(final java.net.InetSocketAddress sourceAddress) {
        this.sourceAddress = sourceAddress;
        return this;
    }

    public String getHostAndPort() {
        return hostAndPort;
    }

    public void setHostAndPort(final String hostAndPort) {
        this.hostAndPort = hostAndPort;
    }

    public boolean isSecure() {
        return "https".equalsIgnoreCase(requestScheme);
    }
}
