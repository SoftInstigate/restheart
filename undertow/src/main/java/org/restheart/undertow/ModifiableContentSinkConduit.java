/*-
 * ========================LICENSE_START=================================
 * restheart-core
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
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
package org.restheart.undertow;

import static org.restheart.exchange.Exchange.MAX_CONTENT_SIZE;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

import org.restheart.exchange.ProxyResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xnio.IoUtils;
import org.xnio.channels.StreamSourceChannel;
import org.xnio.conduits.AbstractStreamSinkConduit;
import org.xnio.conduits.ConduitWritableByteChannel;
import org.xnio.conduits.Conduits;
import org.xnio.conduits.StreamSinkConduit;

import org.restheart.exchange.UndertowHttpExchange;
import org.restheart.utils.HttpStatus;
import java.util.Arrays;
import org.restheart.handlers.PipelinedHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.protocol.http.ServerFixedLengthStreamSinkConduit;
import io.undertow.util.Headers;

/**
 * Holds the response of a backend until it is complete, lets RESTHeart change it, and then sends it.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
final class ModifiableContentSinkConduit extends AbstractStreamSinkConduit<StreamSinkConduit> {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModifiableContentSinkConduit.class);

    private final HttpServerExchange exchange;
    private final PipelinedHandler onResponse;

    // of the size the backend declares, when it does
    private byte[] received;
    private int size = 0;
    private final boolean tooLarge;
    // what is left to send, once the response is complete
    private ByteBuffer toSend;

    /**
     * @param next what sends the response
     * @param exchange the exchange
     * @param onResponse runs on the complete response, before it goes to the client
     */
    ModifiableContentSinkConduit(final StreamSinkConduit next, final HttpServerExchange exchange, final PipelinedHandler onResponse) {
        super(next);
        this.exchange = exchange;
        this.onResponse = onResponse;

        final var declared = exchange.getResponseContentLength();
        this.tooLarge = declared > MAX_CONTENT_SIZE;
        this.received = new byte[declared < 0 || tooLarge ? 8 * 1024 : (int) declared];

        if (tooLarge) {
            LOGGER.error("The backend answers {} with {} bytes, more than the {} an interceptor can ask for", exchange.getRequestPath(), declared, MAX_CONTENT_SIZE);
            exchange.setStatusCode(HttpStatus.SC_BAD_GATEWAY);
        }
    }

    @Override
    public int write(final ByteBuffer src) throws IOException {
        final var length = src.remaining();

        if (tooLarge) {
            src.position(src.limit());
            return length;
        }

        if (length > MAX_CONTENT_SIZE - size) {
            // the status cannot change any more: the client sees the connection close
            LOGGER.error("The backend answers {} with more than the {} bytes an interceptor can ask for", exchange.getRequestPath(), MAX_CONTENT_SIZE);
            throw new IOException("the response of the backend is larger than " + MAX_CONTENT_SIZE + " bytes");
        }

        if (length > received.length - size) {
            received = Arrays.copyOf(received, Math.min(MAX_CONTENT_SIZE, Math.max(received.length * 2, size + length)));
        }

        src.get(received, size, length);
        size += length;
        return length;
    }

    @Override
    public long write(ByteBuffer[] dsts, int offs, int len) throws IOException {
        for (int i = offs;i < len;++i) {
            if (dsts[i].hasRemaining()) {
                return write(dsts[i]);
            }
        }
        return 0;
    }

    @Override
    public long transferFrom(final FileChannel src, final long position, final long count) throws IOException {
        return src.transferTo(position, count, new ConduitWritableByteChannel(this));
    }

    @Override
    public long transferFrom(final StreamSourceChannel source, final long count, final ByteBuffer throughBuffer) throws IOException {
        return IoUtils.transfer(source, count, throughBuffer, new ConduitWritableByteChannel(this));
    }

    @Override
    public int writeFinal(ByteBuffer src) throws IOException {
        return Conduits.writeFinalBasic(this, src);
    }

    @Override
    public long writeFinal(ByteBuffer[] srcs, int offset, int length) throws IOException {
        return Conduits.writeFinalBasic(this, srcs, offset, length);
    }

    @Override
    public void terminateWrites() throws IOException {
        final var http = UndertowHttpExchange.of(exchange);
        ProxyResponse.content(http, tooLarge ? new byte[0] : size == received.length ? received : Arrays.copyOf(received, size));
        received = null;

        try {
            onResponse.handleRequest(http);
        } catch (Exception e) {
            throw new IOException(e);
        }

        final var content = ProxyResponse.content(http);
        toSend = ByteBuffer.wrap(content == null ? new byte[0] : content);
        updateContentLength(toSend.remaining());
        send();
    }

    /** The client may take the content in more than one go: the rest is sent when it can be written again. */
    @Override
    public boolean flush() throws IOException {
        if (toSend == null) {
            // nothing goes out before the response is complete
            return true;
        }
        return send() && next.flush();
    }

    /** @return whether all the content was written */
    private boolean send() throws IOException {
        while (toSend.hasRemaining()) {
            if (next.write(toSend) == 0) {
                return false;
            }
        }
        if (!terminated) {
            terminated = true;
            next.terminateWrites();
        }
        return true;
    }

    private boolean terminated = false;

    private void updateContentLength(final long length) {
        exchange.getResponseHeaders().put(Headers.CONTENT_LENGTH, length);

        // need also to update length of ServerFixedLengthStreamSinkConduit
        if (next instanceof ServerFixedLengthStreamSinkConduit) {
            Method m;

            try {
                m = ServerFixedLengthStreamSinkConduit.class.getDeclaredMethod("reset", long.class, HttpServerExchange.class);
                m.setAccessible(true);
            } catch (NoSuchMethodException | SecurityException ex) {
                LOGGER.error("could not find ServerFixedLengthStreamSinkConduit.reset method", ex);
                throw new RuntimeException("could not find ServerFixedLengthStreamSinkConduit.reset method", ex);
            }

            try {
                m.invoke(next, length, exchange);
            } catch (Throwable ex) {
                LOGGER.error("could not reset the length of ServerFixedLengthStreamSinkConduit", ex);
                throw new RuntimeException("could not reset the length of ServerFixedLengthStreamSinkConduit", ex);
            }
        } else {
            LOGGER.warn("updateContentLength() next is {}", next.getClass().getSimpleName());
        }
    }
}
