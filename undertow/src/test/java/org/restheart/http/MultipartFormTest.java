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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import io.undertow.server.DefaultByteBufferPool;
import io.undertow.util.HeaderMap;
import io.undertow.util.Headers;
import io.undertow.util.MultipartParser;

/** A multipart form is read as Undertow's parser reads it, which is the reference here. */
class MultipartFormTest {
    private static final String FORM = """
            preamble, ignored
            --b
            Content-Disposition: form-data; name="a"

            first
            --b
            Content-Disposition: form-data; name="empty"


            --b
            Content-Disposition: form-data; name="a"
            Content-Type: text/plain; charset=UTF-8

            se\u00e8cond
            --not a boundary
            --b
            Content-Disposition: form-data; name="file"; filename="n\u00e8.bin"
            Content-Type: application/octet-stream
            Content-Transfer-Encoding: binary

            \r-\r--b\r
            --b
            Content-Disposition: form-data; name="b64"
            content-transfer-encoding: base64

            Y2lh
            bw==
            --b
            Content-Disposition: form-data; name="qp"
            Content-Transfer-Encoding: quoted-printable

            caff=C3=A8
            --b--
            epilogue""".replace("\r", "\u0001").replace("\n", "\r\n").replace("\u0001", "\r");

    /** the parts Undertow's parser finds: name, file name, content */
    private static List<String> undertow(final byte[] body, final String boundary) throws IOException {
        final var found = new ArrayList<String>();
        final var content = new ByteArrayOutputStream();
        final var parser = MultipartParser.beginParse(new DefaultByteBufferPool(false, 1024), new MultipartParser.PartHandler() {
            private HeaderMap headers;

            @Override
            public void beginPart(final HeaderMap headers) {
                this.headers = headers;
                content.reset();
            }

            @Override
            public void data(final ByteBuffer buffer) {
                while (buffer.hasRemaining()) {
                    content.write(buffer.get());
                }
            }

            @Override
            public void endPart() {
                final var disposition = headers.getFirst(Headers.CONTENT_DISPOSITION);
                found.add(Headers.extractQuotedValueFromHeader(disposition, "name") + "|"
                        + Headers.extractQuotedValueFromHeaderWithEncoding(disposition, "filename") + "|"
                        + content.toString(StandardCharsets.UTF_8));
            }
        }, boundary.getBytes(StandardCharsets.US_ASCII), "UTF-8");
        parser.parse(ByteBuffer.wrap(body));
        assertTrue(parser.isComplete());
        return found;
    }

    private static List<String> ours(final InputStream body, final String boundary) throws IOException {
        try (var form = MultipartForm.parse(body, boundary, Long.MAX_VALUE)) {
            final var found = new ArrayList<String>();
            for (var name : form.names()) {
                for (var part : form.all(name)) {
                    found.add(part.name() + "|" + part.fileName() + "|" + part.text());
                }
            }
            return found;
        }
    }

    private static byte[] bytes(final String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** gives a few bytes at a time, as a slow client does */
    private static InputStream slow(final byte[] body, final int step) {
        return new ByteArrayInputStream(body) {
            @Override
            public synchronized int read(final byte[] b, final int off, final int len) {
                return super.read(b, off, Math.min(len, step));
            }
        };
    }

    @Test
    void theSamePartsAsUndertow() throws IOException {
        final var expected = undertow(bytes(FORM), "b").stream().sorted().toList();
        assertEquals(6, expected.size());

        for (int step : new int[] {1, 2, 3, 7, 8192}) {
            assertEquals(expected, ours(slow(bytes(FORM), step), "b").stream().sorted().toList(), "step " + step);
        }
    }

    @Test
    void namesAndFileNamesAsUndertow() throws IOException {
        for (var parameters : List.of("name=a", "name=\"a;b\"; filename=\"c;d.txt\"", "filename=\"x\"; name=\"y\"", "name=\"\"",
                "name=\"a\"; filename=\"\"", "name=\"a\"; filename=\"C:\\dir\\f.txt\"", "name=\"a\"; filename*=UTF-8''na%C3%AFve%201.txt",
                "name=\"a%22b\"")) {
            final var body = bytes("--b\r\nContent-Disposition: form-data; " + parameters + "\r\n\r\nv\r\n--b--\r\n");
            assertEquals(undertow(body, "b"), ours(new ByteArrayInputStream(body), "b"), parameters);
        }

        // where Undertow departs from the RFCs: a plus sign that it reads as a space, an escaped
        // quote where it cuts the name, a soft line break that it leaves in the text
        assertEquals("q\"q.txt", HeaderParameters.fileName("form-data; name=\"a\"; filename=\"q\\\"q.txt\""));
        final var soft = bytes("--b\r\nContent-Disposition: form-data; name=a\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\none =\r\nline\r\n--b--");
        assertEquals(List.of("a|null|one line"), ours(new ByteArrayInputStream(soft), "b"));
        assertEquals("a+b.txt", HeaderParameters.fileName("form-data; name=\"a\"; filename*=UTF-8''a+b.txt"));
    }

    @Test
    void aLargeFileGoesToDiskAndIsDeleted() throws IOException {
        final var content = new byte[300_000];
        new Random(1).nextBytes(content);
        final var body = new ByteArrayOutputStream();
        body.write(bytes("--b\r\nContent-Disposition: form-data; name=\"f\"; filename=\"f\"\r\n\r\n"));
        body.write(content);
        body.write(bytes("\r\n--b\r\nContent-Disposition: form-data; name=\"field\"\r\n\r\n" + "x".repeat(5000) + "\r\n--b--\r\n"));
        final var before = uploads();

        try (var form = MultipartForm.parse(slow(body.toByteArray(), 1000), "b", 4096)) {
            assertEquals(before + 1, uploads(), "only the file goes to disk");
            assertEquals(content.length, form.first("f").size());
            assertArrayEquals(content, form.first("f").bytes());
            assertArrayEquals(content, form.first("f").stream().readAllBytes());
            assertEquals(5000, form.first("field").text().length());
            assertFalse(form.first("field").isFile());
            assertNull(form.first("missing"));
        }

        assertEquals(before, uploads());
    }

    private static long uploads() throws IOException {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(f -> f.getFileName().toString().matches("restheart\\d+upload")).count();
        }
    }

    @Test
    void aBodyThatIsNotAFormIsRefused() {
        final var part = "--b\r\nContent-Disposition: form-data; name=\"a\"\r\n\r\nv";

        for (var body : List.of("", "no boundary", part, part + "\r\n--b", part + "\r\n--bx", "--b\r\nno colon\r\n\r\nv\r\n--b--",
                "--b\r\nContent-Disposition: form-data; name=\"a\"\r\n" + "h: v\r\n".repeat(5000) + "\r\nv\r\n--b--")) {
            assertThrows(IllegalArgumentException.class, () -> MultipartForm.parse(new ByteArrayInputStream(bytes(body)), "b", 10), body);
        }

        final var many = (part + "\r\n").repeat(MultipartForm.MAX_PARTS + 1) + "--b--";
        assertThrows(IllegalArgumentException.class, () -> MultipartForm.parse(new ByteArrayInputStream(bytes(many)), "b", 10));
    }
}
