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

import java.net.InetSocketAddress;
import java.util.Deque;
import java.util.Map;

/**
 * One HTTP request and its response, as a server hands them to RESTHeart.
 *
 * <p>It is the contract between RESTHeart and an HTTP server: a server implements it, and only
 * the framework uses it. Plugins see {@link org.restheart.exchange.Request} and
 * {@link org.restheart.exchange.Response}, built on it.</p>
 *
 * <p>The request state that RESTHeart keeps between the handlers of the pipeline lives in
 * {@link #state()}, an object with a field for each piece of it. {@link #attachments()}, a map with
 * string keys, is for what a plugin or a module adds to a request.</p>
 */
public interface HttpExchange {
    // the request

    /** @return the method, such as {@code GET} */
    String method();

    /** @return the path of the request, decoded, without the query string */
    String path();

    /**
     * @return the part of the path not yet matched by the routers; the whole path before routing
     */
    String relativePath();

    /** @param relativePath the part of the path not yet matched by the routers */
    void relativePath(String relativePath);

    /** @return the part of the path matched by the routers so far; empty before routing */
    String resolvedPath();

    /** @param resolvedPath the part of the path matched by the routers so far */
    void resolvedPath(String resolvedPath);

    /** @return the query string, not decoded, without the {@code ?}; empty if there is none */
    String queryString();

    /** @param queryString the query string from now on, encoded; the parameters do not change */
    void queryString(String queryString);

    /** @return the query string, decoded */
    String decodedQueryString();

    /** @return the charset the server decodes the path and the query parameters with: who encodes them again uses it */
    default java.nio.charset.Charset urlCharset() {
        return java.nio.charset.StandardCharsets.UTF_8;
    }

    /** @return the query parameters, decoded; the map can be changed */
    Map<String, Deque<String>> queryParameters();

    /** @return the path of the request as received, not decoded, without the {@link #queryString()} */
    String uri();

    /** @return the URL of the request, without the query string */
    String url();

    /** @return {@code http} or {@code https} */
    String scheme();

    /** @return the protocol, such as {@code HTTP/1.1} */
    String protocol();

    /** @return the host name the request was sent to */
    String hostName();

    /** @return the host and port the request was sent to */
    String hostAndPort();

    /** @return true if the request came over TLS, or was marked as secure by a proxy handler */
    boolean isSecure();

    /** @return true if the connection itself has a valid TLS session */
    boolean isConnectionSecure();

    /**
     * @return the address of the client; behind a proxy, the address the forwarding headers give
     *         when RESTHeart is configured to trust them
     */
    InetSocketAddress remoteAddress();

    /** @return the address of the other end of the connection: the client, or the last proxy */
    InetSocketAddress peerAddress();

    /** @return the local address of the connection */
    InetSocketAddress localAddress();

    /** @return the headers of the request */
    Headers requestHeaders();

    /**
     * @param name the name of a cookie
     * @return the value of the cookie the request carries with that name, or null
     */
    String requestCookie(String name);

    /** @return the length declared by the request, or -1 if it is not known in advance */
    long requestContentLength();

    /** @return the body of the request */
    RequestBody requestBody();

    // the response

    /** @return the status code of the response */
    int status();

    /** @param status the status code of the response */
    void status(int status);

    /** @return the headers of the response */
    Headers responseHeaders();

    /** @return true once the status and the headers of the response have been sent */
    boolean isResponseStarted();

    /**
     * Sends the given bytes as the body of the response, and ends the exchange.
     *
     * @param body the body, in one or more buffers
     */
    void send(java.nio.ByteBuffer[] body);

    /** Ends the exchange: what was not sent of the response is sent, with no further body. */
    void end();

    /**
     * Ends the exchange without reading what is left of the request body, when the request is
     * refused before its body is needed: a large body is not waited for.
     */
    default void endWithoutBody() {
        end();
    }

    /** @return true once the exchange has ended */
    boolean isComplete();

    /** @return true once the whole response has been sent */
    boolean isResponseComplete();

    /**
     * The body of the response as a stream, for a content that is produced while it is sent, such as
     * a file. The status and the headers are sent with the first bytes.
     *
     * @return the stream, written with blocking calls
     */
    java.io.OutputStream responseStream();

    /**
     * Runs {@code task} on a thread that is allowed to block, and keeps the exchange open until it
     * ends: the way for a service that is not blocking to do what cannot be done without waiting, such
     * as reading a body too large to be buffered. When the thread at hand can block already, the task
     * runs on it, before this method returns, and what it throws goes up as it is.
     *
     * @param task what to do
     */
    void runBlocking(BlockingTask task);

    /** What {@link #runBlocking} runs. */
    @FunctionalInterface
    interface BlockingTask {
        void run() throws Exception;
    }

    /**
     * Runs an action once the exchange has ended, whatever way it did: the response sent, an error,
     * the client gone. An exception it throws does not reach the client.
     *
     * @param action what to run
     */
    void onComplete(Runnable action);

    /**
     * Answers with a stream of Server-Sent Events, which stays open after the pipeline has ended.
     *
     * @param onConnect receives the connection once the headers of the response are sent
     */
    void acceptSse(java.util.function.Consumer<SseConnection> onConnect);

    /**
     * Completes the handshake of a WebSocket, which stays open after the pipeline has ended.
     *
     * @param onConnect receives the connection once the handshake is complete
     */
    void acceptWebSocket(java.util.function.Consumer<WebSocketConnection> onConnect);

    /** @return an identifier of the request, for logs and traces */
    String requestId();

    // the state of the request in RESTHeart

    /** @return the state RESTHeart keeps for this request; never null, and the same object at each call */
    ExchangeState state();

    /**
     * @return what plugins and modules add to this request, by name, without a field in
     *         {@link ExchangeState}; never null
     */
    Map<String, Object> attachments();
}
