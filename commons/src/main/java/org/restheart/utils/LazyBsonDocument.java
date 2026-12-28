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

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import org.bson.BsonBinaryReader;
import org.bson.BsonBinaryWriter;
import org.bson.BsonDocument;
import org.bson.BsonReader;
import org.bson.BsonValue;
import org.bson.BsonWriter;
import org.bson.codecs.BsonDocumentCodec;
import org.bson.codecs.Codec;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.EncoderContext;
import org.bson.io.BasicOutputBuffer;

/**
 * A document as MongoDB sent it: its bytes, and nothing else until someone looks inside.
 *
 * <p>The driver turns each document it receives into a map with an object for each value. Most documents
 * that RESTHeart reads are only written to the response as JSON, and for those the map is built to be
 * walked once and thrown away. This document keeps the bytes: RESTHeart writes the JSON from them, and
 * the map is built, once, the first time a field is read or changed. From then on it is an ordinary
 * {@link BsonDocument}, that can be changed as any other.</p>
 *
 * <p>For the code that uses it, it is a BsonDocument like any other: every method gives what it would give on
 * the document the driver builds.</p>
 */
public final class LazyBsonDocument extends BsonDocument {
    private static final long serialVersionUID = 1L;
    private static final BsonDocumentCodec TREE = new BsonDocumentCodec();

    private final transient byte[] bytes;
    private final transient int offset;
    private final transient int length;
    /** the document as a map, null until someone looks inside */
    private transient volatile BsonDocument document;

    /**
     * @param bytes the array that holds the document in BSON; it is not copied and must not be changed
     * @param offset where the document starts
     * @param length how many bytes it is
     */
    public LazyBsonDocument(final byte[] bytes, final int offset, final int length) {
        super(0);
        this.bytes = bytes;
        this.offset = offset;
        this.length = length;
    }

    /** @return true while no one has looked inside: the bytes are still the document */
    boolean untouched() {
        return document == null;
    }

    byte[] bytes() {
        return bytes;
    }

    int offset() {
        return offset;
    }

    /** @return the document as a map, built from the bytes the first time */
    private BsonDocument document() {
        var ret = document;
        if (ret == null) {
            synchronized (this) {
                ret = document;
                if (ret == null) {
                    try (var reader = new BsonBinaryReader(ByteBuffer.wrap(bytes, offset, length))) {
                        ret = TREE.decode(reader, DecoderContext.builder().build());
                    }
                    document = ret;
                }
            }
        }
        return ret;
    }

    // the methods of BsonDocument that use its map: all the others are built on these

    @Override
    public int size() {
        return document().size();
    }

    @Override
    public boolean isEmpty() {
        // an empty document is its length and the byte that ends it
        return untouched() ? length <= 5 : document().isEmpty();
    }

    @Override
    public boolean containsKey(final Object key) {
        return untouched() && absent(key) ? false : document().containsKey(key);
    }

    @Override
    public boolean containsValue(final Object value) {
        return document().containsValue(value);
    }

    @Override
    public BsonValue get(final Object key) {
        // a field that is not there is the usual answer to code that checks each document for a special one:
        // that is read from the bytes. A field that is there is given from the map, so that changing it
        // changes the document.
        return untouched() && absent(key) ? null : document().get(key);
    }

    /**
     * Looks for a field among those of the document, in the bytes: for each field a byte for the type, the name
     * ended by a zero and the value, that is skipped.
     *
     * @return true if the document has no field with this name; false if it has it, or if it cannot be said
     * from the bytes
     */
    private boolean absent(final Object key) {
        if (!(key instanceof String name)) {
            // the names of the fields are strings
            return true;
        }
        final int n = name.length();
        final var b = bytes;
        int p = offset + 4;
        final int end = offset + length - 1;
        while (p < end) {
            final int type = b[p++] & 0xff;
            int i = 0;
            boolean same = true;
            while (b[p] != 0) {
                if (b[p] < 0) {
                    // a name that is not ASCII: left to the map
                    return false;
                }
                same = same && i < n && name.charAt(i) == b[p];
                i++;
                p++;
            }
            if (same && i == n) {
                return false;
            }
            p = skip(type, b, p + 1);
        }
        return true;
    }

    private static int int32(final byte[] b, final int p) {
        return (b[p] & 0xff) | (b[p + 1] & 0xff) << 8 | (b[p + 2] & 0xff) << 16 | (b[p + 3] & 0xff) << 24;
    }

    /**
     * @param type the type of a value
     * @param b the bytes
     * @param p where the value starts
     * @return the position after the value
     */
    static int skip(final int type, final byte[] b, final int p) {
        return switch (type) {
            case 0x01, 0x09, 0x11, 0x12 -> p + 8; // double, date, timestamp, long
            case 0x02, 0x0d, 0x0e -> p + 4 + int32(b, p); // string, JavaScript, symbol
            case 0x03, 0x04, 0x0f -> p + int32(b, p); // document, array, JavaScript with scope: the size comes first
            case 0x05 -> p + 4 + 1 + int32(b, p); // binary: length, subtype, bytes
            case 0x06, 0x0a, 0xff, 0x7f -> p; // undefined, null, min key, max key
            case 0x07 -> p + 12; // ObjectId
            case 0x08 -> p + 1; // boolean
            case 0x0b -> { // regular expression: two strings ended by a zero
                int q = p;
                for (int zeros = 0; zeros < 2; q++) {
                    if (b[q] == 0) {
                        zeros++;
                    }
                }
                yield q;
            }
            case 0x0c -> p + 4 + int32(b, p) + 12; // pointer: a string and an ObjectId
            case 0x10 -> p + 4; // int
            case 0x13 -> p + 16; // decimal
            default -> throw new org.bson.BsonSerializationException("unknown BSON type " + type);
        };
    }

    @Override
    public BsonValue put(final String key, final BsonValue value) {
        return document().put(key, value);
    }

    @Override
    public BsonValue remove(final Object key) {
        return document().remove(key);
    }

    @Override
    public void clear() {
        document().clear();
    }

    @Override
    public Set<String> keySet() {
        return document().keySet();
    }

    @Override
    public Collection<BsonValue> values() {
        return document().values();
    }

    @Override
    public Set<Map.Entry<String, BsonValue>> entrySet() {
        return document().entrySet();
    }

    @Override
    public BsonDocument clone() {
        return document().clone();
    }

    /** @return an ordinary document: a serialized document does not carry this class */
    private Object writeReplace() {
        return document().clone();
    }

    /**
     * Reads a document from MongoDB by copying its bytes, and writes it back as bytes if no one changed it.
     */
    public static final class LazyCodec implements Codec<LazyBsonDocument> {
        @Override
        public LazyBsonDocument decode(final BsonReader reader, final DecoderContext decoderContext) {
            int size = 256;
            if (reader instanceof BsonBinaryReader binary) {
                // the size of the document is its first four bytes: the array is made of that size
                final var input = binary.getBsonInput();
                final var mark = input.getMark(4);
                size = input.readInt32();
                mark.reset();
            }
            try (var buffer = new BasicOutputBuffer(size); var writer = new BsonBinaryWriter(buffer)) {
                writer.pipe(reader);
                return new LazyBsonDocument(buffer.getInternalBuffer(), 0, buffer.getPosition());
            }
        }

        @Override
        public void encode(final BsonWriter writer, final LazyBsonDocument value, final EncoderContext encoderContext) {
            if (value.untouched()) {
                try (var reader = new BsonBinaryReader(ByteBuffer.wrap(value.bytes, value.offset, value.length))) {
                    writer.pipe(reader);
                }
            } else {
                TREE.encode(writer, value.document(), encoderContext);
            }
        }

        @Override
        public Class<LazyBsonDocument> getEncoderClass() {
            return LazyBsonDocument.class;
        }
    }
}
