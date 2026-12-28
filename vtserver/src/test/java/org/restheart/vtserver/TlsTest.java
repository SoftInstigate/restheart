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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The listener with TLS: the same requests and answers of the other one, encrypted by the JDK. */
public class TlsTest {
    private static final String PASSWORD = "changeit";
    private static final TestServer.Handler ECHO = exchange -> exchange.send(new ByteBuffer[] {ByteBuffer.wrap(exchange.requestBody().bytes())});

    @TempDir
    static Path keys;
    private static Path keystore;
    private static SSLContext trustAll;

    @BeforeAll
    static void aCertificateForTheServer() throws Exception {
        keystore = keys.resolve("server.p12");
        final var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        final var made = new ProcessBuilder(keytool, "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-storetype", "PKCS12",
                "-keystore", keystore.toString(), "-storepass", PASSWORD, "-keypass", PASSWORD)
                .redirectErrorStream(true).start();
        final var output = new String(made.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, made.waitFor(), output);

        // the certificate is signed by itself: the clients of the tests accept any
        trustAll = SSLContext.getInstance("TLS");
        trustAll.init(null, new TrustManager[] {new X509TrustManager() {
            @Override
            public void checkClientTrusted(final X509Certificate[] chain, final String authType) {
            }

            @Override
            public void checkServerTrusted(final X509Certificate[] chain, final String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }}, new SecureRandom());
    }

    private static SSLSocket connect(final TestServer server, final String... protocols) throws IOException {
        final var socket = (SSLSocket) trustAll.getSocketFactory().createSocket("127.0.0.1", server.tlsPort());
        socket.setSoTimeout(20_000);
        if (protocols.length > 0) {
            socket.setEnabledProtocols(protocols);
        }
        return socket;
    }

    /** Sends a request with a body and reads the body of the answer. */
    private static byte[] post(final SSLSocket socket, final byte[] body) throws IOException {
        final var out = socket.getOutputStream();
        out.write(("POST /echo HTTP/1.1\r\nHost: localhost\r\nContent-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
        final var in = new DataInputStream(socket.getInputStream());
        final var head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
            head.append((char) in.readUnsignedByte());
        }
        assertTrue(head.toString().startsWith("HTTP/1.1 200"), head.toString());
        final var length = head.toString().toLowerCase().split("content-length: ")[1].split("\r\n")[0];
        return in.readNBytes(Integer.parseInt(length));
    }

    private static byte[] random(final int size, final long seed) {
        final var ret = new byte[size];
        new Random(seed).nextBytes(ret);
        return ret;
    }

    @Test
    public void aRequestAndItsAnswer_withTls13AndWithTls12(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", keystore, PASSWORD, ECHO)) {
            for (final var protocol : List.of("TLSv1.3", "TLSv1.2")) {
                try (var socket = connect(server, protocol)) {
                    assertArrayEquals("hello".getBytes(StandardCharsets.US_ASCII), post(socket, "hello".getBytes(StandardCharsets.US_ASCII)), protocol);
                    assertEquals(protocol, socket.getSession().getProtocol());
                }
            }
            // the listener without TLS goes on answering beside it
            try (var plain = new Socket("127.0.0.1", server.port())) {
                plain.setSoTimeout(20_000);
                plain.getOutputStream().write("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.US_ASCII));
                final var answer = new ByteArrayOutputStream();
                final var in = plain.getInputStream();
                while (!answer.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\nok")) {
                    final int b = in.read();
                    assertTrue(b >= 0, answer.toString(StandardCharsets.US_ASCII));
                    answer.write(b);
                }
            }
        }
    }

    @Test
    public void bodiesLargerThanARecordOfTls_inBothDirections_andManyRequestsOnOneConnection(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", keystore, PASSWORD, ECHO)) {
            for (final var protocol : List.of("TLSv1.3", "TLSv1.2")) {
                try (var socket = connect(server, protocol)) {
                    // a record of TLS holds 16 KB at most: these sizes are below, at and far above it, and none
                    for (final int size : new int[] {0, 1, 16_383, 16_384, 16_385, 100_000, 1_000_000, 3, 5_000_000}) {
                        final var body = random(size, size);
                        assertArrayEquals(body, post(socket, body), protocol + ", " + size + " bytes");
                    }
                    for (int i = 0; i < 200; i++) {
                        final var body = ("request " + i).getBytes(StandardCharsets.US_ASCII);
                        assertArrayEquals(body, post(socket, body));
                    }
                }
            }
        }
    }

    @Test
    public void manyClientsAtOnce(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", keystore, PASSWORD, ECHO); var pool = Executors.newFixedThreadPool(32)) {
            final var clients = new ArrayList<Future<Integer>>();
            for (int c = 0; c < 32; c++) {
                final int client = c;
                clients.add(pool.submit(() -> {
                    int done = 0;
                    try (var socket = connect(server)) {
                        for (int i = 0; i < 40; i++) {
                            final var body = random(1 + (client * 977 + i * 131) % 40_000, client * 1000L + i);
                            assertArrayEquals(body, post(socket, body));
                            done++;
                        }
                    }
                    return done;
                }));
            }
            int total = 0;
            for (final var client : clients) {
                total += client.get(120, TimeUnit.SECONDS);
            }
            assertEquals(32 * 40, total);
        }
    }

    @Test
    public void theClientOfTheJdk_whichOffersHttp2_isAnsweredInHttp11(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", keystore, PASSWORD, ECHO);
             var client = HttpClient.newBuilder().sslContext(trustAll).version(HttpClient.Version.HTTP_2).build()) {
            final var body = random(50_000, 7);
            final var response = client.send(HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + server.tlsPort() + "/echo"))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());

            assertEquals(200, response.statusCode());
            assertArrayEquals(body, response.body());
            // the server speaks HTTP/1.1 only, and says so while the TLS session is agreed
            assertEquals(HttpClient.Version.HTTP_1_1, response.version());
        }
    }

    @Test
    public void whatIsNotTls_andAClientThatLeavesHalfway_doNotStopTheServer(@TempDir final Path dir) throws Exception {
        try (var server = new TestServer(dir, "", keystore, PASSWORD, ECHO)) {
            // a request without TLS on the port with TLS: the connection is closed
            try (var plain = new Socket("127.0.0.1", server.tlsPort())) {
                plain.setSoTimeout(20_000);
                plain.getOutputStream().write("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                final var in = plain.getInputStream();
                int b;
                final var answer = new ByteArrayOutputStream();
                try {
                    while ((b = in.read()) >= 0) {
                        answer.write(b);
                    }
                } catch (final IOException reset) {
                    // closed with a reset: as good
                }
                assertTrue(!answer.toString(StandardCharsets.US_ASCII).startsWith("HTTP/1.1 200"), "no answer in clear on the port with TLS");
            }
            // clients that connect and leave before the session is agreed, or right after
            for (int i = 0; i < 20; i++) {
                new Socket("127.0.0.1", server.tlsPort()).close();
                try (var socket = connect(server)) {
                    socket.startHandshake();
                }
            }
            // a client that leaves with its request half sent
            try (var socket = connect(server)) {
                socket.getOutputStream().write("POST /echo HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1000\r\n\r\nhalf".getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().flush();
            }
            try (var socket = connect(server)) {
                assertArrayEquals("still here".getBytes(StandardCharsets.US_ASCII), post(socket, "still here".getBytes(StandardCharsets.US_ASCII)));
            }
        }
    }
}
