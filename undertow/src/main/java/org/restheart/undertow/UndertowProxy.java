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
package org.restheart.undertow;

import java.lang.foreign.MemorySegment;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.List;

import org.restheart.buffers.ThreadAwareByteBufferPool;
import org.restheart.configuration.Configuration;
import org.restheart.configuration.ProxiedResource;
import org.restheart.exchange.ByteArrayProxyResponse;
import org.restheart.exchange.ProxyRequest;
import org.restheart.exchange.Response;
import org.restheart.handlers.PipelinedHandler;
import org.restheart.http.HttpExchange;
import org.slf4j.MDC;
import org.xnio.OptionMap;
import org.xnio.Xnio;

import io.undertow.protocols.ssl.UndertowXnioSsl;
import io.undertow.server.Connectors;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.proxy.LoadBalancingProxyClient;
import io.undertow.server.handlers.proxy.ProxyHandler;
import io.undertow.util.Headers;
import io.undertow.util.ImmediatePooledByteBuffer;

/** A proxied resource, served by Undertow's {@link ProxyHandler}. */
final class UndertowProxy extends PipelinedHandler {
    private final HttpHandler proxy;
    private final PipelinedHandler onResponse;
    private final boolean needsContent;

    UndertowProxy(final ProxiedResource resource, final List<URI> targets, final PipelinedHandler onResponse, final boolean needsContent,
                  final PipelinedHandler sender, final Configuration configuration) throws GeneralSecurityException {
        final var settings = UndertowSettings.of(configuration);
        final var connections = UndertowSettings.Proxy.of(configuration, resource);
        final var client = new LoadBalancingProxyClient()
                .setConnectionsPerThread(connections.connectionsPerThread())
                .setSoftMaxConnectionsPerThread(connections.softMaxConnectionsPerThread())
                .setMaxQueueSize(connections.maxQueueSize())
                .setProblemServerRetry(connections.problemServerRetry())
                .setTtl(connections.connectionsTtl());

        for (final var target : targets) {
            final var byteBufferPool = new ThreadAwareByteBufferPool(
                    settings.directBuffers(),
                    settings.bufferSize(),
                    settings.buffersPooling());
            client.addHost(target, new UndertowXnioSsl(Xnio.getInstance(), OptionMap.EMPTY, byteBufferPool));
        }

        final var handler = ProxyHandler.builder()
                .setRewriteHostHeader(resource.rewriteHostHeader())
                .setProxyClient(client)
                .build();

        this.proxy = new ConfigurableEncodingHandler(handler, configuration, sender);
        this.onResponse = new PipelinedHandler() {
            @Override
            public void handleRequest(final HttpExchange exchange) throws Exception {
                onResponse.handleRequest(exchange);
                // Undertow refuses to change the status once it has given out the response channel, as it
                // has when the content was held: then the status of the backend stays
                final var status = ByteArrayProxyResponse.of(exchange).status();
                if (status > 0 && !exchange.isResponseStarted()) {
                    exchange.status(status);
                }
            }
        };
        this.needsContent = needsContent;
    }

    @Override
    public void handleRequest(final HttpExchange http) throws Exception {
        final var exchange = UndertowHttpExchange.undertow(http);

        exchange.addResponseWrapper((factory, ex) -> {
            // the response is handled by another thread than the request: give it the MDC context
            final var mdcContext = Response.mdcContext(http);
            if (mdcContext != null) {
                MDC.setContextMap(mdcContext);
            }

            return needsContent
                    ? new ModifiableContentSinkConduit(factory.create(), ex, onResponse)
                    : new ContentStreamSinkConduit(factory.create(), http, onResponse);
        });

        if (needsContent) {
            // interceptors do not deal with compressed content
            exchange.getRequestHeaders().put(Headers.ACCEPT_ENCODING, "identity");
        }

        putBack(exchange, ProxyRequest.content(http));

        proxy.handleRequest(exchange);
    }

    /** What was read of the request, and maybe changed, goes to the backend instead of what arrived. */
    private static void putBack(final HttpServerExchange exchange, final MemorySegment content) {
        if (content == null) {
            return;
        }

        final var headers = exchange.getRequestHeaders();
        if (content.byteSize() > 0 || headers.contains(Headers.CONTENT_LENGTH) || headers.contains(Headers.TRANSFER_ENCODING)) {
            // the length is known by now, even if the client did not declare it
            headers.remove(Headers.TRANSFER_ENCODING);
            headers.put(Headers.CONTENT_LENGTH, content.byteSize());
        }

        if (content.byteSize() > 0) {
            Connectors.ungetRequestBytes(exchange, new ImmediatePooledByteBuffer(content.asByteBuffer()));
        }
        Connectors.resetRequestChannel(exchange);
    }
}
