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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.List;
import org.bson.BsonArray;
import org.bson.BsonBinaryReader;
import org.bson.BsonBinaryWriter;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonString;
import org.bson.codecs.BsonDocumentCodec;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.EncoderContext;
import org.bson.io.BasicOutputBuffer;
import org.junit.jupiter.api.Test;

/** A document still in bytes behaves as the document the driver builds from them. */
public class LazyBsonDocumentTest {
    private static BsonDocument sample() {
        return new BsonDocument("_id", new BsonInt32(1))
                .append("name", new BsonString("alice"))
                .append("tags", new BsonArray(List.of(new BsonString("a"), new BsonString("b"))))
                .append("address", new BsonDocument("city", new BsonString("Milano")));
    }

    private static byte[] encoded(final BsonDocument document) {
        final var buffer = new BasicOutputBuffer();
        new BsonDocumentCodec().encode(new BsonBinaryWriter(buffer), document, EncoderContext.builder().build());
        return buffer.toByteArray();
    }

    @Test
    public void itIsEqualToTheDocumentOfTheDriver_inEveryRead() {
        final var tree = sample();
        final var lazy = BsonJsonWriterTest.bytesOf(tree);
        assertTrue(lazy.untouched());
        assertFalse(lazy.isEmpty());
        assertTrue(lazy.untouched(), "asking whether it is empty does not build the map");

        assertEquals(tree, lazy);
        assertEquals(lazy, tree);
        assertEquals(tree.hashCode(), lazy.hashCode());
        assertEquals(tree.size(), lazy.size());
        assertEquals(tree.keySet(), lazy.keySet());
        assertEquals(List.copyOf(tree.values()), List.copyOf(lazy.values()));
        assertEquals(tree.entrySet(), lazy.entrySet());
        assertEquals("_id", lazy.getFirstKey());
        assertEquals(tree.toJson(), lazy.toJson());
        assertEquals(tree.toString(), lazy.toString());
        assertEquals("alice", lazy.getString("name").getValue());
        assertEquals("Milano", lazy.getDocument("address").getString("city").getValue());
        assertEquals(new BsonString("x"), lazy.getString("missing", new BsonString("x")));
        assertTrue(lazy.containsKey("tags"));
        assertFalse(lazy.containsKey("nope"));
        assertTrue(lazy.containsValue(new BsonString("alice")));
        assertTrue(lazy.isDocument());
        assertNull(lazy.get("nope"));
        assertEquals(tree, lazy.clone());
        assertTrue(BsonJsonWriterTest.bytesOf(new BsonDocument()).isEmpty());
    }

    @Test
    public void itCanBeChangedAsAnyDocument() {
        final var tree = sample();
        final var lazy = BsonJsonWriterTest.bytesOf(tree);

        lazy.put("age", new BsonInt32(30));
        tree.put("age", new BsonInt32(30));
        lazy.remove("tags");
        tree.remove("tags");
        lazy.append("x", new BsonInt32(1)).putAll(new BsonDocument("y", new BsonInt32(2)));
        tree.append("x", new BsonInt32(1)).putAll(new BsonDocument("y", new BsonInt32(2)));
        // a nested document that is changed changes the document
        lazy.getDocument("address").put("zip", new BsonString("20100"));
        tree.getDocument("address").put("zip", new BsonString("20100"));
        lazy.keySet().remove("name");
        tree.keySet().remove("name");

        assertFalse(lazy.untouched());
        assertEquals(tree, lazy);
        assertEquals(tree.toJson(), lazy.toJson());
        assertEquals(tree.toJson(), BsonUtils.toJson(lazy));

        lazy.clear();
        assertTrue(lazy.isEmpty());
        assertEquals(0, lazy.size());
    }

    @Test
    public void theCodecCopiesTheBytes_andWritesThemBackUnlessTheDocumentWasChanged() {
        final var codec = new LazyBsonDocument.LazyCodec();
        final var bytes = encoded(sample());

        final var lazy = codec.decode(new BsonBinaryReader(ByteBuffer.wrap(bytes)), DecoderContext.builder().build());
        assertTrue(lazy.untouched());
        assertEquals(sample(), lazy.clone());

        final var untouched = codec.decode(new BsonBinaryReader(ByteBuffer.wrap(bytes)), DecoderContext.builder().build());
        var out = new BasicOutputBuffer();
        codec.encode(new BsonBinaryWriter(out), untouched, EncoderContext.builder().build());
        assertArrayEquals(bytes, out.toByteArray());
        assertTrue(untouched.untouched());

        untouched.put("age", new BsonInt32(30));
        out = new BasicOutputBuffer();
        codec.encode(new BsonBinaryWriter(out), untouched, EncoderContext.builder().build());
        assertArrayEquals(encoded(sample().append("age", new BsonInt32(30))), out.toByteArray());
    }

    @Test
    public void aFieldThatIsNotThereIsAnsweredFromTheBytes_withEveryTypeToSkip() {
        final var all = new BsonDocument()
                .append("string", new BsonString("text"))
                .append("int32", new BsonInt32(42))
                .append("int64", new org.bson.BsonInt64(42L))
                .append("double", new org.bson.BsonDouble(1.5))
                .append("decimal", new org.bson.BsonDecimal128(org.bson.types.Decimal128.parse("1.5")))
                .append("true", org.bson.BsonBoolean.TRUE)
                .append("null", org.bson.BsonNull.VALUE)
                .append("oid", new org.bson.BsonObjectId(new org.bson.types.ObjectId()))
                .append("date", new org.bson.BsonDateTime(1L))
                .append("timestamp", new org.bson.BsonTimestamp(1, 7))
                .append("binary", new org.bson.BsonBinary(new byte[] {1, 2, 3}))
                .append("regex", new org.bson.BsonRegularExpression("^a$", "i"))
                .append("javascript", new org.bson.BsonJavaScript("x"))
                .append("scoped", new org.bson.BsonJavaScriptWithScope("x", new BsonDocument("x", new BsonInt32(1))))
                .append("symbol", new org.bson.BsonSymbol("sym"))
                .append("pointer", new org.bson.BsonDbPointer("db.coll", new org.bson.types.ObjectId()))
                .append("undefined", new org.bson.BsonUndefined())
                .append("min", new org.bson.BsonMinKey())
                .append("max", new org.bson.BsonMaxKey())
                .append("doc", new BsonDocument("inner", new BsonInt32(1)))
                .append("array", new BsonArray(List.of(new BsonInt32(1))))
                .append("last", new BsonInt32(9));
        final var lazy = BsonJsonWriterTest.bytesOf(all);

        for (final var missing : List.of("aggrs", "", "las", "lastt", "inner", "0", "strin", "_id", "nome città")) {
            assertNull(lazy.get(missing), missing);
            assertFalse(lazy.containsKey(missing), missing);
        }
        assertNull(lazy.get(42));
        assertTrue(lazy.untouched(), "none of these built the map");

        // a field that is there is given as the driver gives it, each one
        for (final var name : all.keySet()) {
            final var each = BsonJsonWriterTest.bytesOf(all);
            assertTrue(each.containsKey(name), name);
            assertEquals(all.get(name), each.get(name), name);
        }

        // a name that is not ASCII is left to the map, and found
        final var accented = BsonJsonWriterTest.bytesOf(new BsonDocument("città", new BsonInt32(1)));
        assertNull(accented.get("citta"));
        assertEquals(new BsonInt32(1), accented.get("città"));
    }
}
