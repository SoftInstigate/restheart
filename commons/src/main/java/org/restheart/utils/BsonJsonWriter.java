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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonValue;
import org.restheart.http.ResponseBody;

/**
 * Writes a BSON document or array as JSON, in UTF-8, straight into a response body.
 *
 * <p>The text is the one the JsonWriter of the MongoDB driver writes, character by character: the same
 * spaces, the same escapes, the same form for each type. The driver gets there one character at a time,
 * through a Writer; this class writes bytes into arrays that it hands to the body as they fill up, copies
 * the plain part of a string in a tight loop and writes numbers with no String in between.</p>
 *
 * <p>It writes by itself the types found in nearly every document: documents, arrays, strings, numbers,
 * booleans, null, ObjectId and, in the default mode of RESTHeart, dates. Any other value is written by the
 * driver, so its form cannot differ.</p>
 */
final class BsonJsonWriter {
    private static final int FIRST = 1024;
    private static final int MAX = 64 * 1024;
    /** the longest thing written with one check of the room: a character as an escape, or a number */
    private static final int ROOM = 24;

    private static final byte[] HEX = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] NULL = "null".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] TRUE = "true".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FALSE = "false".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] OID = "{\"$oid\": \"".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] OID_END = "\"}".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DATE = "{\"$date\": ".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DATE_END = " }".getBytes(StandardCharsets.US_ASCII);

    /**
     * The types of character, as {@link Character#getType(char)} gives them, that the driver writes as they
     * are; a character of any other type is written as an escape of four hexadecimal digits.
     */
    private static final boolean[] AS_IS = new boolean[32];

    static {
        for (int type : new int[] {
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.OTHER_LETTER,
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER, Character.SPACE_SEPARATOR,
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
            Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL}) {
            AS_IS[type] = true;
        }
    }

    private final ResponseBody out;
    /** true for the default mode of RESTHeart, false for the relaxed mode of the driver: they differ in the dates */
    private final boolean restheartDates;
    private final org.bson.json.JsonMode mode;
    private byte[] buf = new byte[FIRST];
    private int pos;
    /** the bytes already handed to the body */
    private long handed;
    /** the size the whole JSON is expected to have, 0 when there is no estimate */
    private long expected;

    /**
     * @param out where the JSON goes
     * @param mode null for the default mode of RESTHeart, or {@link org.bson.json.JsonMode#RELAXED}
     */
    BsonJsonWriter(final ResponseBody out, final org.bson.json.JsonMode mode) {
        this.out = out;
        this.mode = mode;
        this.restheartDates = mode == null;
    }

    /**
     * @param mode a JSON mode, null for the default of RESTHeart
     * @return true if this class writes the mode
     */
    static boolean writes(final org.bson.json.JsonMode mode) {
        return mode == null || mode == org.bson.json.JsonMode.RELAXED;
    }

    /**
     * Writes a document or an array and hands the last bytes to the body.
     *
     * @param bson a document or an array
     * @throws IOException if the body fails
     */
    void write(final BsonValue bson) throws IOException {
        if (bson.isArray() && bson.asArray().size() > 1) {
            items(bson.asArray());
        } else {
            value(bson);
        }
        if (pos > 0) {
            out.write(buf, 0, pos);
            buf = null;
            pos = 0;
        }
    }

    /**
     * Writes the array that is the whole response, usually the documents of a page, which are alike: the
     * size of the first one gives an estimate of the whole, and the next array is made of that size, in
     * place of arrays that double each time, the last of which is left half empty.
     */
    private void items(final BsonArray array) throws IOException {
        room(1);
        buf[pos++] = '[';
        boolean first = true;
        for (final var item : array) {
            room(2);
            if (first) {
                value(item);
                // an eighth more than as many times the first item, separators included
                expected = (handed + pos + 2) * array.size() * 9 / 8;
                first = false;
            } else {
                buf[pos++] = ',';
                buf[pos++] = ' ';
                value(item);
            }
        }
        room(1);
        buf[pos++] = ']';
    }

    private void value(final BsonValue value) throws IOException {
        switch (value.getBsonType()) {
            case DOCUMENT -> document(value.asDocument());
            case ARRAY -> array(value.asArray());
            case STRING -> string(value.asString().getValue());
            case INT32 -> number(value.asInt32().getValue());
            case INT64 -> number(value.asInt64().getValue());
            case BOOLEAN -> bytes(value.asBoolean().getValue() ? TRUE : FALSE);
            case NULL -> bytes(NULL);
            case DOUBLE -> {
                final double d = value.asDouble().getValue();
                final var text = Double.isNaN(d) || Double.isInfinite(d) ? null : Double.toString(d);
                // with an exponent the driver writes another form, as 1.0E+21: those are left to it
                if (text == null || text.indexOf('E') >= 0) {
                    byDriver(value);
                } else {
                    ascii(text);
                }
            }
            case OBJECT_ID -> {
                bytes(OID);
                ascii(value.asObjectId().getValue().toHexString());
                bytes(OID_END);
            }
            case DATE_TIME -> {
                if (restheartDates) {
                    bytes(DATE);
                    number(value.asDateTime().getValue());
                    bytes(DATE_END);
                } else {
                    byDriver(value);
                }
            }
            default -> byDriver(value);
        }
    }

    private void document(final BsonDocument document) throws IOException {
        room(1);
        buf[pos++] = '{';
        boolean first = true;
        for (final var field : document.entrySet()) {
            room(2);
            if (first) {
                first = false;
            } else {
                buf[pos++] = ',';
                buf[pos++] = ' ';
            }
            string(field.getKey());
            room(2);
            buf[pos++] = ':';
            buf[pos++] = ' ';
            value(field.getValue());
        }
        room(1);
        buf[pos++] = '}';
    }

    private void array(final BsonArray array) throws IOException {
        room(1);
        buf[pos++] = '[';
        boolean first = true;
        for (final var item : array) {
            room(2);
            if (first) {
                first = false;
            } else {
                buf[pos++] = ',';
                buf[pos++] = ' ';
            }
            value(item);
        }
        room(1);
        buf[pos++] = ']';
    }

    /** Writes a value in the form the driver gives it: the driver writes {"x": value}, and the value is taken out. */
    private void byDriver(final BsonValue value) throws IOException {
        final var json = BsonUtils.toJson(new BsonDocument("x", value), mode);
        bytes(json.substring(6, json.length() - 1).getBytes(StandardCharsets.UTF_8));
    }

    private void string(final String s) throws IOException {
        final int length = s.length();
        room(1);
        buf[pos++] = '"';
        int i = 0;
        while (i < length) {
            // the plain part: as many characters as there is room for, with no check at each one
            final int end = Math.min(length, i + buf.length - pos);
            final var b = buf;
            int p = pos;
            char c = 0;
            while (i < end && (c = s.charAt(i)) >= 0x20 && c < 0x7f && c != '"' && c != '\\') {
                b[p++] = (byte) c;
                i++;
            }
            pos = p;
            if (i == length) {
                break;
            }
            room(ROOM);
            if (i < end) {
                special(c);
                i++;
            }
        }
        room(1);
        buf[pos++] = '"';
    }

    /** A character that is not plain ASCII: an escape, or its UTF-8 bytes. There is room for it. */
    private void special(final char c) {
        switch (c) {
            case '"' -> escape('"');
            case '\\' -> escape('\\');
            case '\b' -> escape('b');
            case '\f' -> escape('f');
            case '\n' -> escape('n');
            case '\r' -> escape('r');
            case '\t' -> escape('t');
            default -> {
                if (!AS_IS[Character.getType(c)]) {
                    buf[pos++] = '\\';
                    buf[pos++] = 'u';
                    buf[pos++] = HEX[(c >> 12) & 0xf];
                    buf[pos++] = HEX[(c >> 8) & 0xf];
                    buf[pos++] = HEX[(c >> 4) & 0xf];
                    buf[pos++] = HEX[c & 0xf];
                } else if (c < 0x80) {
                    buf[pos++] = (byte) c;
                } else if (c < 0x800) {
                    buf[pos++] = (byte) (0xc0 | (c >> 6));
                    buf[pos++] = (byte) (0x80 | (c & 0x3f));
                } else {
                    // a surrogate is never written as it is, so three bytes are the most
                    buf[pos++] = (byte) (0xe0 | (c >> 12));
                    buf[pos++] = (byte) (0x80 | ((c >> 6) & 0x3f));
                    buf[pos++] = (byte) (0x80 | (c & 0x3f));
                }
            }
        }
    }

    private void escape(final char c) {
        buf[pos++] = '\\';
        buf[pos++] = (byte) c;
    }

    private void number(long n) throws IOException {
        room(ROOM);
        if (n == Long.MIN_VALUE) {
            ascii(Long.toString(n));
            return;
        }
        if (n < 0) {
            buf[pos++] = '-';
            n = -n;
        }
        int digits = 1;
        for (long m = n; m >= 10; m /= 10) {
            digits++;
        }
        for (int i = pos + digits - 1; i >= pos; i--) {
            buf[i] = (byte) ('0' + n % 10);
            n /= 10;
        }
        pos += digits;
    }

    /** Writes a string of ASCII characters that need no escape. */
    private void ascii(final String s) throws IOException {
        final int length = s.length();
        int i = 0;
        while (i < length) {
            room(1);
            final int n = Math.min(length - i, buf.length - pos);
            for (int k = 0; k < n; k++) {
                buf[pos++] = (byte) s.charAt(i++);
            }
        }
    }

    private void bytes(final byte[] bytes) throws IOException {
        int i = 0;
        while (i < bytes.length) {
            room(1);
            final int n = Math.min(bytes.length - i, buf.length - pos);
            System.arraycopy(bytes, i, buf, pos, n);
            pos += n;
            i += n;
        }
    }

    /** Makes room for some bytes: when the array has not got it, it goes to the body and a larger one takes its place. */
    private void room(final int bytes) throws IOException {
        if (buf.length - pos < bytes) {
            out.write(buf, 0, pos);
            handed += pos;
            final long left = expected - handed;
            // what is expected to be left, if there is an estimate and it still holds; twice as much as before otherwise
            final int next = left >= FIRST ? (int) Math.min(left, MAX) : Math.min(buf.length * 2, MAX);
            buf = new byte[next];
            pos = 0;
        }
    }
}
