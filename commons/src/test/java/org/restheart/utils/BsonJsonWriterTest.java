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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.bson.BsonArray;
import org.bson.BsonBinary;
import org.bson.BsonBoolean;
import org.bson.BsonDateTime;
import org.bson.BsonDbPointer;
import org.bson.BsonDecimal128;
import org.bson.BsonDocument;
import org.bson.BsonDouble;
import org.bson.BsonInt32;
import org.bson.BsonInt64;
import org.bson.BsonJavaScript;
import org.bson.BsonJavaScriptWithScope;
import org.bson.BsonMaxKey;
import org.bson.BsonMinKey;
import org.bson.BsonNull;
import org.bson.BsonObjectId;
import org.bson.BsonRegularExpression;
import org.bson.BsonString;
import org.bson.BsonSymbol;
import org.bson.BsonTimestamp;
import org.bson.BsonUndefined;
import org.bson.BsonValue;
import org.bson.RawBsonDocument;
import org.bson.json.JsonMode;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.restheart.exchange.BufferedResponseBody;

/**
 * The JSON that RESTHeart writes into a response is, character by character, the one the JsonWriter of the
 * MongoDB driver writes: each case here writes a value both ways and compares.
 */
public class BsonJsonWriterTest {
    private static final JsonMode[] MODES = {null, JsonMode.RELAXED, JsonMode.EXTENDED, JsonMode.SHELL};

    private static String written(final BsonValue value, final JsonMode mode) throws IOException {
        final var body = new BufferedResponseBody();
        BsonUtils.toJson(value, mode, body);
        return body.toUtf8String();
    }

    private static void same(final BsonValue value) throws IOException {
        for (final var mode : MODES) {
            assertEquals(BsonUtils.toJson(value, mode), written(value, mode), () -> "mode " + mode);
        }
        sameFromBytes(value);
    }

    /** @return the document as MongoDB would send it: its bytes, with no one having looked inside */
    static LazyBsonDocument bytesOf(final BsonDocument document) {
        final var buffer = new org.bson.io.BasicOutputBuffer();
        new org.bson.codecs.BsonDocumentCodec().encode(new org.bson.BsonBinaryWriter(buffer), document, org.bson.codecs.EncoderContext.builder().build());
        // not at the start of the array, to check that the offset is honoured
        final var bytes = new byte[buffer.getPosition() + 3];
        System.arraycopy(buffer.getInternalBuffer(), 0, bytes, 3, buffer.getPosition());
        return new LazyBsonDocument(bytes, 3, buffer.getPosition());
    }

    /**
     * The same value with its documents still in bytes: the JSON written from the bytes is the one the driver
     * writes for the document it builds from them.
     */
    private static void sameFromBytes(final BsonValue value) throws IOException {
        final BsonValue lazy;
        final BsonValue tree;
        if (value.isDocument()) {
            lazy = bytesOf(value.asDocument());
            tree = new BsonDocument(bytesOf(value.asDocument()).entrySet().stream().map(e -> new org.bson.BsonElement(e.getKey(), e.getValue())).toList());
        } else if (value.isArray()) {
            final var lazyItems = new BsonArray();
            final var treeItems = new BsonArray();
            for (final var item : value.asArray()) {
                if (item.isDocument()) {
                    lazyItems.add(bytesOf(item.asDocument()));
                    treeItems.add(bytesOf(item.asDocument()).clone());
                } else {
                    lazyItems.add(item);
                    treeItems.add(item);
                }
            }
            lazy = lazyItems;
            tree = treeItems;
        } else {
            return;
        }
        for (final var mode : MODES) {
            assertEquals(BsonUtils.toJson(tree, mode), written(lazy, mode), () -> "from the bytes, mode " + mode);
        }
        if (value.isDocument()) {
            // in the modes that RESTHeart writes by itself the map is not built; in the others the driver builds it
            final var fresh = bytesOf(value.asDocument());
            written(fresh, null);
            written(fresh, JsonMode.RELAXED);
            org.junit.jupiter.api.Assertions.assertTrue(fresh.untouched(), "writing the JSON does not build the map");
        }
    }

    private static BsonDocument doc(final String name, final BsonValue value) {
        return new BsonDocument(name, value);
    }

    @Test
    public void emptyAndNested() throws IOException {
        same(new BsonDocument());
        same(new BsonArray());
        same(doc("a", new BsonDocument()));
        same(doc("a", new BsonArray()));
        same(new BsonArray(List.of(new BsonDocument(), new BsonArray(), new BsonArray(List.of(new BsonArray())))));
        same(doc("a", new BsonInt32(1)).append("b", doc("c", new BsonArray(List.of(new BsonInt32(1), new BsonString("x"), BsonNull.VALUE)))).append("d", BsonBoolean.TRUE));
        same(new BsonArray(List.of(new BsonInt32(1), new BsonInt32(2), doc("k", BsonBoolean.FALSE))));
    }

    @Test
    public void everyType() throws IOException {
        final var all = new BsonDocument()
                .append("string", new BsonString("text"))
                .append("int32", new BsonInt32(42))
                .append("int64", new BsonInt64(42L))
                .append("double", new BsonDouble(1.5))
                .append("decimal", new BsonDecimal128(Decimal128.parse("12345.6789")))
                .append("true", BsonBoolean.TRUE)
                .append("false", BsonBoolean.FALSE)
                .append("null", BsonNull.VALUE)
                .append("oid", new BsonObjectId(new ObjectId("507f1f77bcf86cd799439011")))
                .append("date", new BsonDateTime(1_700_000_000_123L))
                .append("timestamp", new BsonTimestamp(1_700_000_000, 7))
                .append("binary", new BsonBinary(new byte[] {1, 2, 3, (byte) 0xff}))
                .append("uuid", new BsonBinary(java.util.UUID.fromString("123e4567-e89b-12d3-a456-426614174000")))
                .append("regex", new BsonRegularExpression("^a.*b$", "i"))
                .append("javascript", new BsonJavaScript("function() { return 1; }"))
                .append("scoped", new BsonJavaScriptWithScope("x", doc("x", new BsonInt32(1))))
                .append("symbol", new BsonSymbol("sym"))
                .append("pointer", new BsonDbPointer("db.coll", new ObjectId("507f1f77bcf86cd799439011")))
                .append("undefined", new BsonUndefined())
                .append("min", new BsonMinKey())
                .append("max", new BsonMaxKey());
        same(all);
        same(new BsonArray(new ArrayList<>(all.values())));
        same(RawBsonDocument.parse(all.toJson()));
    }

    @Test
    public void numbers() throws IOException {
        for (final int n : new int[] {0, 1, -1, 9, 10, 99, 100, 12345, -12345, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            same(doc("n", new BsonInt32(n)));
        }
        for (final long n : new long[] {0, 1, -1, 10, 1_000_000_000_000L, -1_000_000_000_000L, Long.MAX_VALUE, Long.MIN_VALUE, Integer.MAX_VALUE + 1L, 1L << 53, (1L << 53) + 1}) {
            same(doc("n", new BsonInt64(n)));
        }
        for (final double d : new double[] {0.0, -0.0, 1.0, -1.0, 0.1, 1.5, 1e21, 1e-7, 123456789.123, Double.MAX_VALUE, Double.MIN_VALUE, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 100.0, 1e7, 12345678.9}) {
            same(doc("n", new BsonDouble(d)));
        }
    }

    @Test
    public void dates() throws IOException {
        for (final long t : new long[] {0, 1, -1, 1_700_000_000_123L, -62_135_596_800_000L, 253_402_300_799_999L, 253_402_300_800_000L, Long.MAX_VALUE, Long.MIN_VALUE, 1_700_000_000_000L}) {
            same(doc("d", new BsonDateTime(t)));
            same(new BsonArray(List.of(new BsonDateTime(t))));
        }
    }

    @Test
    public void everyCharacter_inAValueAndInAName() throws IOException {
        // all the characters, 64 at a time, each between two letters
        for (int from = 0; from < 0x10000; from += 64) {
            final var sb = new StringBuilder();
            for (int c = from; c < from + 64; c++) {
                sb.append('a').append((char) c);
            }
            final var s = sb.append('z').toString();
            same(doc("v", new BsonString(s)));
            // a name cannot hold the character 0
            same(doc(s.replace('\0', '0'), new BsonInt32(1)));
        }
        same(doc("pair", new BsonString("smile \uD83D\uDE00 end")));
        same(doc("lone", new BsonString("\uD83D")));
        same(doc("", new BsonString("")));
    }

    @Test
    public void stringsAndDocumentsLongerThanTheArrays() throws IOException {
        for (final int length : new int[] {4090, 4094, 4095, 4096, 4097, 5000, 8191, 8192, 8193, 70_000, 200_000}) {
            same(doc("s", new BsonString("x".repeat(length))));
            same(doc("s", new BsonString("\u00e8".repeat(length))));
            same(doc("s", new BsonString("\u20ac\"\n".repeat(length / 3))));
            same(doc("x".repeat(length), new BsonInt32(1)));
        }
        // every position of the end of an array, with what is written with one check of the room
        for (int pad = 850; pad < 4200; pad += pad == 1100 ? 900 : pad == 2150 ? 1850 : 1) {
            same(new BsonDocument("p", new BsonString("p".repeat(pad)))
                    .append("n", new BsonInt64(Long.MIN_VALUE + 1))
                    .append("e", new BsonString("\u0001\u20ac\"è"))
                    .append("o", new BsonObjectId(new ObjectId("507f1f77bcf86cd799439011")))
                    .append("d", new BsonDateTime(1_700_000_000_123L))
                    .append("f", new BsonDouble(1234.5678))
                    .append("t", BsonBoolean.TRUE)
                    .append("z", BsonNull.VALUE)
                    .append("a", new BsonArray(List.of(new BsonInt32(-1), new BsonDocument()))));
        }
        // arrays whose items are alike, and arrays whose first item is much smaller or much larger than the others
        for (final int count : new int[] {2, 3, 20, 100, 1000}) {
            for (final int firstLength : new int[] {0, 10, 230, 2000, 100_000}) {
                for (final int otherLength : new int[] {0, 10, 230, 2000, 9000}) {
                    final var items = new BsonArray();
                    items.add(doc("t", new BsonString("f".repeat(firstLength))));
                    for (int i = 1; i < count; i++) {
                        items.add(doc("t", new BsonString("o".repeat(otherLength))).append("n", new BsonInt32(i)));
                    }
                    same(items);
                }
            }
        }
        final var many = new BsonArray();
        for (int i = 0; i < 20_000; i++) {
            many.add(doc("_id", new BsonInt32(i)).append("name", new BsonString("document " + i)).append("tags", new BsonArray(List.of(new BsonString("a"), new BsonString("b")))));
        }
        same(many);
    }

    private static BsonValue random(final Random r, final int depth) {
        final int kind = r.nextInt(depth > 3 ? 9 : 12);
        return switch (kind) {
            case 0 -> new BsonInt32(r.nextInt());
            case 1 -> new BsonInt64(r.nextLong());
            case 2 -> new BsonDouble(r.nextBoolean() ? r.nextDouble() : Double.longBitsToDouble(r.nextLong()));
            case 3 -> BsonBoolean.valueOf(r.nextBoolean());
            case 4 -> BsonNull.VALUE;
            case 5 -> new BsonObjectId(new ObjectId());
            case 6 -> new BsonDateTime(r.nextLong() >> r.nextInt(40));
            case 7 -> new BsonString(text(r));
            case 8 -> new BsonTimestamp(r.nextLong());
            case 9, 10 -> {
                final var d = new BsonDocument();
                for (int i = r.nextInt(6); i > 0; i--) {
                    d.append(text(r).replace('\0', '0'), random(r, depth + 1));
                }
                yield d;
            }
            default -> {
                final var a = new BsonArray();
                for (int i = r.nextInt(6); i > 0; i--) {
                    a.add(random(r, depth + 1));
                }
                yield a;
            }
        };
    }

    private static String text(final Random r) {
        final var sb = new StringBuilder();
        for (int i = r.nextInt(40); i > 0; i--) {
            sb.append(switch (r.nextInt(6)) {
                case 0 -> (char) r.nextInt(0x10000);
                case 1 -> (char) r.nextInt(0x100);
                case 2 -> "\"\\\n\r\t\b\f/'".charAt(r.nextInt(9));
                default -> (char) ('a' + r.nextInt(26));
            });
        }
        return sb.toString();
    }

    @Test
    public void randomDocumentsAndArrays() throws IOException {
        final var r = new Random(20261228);
        for (int i = 0; i < 3000; i++) {
            final var d = new BsonDocument();
            for (int k = r.nextInt(12); k > 0; k--) {
                d.append(text(r).replace('\0', '0'), random(r, 0));
            }
            same(d);
            same(new BsonArray(new ArrayList<>(d.values())));
        }
    }

    @Test
    public void aValueThatIsNotADocumentNorAnArray_andNull() throws IOException {
        same(new BsonString("text"));
        same(new BsonInt32(7));
        assertEquals("", written(null, null));
    }
}
