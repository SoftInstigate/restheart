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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A form sent as {@code multipart/form-data}: fields and files, in the order they were sent.
 *
 * <p>The body is read as a stream. A field is kept in memory; so is a file, up to a threshold, and
 * beyond it the file is written to a temporary one, that {@link #close()} deletes.
 */
public final class MultipartForm implements AutoCloseable {
    /** The media type of these forms. */
    public static final String CONTENT_TYPE = "multipart/form-data";

    /** How many bytes of a file are kept in memory before it goes to disk. */
    public static final long MEMORY_THRESHOLD = 1024 * 1024;

    /** How many parts a form can have. */
    public static final int MAX_PARTS = 1000;

    private static final int MAX_HEADERS_SIZE = 16 * 1024;

    private final Map<String, List<Part>> parts = new LinkedHashMap<>();
    private final List<Path> files = new ArrayList<>();

    private MultipartForm() {
    }

    /**
     * @param body            the body of the request, read to its end
     * @param boundary        the boundary, from the content type
     * @param memoryThreshold how many bytes of a file are kept in memory
     * @return the form
     * @throws IOException              if the body cannot be read, or a temporary file written
     * @throws IllegalArgumentException if the body is not a well-formed form
     */
    public static MultipartForm parse(final InputStream body, final String boundary, final long memoryThreshold) throws IOException {
        final var form = new MultipartForm();

        try {
            form.read(new Scanner(body, boundary), memoryThreshold);
            return form;
        } catch (IOException | RuntimeException e) {
            form.close();
            throw e;
        }
    }

    /** @return the names of the parts, in the order they were sent */
    public List<String> names() {
        return List.copyOf(parts.keySet());
    }

    /**
     * @param name the name of a field or of a file
     * @return the first part with that name, or null
     */
    public Part first(final String name) {
        final var all = parts.get(name);
        return all == null ? null : all.getFirst();
    }

    /**
     * @param name the name of a field or of a file
     * @return every part with that name, none if there are not
     */
    public List<Part> all(final String name) {
        return Collections.unmodifiableList(parts.getOrDefault(name, List.of()));
    }

    /** Deletes the temporary files. */
    @Override
    public void close() {
        for (var file : files) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                // best effort, the file is in the temporary directory
            }
        }
    }

    private void read(final Scanner scanner, final long memoryThreshold) throws IOException {
        scanner.copyUntilDelimiter(OutputStream.nullOutputStream()); // the preamble
        int count = 0;

        while (scanner.nextPart()) {
            final var headers = scanner.headers();
            final var disposition = headers.first("Content-Disposition");
            final boolean formData = disposition != null && disposition.startsWith("form-data");
            final var name = formData ? HeaderParameters.get(disposition, "name") : null;

            if (name == null) {
                scanner.copyUntilDelimiter(OutputStream.nullOutputStream()); // not a part of a form
                continue;
            }

            if (++count > MAX_PARTS) {
                throw new IllegalArgumentException("the form has more than " + MAX_PARTS + " parts");
            }

            final var fileName = HeaderParameters.fileName(disposition);

            try (var content = new Content(fileName == null ? Long.MAX_VALUE : memoryThreshold)) {
                final var decoder = decoder(headers.first("Content-Transfer-Encoding"), content);
                scanner.copyUntilDelimiter(decoder);
                decoder.flush();
                parts.computeIfAbsent(name, k -> new ArrayList<>(1))
                        .add(new Part(name, fileName, headers, content.file == null ? content.memory.toByteArray() : null, content.file));
            }
        }

        scanner.drain(); // the epilogue
    }

    private static OutputStream decoder(final String encoding, final OutputStream out) {
        return switch (encoding == null ? "" : encoding.strip().toLowerCase(java.util.Locale.ROOT)) {
            case "base64" -> new Base64Output(out);
            case "quoted-printable" -> new QuotedPrintableOutput(out);
            default -> out;
        };
    }

    /** A field or a file of the form. */
    public static final class Part {
        private final String name;
        private final String fileName;
        private final Headers headers;
        private final byte[] content;
        private final Path file;

        private Part(final String name, final String fileName, final Headers headers, final byte[] content, final Path file) {
            this.name = name;
            this.fileName = fileName;
            this.headers = headers;
            this.content = content;
            this.file = file;
        }

        /** @return the name of the field */
        public String name() {
            return name;
        }

        /** @return the name of the file, or null if this is a field */
        public String fileName() {
            return fileName;
        }

        /** @return whether this is a file */
        public boolean isFile() {
            return fileName != null;
        }

        /** @return the headers of the part, such as {@code Content-Type} */
        public Headers headers() {
            return headers;
        }

        /**
         * @return the size in bytes
         * @throws IOException if the temporary file cannot be read
         */
        public long size() throws IOException {
            return file == null ? content.length : Files.size(file);
        }

        /**
         * @return the content, to be read once
         * @throws IOException if the temporary file cannot be opened
         */
        public InputStream stream() throws IOException {
            return file == null ? new ByteArrayInputStream(content) : Files.newInputStream(file);
        }

        /**
         * @return the whole content
         * @throws IOException if the temporary file cannot be read
         */
        public byte[] bytes() throws IOException {
            return file == null ? content.clone() : Files.readAllBytes(file);
        }

        /**
         * @return the content as text, in the charset of the part or in UTF-8
         * @throws IOException              if the temporary file cannot be read
         * @throws IllegalArgumentException if the charset of the part is unknown
         */
        public String text() throws IOException {
            final var charset = HeaderParameters.get(headers.first("Content-Type"), "charset");
            return new String(file == null ? content : Files.readAllBytes(file),
                    charset == null ? StandardCharsets.UTF_8 : Charset.forName(charset));
        }
    }

    /** Where the content of a part goes: in memory, then to a file past the threshold. */
    private final class Content extends OutputStream {
        private final long threshold;
        private final ByteArrayOutputStream memory = new ByteArrayOutputStream();
        private Path file;
        private OutputStream disk;

        Content(final long threshold) {
            this.threshold = threshold;
        }

        @Override
        public void write(final int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(final byte[] bytes, final int from, final int length) throws IOException {
            if (disk == null && (long) memory.size() + length > threshold) {
                file = Files.createTempFile("restheart", "upload");
                files.add(file);
                disk = Files.newOutputStream(file);
                memory.writeTo(disk);
            }

            (disk == null ? memory : disk).write(bytes, from, length);
        }

        @Override
        public void close() throws IOException {
            if (disk != null) {
                disk.close();
            }
        }
    }

    /** Reads the body, one delimiter at a time. */
    private static final class Scanner {
        private final InputStream in;
        private final byte[] delimiter;
        // the first boundary has no line before it: this end of line stands for it
        private final byte[] buffer = new byte[16 * 1024];
        private int from = 0;
        private int to = 2;

        Scanner(final InputStream in, final String boundary) {
            this.in = in;
            this.delimiter = ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
            this.buffer[0] = '\r';
            this.buffer[1] = '\n';

            if (delimiter.length > buffer.length / 2) {
                throw new IllegalArgumentException("the boundary is too long");
            }
        }

        /** @return whether there is something to read after making room and reading once */
        private boolean fill() throws IOException {
            System.arraycopy(buffer, from, buffer, 0, to - from);
            to -= from;
            from = 0;
            final int read = in.read(buffer, to, buffer.length - to);
            to += Math.max(read, 0);
            return read >= 0;
        }

        private int read() throws IOException {
            while (from == to) {
                if (!fill()) {
                    throw incomplete();
                }
            }
            return buffer[from++] & 0xff;
        }

        void copyUntilDelimiter(final OutputStream out) throws IOException {
            while (true) {
                int i = from;
                final int last = to - delimiter.length;

                for (; i <= last; i++) {
                    if (buffer[i] == '\r' && java.util.Arrays.equals(buffer, i, i + delimiter.length, delimiter, 0, delimiter.length)) {
                        out.write(buffer, from, i - from);
                        from = i + delimiter.length;
                        return;
                    }
                }

                // what is left could be the beginning of the delimiter
                if (i > from) {
                    out.write(buffer, from, i - from);
                    from = i;
                }

                if (!fill()) {
                    throw incomplete();
                }
            }
        }

        /** @return whether the delimiter just read begins a part, or ends the form */
        boolean nextPart() throws IOException {
            int b = read();

            if (b == '-') {
                if (read() != '-') {
                    throw malformed();
                }
                return false;
            }

            while (b == ' ' || b == '\t') {
                b = read();
            }

            if (b != '\r' || read() != '\n') {
                throw malformed();
            }

            return true;
        }

        Headers headers() throws IOException {
            final var headers = new SimpleHeaders();
            int size = 0;

            while (true) {
                final var line = new ByteArrayOutputStream(80);

                for (int b = read(); b != '\n'; b = read()) {
                    if (++size > MAX_HEADERS_SIZE) {
                        throw new IllegalArgumentException("the headers of a part of the form are too large");
                    }
                    line.write(b);
                }

                final var header = line.toString(StandardCharsets.UTF_8).stripTrailing();

                if (header.isEmpty()) {
                    return headers;
                }

                final int colon = header.indexOf(':');

                if (colon <= 0) {
                    throw malformed();
                }

                headers.add(header.substring(0, colon).strip(), header.substring(colon + 1).strip());
            }
        }

        void drain() throws IOException {
            from = 0;
            to = 0;
            in.transferTo(OutputStream.nullOutputStream());
        }

        private static IllegalArgumentException incomplete() {
            return new IllegalArgumentException("incomplete multipart body");
        }

        private static IllegalArgumentException malformed() {
            return new IllegalArgumentException("malformed multipart body");
        }
    }

    /** Decodes what is written to it, ignoring the ends of line. */
    private static final class Base64Output extends OutputStream {
        private final OutputStream out;
        private final byte[] group = new byte[4];
        private int size;

        Base64Output(final OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(final int b) throws IOException {
            if (b == '\r' || b == '\n' || b == ' ' || b == '\t') {
                return;
            }

            group[size++] = (byte) b;

            if (size == group.length) {
                size = 0;
                out.write(Base64.getDecoder().decode(group));
            }
        }

        @Override
        public void flush() throws IOException {
            if (size > 0) { // the padding is missing
                out.write(Base64.getDecoder().decode(java.util.Arrays.copyOf(group, size)));
                size = 0;
            }
        }
    }

    /** Decodes what is written to it: {@code =41} is a byte, {@code =} at the end of a line joins it to the next. */
    private static final class QuotedPrintableOutput extends OutputStream {
        private final OutputStream out;
        private boolean escaped;
        private int first = -1;

        QuotedPrintableOutput(final OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(final int b) throws IOException {
            if (!escaped) {
                if (b == '=') {
                    escaped = true;
                } else {
                    out.write(b);
                }
            } else if (first < 0 && b == '\r') {
                return;
            } else if (first < 0 && b == '\n') {
                escaped = false;
            } else {
                final int digit = Character.digit(b, 16);

                if (digit < 0) {
                    throw new IllegalArgumentException("malformed quoted-printable content");
                }

                if (first < 0) {
                    first = digit;
                } else {
                    out.write(first << 4 | digit);
                    first = -1;
                    escaped = false;
                }
            }
        }
    }
}
