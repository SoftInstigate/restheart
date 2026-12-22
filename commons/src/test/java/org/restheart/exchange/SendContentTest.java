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
package org.restheart.exchange;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.bson.BsonArray;
import org.bson.BsonBinary;
import org.bson.BsonDateTime;
import org.bson.BsonDecimal128;
import org.bson.BsonDocument;
import org.bson.BsonDouble;
import org.bson.BsonInt32;
import org.bson.BsonInt64;
import org.bson.BsonNull;
import org.bson.BsonObjectId;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.bson.json.JsonMode;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.Test;
import org.restheart.http.Utf8Writer;
import org.restheart.utils.BsonUtils;

import com.google.gson.JsonParser;

import io.undertow.server.HttpServerExchange;

/**
 * The responses write their content straight into the body, with no String in between. The bytes
 * written must be exactly those of the String that each type returned before: the UTF-8 of
 * {@link BsonUtils#toJson(BsonValue, JsonMode)}, of {@code JsonElement.toString()}, of the string
 * itself.
 */
class SendContentTest {
    /** Texts that cross the edges of UTF-8 and of the regions the writer fills. */
    private static final List<String> TEXTS = List.of("", "plain ascii", "città è perché", "日本語のテキスト", "emoji 😀 and 🇮🇹",
        "high surrogate at the end \uD83D", "\uDE00 low surrogate alone", "high then letter \uD83Dx", "mixed \u0000 \u007F \u0080 \u07FF \u0800 \uFFFF",
        "a".repeat(4095) + "è", "a".repeat(4094) + "😀", "è".repeat(5000), "😀".repeat(3000) + "z");

    private static byte[] written(String text) throws Exception {
        var body = new BufferedResponseBody();
        try (var writer = new Utf8Writer(body)) {
            writer.write(text);
        }
        return body.toUtf8String().getBytes(StandardCharsets.UTF_8).length == 0 ? bytes(body) : bytes(body);
    }

    private static byte[] bytes(BufferedResponseBody body) {
        var ret = new byte[(int) body.size()];
        int pos = 0;
        for (var b : body.buffers()) {
            int n = b.remaining();
            b.get(ret, pos, n);
            pos += n;
        }
        return ret;
    }

    @Test
    void textIsEncodedAsStringGetBytesDoes() throws Exception {
        for (var text : TEXTS) {
            assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), written(text), "UTF-8 of " + text.substring(0, Math.min(30, text.length())));
        }
        // char by char too, so that a surrogate pair is split across two calls
        for (var text : TEXTS) {
            var body = new BufferedResponseBody();
            try (var writer = new Utf8Writer(body)) {
                for (char c : text.toCharArray()) {
                    writer.write(c);
                }
            }
            assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), bytes(body), "char by char");
        }
    }

    private static List<BsonValue> values() {
        var big = new BsonArray();
        for (int i = 0; i < 2000; i++) {
            big.add(new BsonDocument("i", new BsonInt32(i)).append("s", new BsonString("città " + i)).append("e", new BsonString("😀")));
        }
        var ret = new ArrayList<BsonValue>();
        ret.add(new BsonDocument());
        ret.add(new BsonDocument("a", new BsonInt32(1)).append("b", new BsonString("è \"quoted\" \\ \n")).append("c", BsonNull.VALUE));
        ret.add(new BsonDocument("d", new BsonDateTime(1_700_000_000_000L)).append("o", new BsonObjectId(new org.bson.types.ObjectId("5f1a2b3c4d5e6f7a8b9c0d1e"))));
        ret.add(new BsonDocument("l", new BsonInt64(1L << 40)).append("x", new BsonDouble(3.25)).append("m", new BsonDecimal128(Decimal128.parse("1.10"))));
        ret.add(new BsonDocument("bin", new BsonBinary(new byte[] {1, 2, 3})).append("nested", new BsonDocument("arr", new BsonArray(List.of(new BsonInt32(1), new BsonString("z"))))));
        ret.add(new BsonArray());
        ret.add(new BsonArray(List.of(new BsonInt32(1), new BsonString("è"), new BsonDocument("k", BsonNull.VALUE))));
        ret.add(big);
        ret.add(new BsonDocument("big", big));
        ret.add(new BsonString("a scalar"));
        ret.add(new BsonInt32(42));
        ret.add(new BsonDateTime(1_700_000_000_000L));
        return ret;
    }

    @Test
    void bsonIsWrittenAsToJsonReturnsIt() throws Exception {
        var modes = new ArrayList<JsonMode>();
        modes.add(null);
        modes.addAll(List.of(JsonMode.values()));
        for (var mode : modes) {
            for (var value : values()) {
                var body = new BufferedResponseBody();
                try (var writer = new Utf8Writer(body)) {
                    BsonUtils.toJson(value, mode, writer);
                }
                assertEquals(BsonUtils.toJson(value, mode), body.toUtf8String(), "mode " + mode + ", " + value.getBsonType());
            }
        }
    }

    @Test
    void eachResponseWritesWhatItsReadContentUsedToReturn() throws Exception {
        for (var value : values()) {
            var bson = BsonResponse.init(new HttpServerExchange());
            bson.setContent(value);
            assertEquals(BsonUtils.toJson(value), bson.readContent());

            var element = JsonParser.parseString(BsonUtils.toJson(value, JsonMode.RELAXED));
            var json = JsonResponse.init(new HttpServerExchange());
            json.setContent(element);
            assertEquals(element.toString(), json.readContent());
        }

        for (var text : TEXTS) {
            var string = StringResponse.init(new HttpServerExchange());
            string.setContent(text);
            assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), string.readContent().getBytes(StandardCharsets.UTF_8));

            var bytes = ByteArrayResponse.init(new HttpServerExchange());
            bytes.setContent(text.getBytes(StandardCharsets.UTF_8));
            var body = new BufferedResponseBody();
            bytes.sendContent(body);
            assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), bytes(body));
        }

        assertNull(BsonResponse.init(new HttpServerExchange()).readContent(), "no content, no text");

        // a response type of a plugin that implements only readContent, as before 9.23.0, is sent as it was
        var custom = new ServiceResponse<String>(new HttpServerExchange()) {
            @Override
            public String readContent() {
                return "a type of a plugin, città 😀";
            }

            @Override
            public void setInError(int code, String message, Throwable t) {
            }

            @Override
            public String getContentType() {
                return "text/plain";
            }
        };
        var customBody = new BufferedResponseBody();
        custom.sendContent(customBody);
        assertArrayEquals("a type of a plugin, città 😀".getBytes(StandardCharsets.UTF_8), bytes(customBody));
        var empty = new BufferedResponseBody();
        JsonResponse.init(new HttpServerExchange()).sendContent(empty);
        assertEquals(0, empty.size());
    }
}
