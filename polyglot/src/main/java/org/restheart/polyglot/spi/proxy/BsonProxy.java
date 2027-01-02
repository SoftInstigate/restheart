/*-
 * ========================LICENSE_START=================================
 * restheart-polyglot
 * %%
 * Copyright (C) 2020 - 2026 SoftInstigate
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
package org.restheart.polyglot.spi.proxy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonValue;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.restheart.polyglot.spi.GuestValues;

/**
 * A {@link BsonDocument} seen by the guest as a native object, lazily, with the BSON types that
 * have no guest equivalent in canonical extended JSON: {@code { $oid }}, {@code { $date }},
 * {@code { $numberDecimal }} and the others.
 *
 * <p>Reading is symmetric with writing: what a plugin reads from a {@code bson} request, a
 * {@code mongo} request or a {@code mongo} capability query is what it writes in a filter or an
 * update. There is one representation to learn, and it is the one RESTHeart users write in
 * query strings and request bodies.</p>
 *
 * <p>Numbers: int32 and double become guest numbers; an int64 becomes a guest number when it
 * fits in the 53 bits a JavaScript number keeps exact, {@code { $numberLong: "..." }} otherwise;
 * a Decimal128 is always {@code { $numberDecimal: "..." }}.</p>
 *
 * <p>The content of a request and of a response is handed over writable: {@code doc.seen = true}
 * writes the field in the document itself, {@code delete doc.seen} removes it, and the same holds
 * for the documents and arrays inside it. Nothing is converted back afterwards, because the
 * document the plugin changed is the one the exchange holds. A guest object assigned to a field
 * stays the object it is until the handler returns, see {@link ContentWrites}; a value of extended
 * JSON writes back to the field it was read from, see {@link ExtendedValue}. Everything else the
 * runtime hands over as a document, as the filter of a request, is read-only.</p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class BsonProxy extends ReadOnlyObject {
    /** The largest integer a JavaScript number represents exactly, 2^53 - 1. */
    static final long MAX_SAFE_INTEGER = 9007199254740991L;

    private final BsonDocument document;
    private final ContentWrites writes;

    /**
     * @param document the document, null is an empty document; read-only
     */
    public BsonProxy(BsonDocument document) {
        this(document, null);
    }

    /**
     * @param document the document, null is an empty document
     * @param writes what the guest assigns in the content the document belongs to; null for a read-only document
     */
    public BsonProxy(BsonDocument document, ContentWrites writes) {
        this.document = document == null ? new BsonDocument() : document;
        this.writes = writes;
    }

    /**
     * @return the wrapped document, with the guest objects assigned in it converted
     */
    public BsonDocument document() {
        if (writes != null) {
            writes.convert();
        }
        return document;
    }

    /**
     * The guest view of a BSON value.
     *
     * @param v the value
     * @return a proxy for documents, arrays and the extended JSON wrappers, a primitive otherwise
     */
    public static Object toGuest(BsonValue v) {
        return toGuest(v, null);
    }

    /**
     * The guest view of a BSON value the guest can change: the content of a request or of a response.
     *
     * @param v the value
     * @param writes what the guest assigns in that content
     * @return as {@link #toGuest(BsonValue)}, with documents and arrays that accept assignments
     */
    public static Object writable(BsonValue v, ContentWrites writes) {
        return toGuest(v, writes);
    }

    /** What a field of a writable document holds, as the guest sees it. */
    private static Object read(BsonValue v, ContentWrites writes, BsonDocument document, String key) {
        if (writes == null) {
            return toGuest(v, null);
        }

        var object = writes.guestObject(v);

        if (object != null) {
            return object;
        }

        var guest = toGuest(v, writes);
        return guest instanceof MapProxy extended ? new ExtendedValue(mutable(extended), new ExtendedValue.Place(document, key, v)) : guest;
    }

    /** What an element of a writable array holds, as the guest sees it. */
    private static Object read(BsonValue v, ContentWrites writes, BsonArray array, int index) {
        if (writes == null) {
            return toGuest(v, null);
        }

        var object = writes.guestObject(v);

        if (object != null) {
            return object;
        }

        var guest = toGuest(v, writes);
        return guest instanceof MapProxy extended ? new ExtendedValue(mutable(extended), new ExtendedValue.Place(array, index, v)) : guest;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mutable(MapProxy extended) {
        // built by extended() below: a LinkedHashMap of its own
        return (Map<String, Object>) extended.map();
    }

    /** What the guest assigned, as the value to put in a document or an array. */
    private static BsonValue written(Value value, ContentWrites writes, BsonValue holder) {
        return ContentWrites.isGuestObject(value) ? writes.keep(holder, value) : ContentWrites.notContaining(GuestValues.toBson(value), holder);
    }

    private static Object toGuest(BsonValue v, ContentWrites writes) {
        if (v == null) {
            return null;
        }

        return switch (v.getBsonType()) {
            case DOCUMENT -> new BsonProxy(v.asDocument(), writes);
            case ARRAY -> new Array(v.asArray(), writes);
            case STRING -> v.asString().getValue();
            case BOOLEAN -> v.asBoolean().getValue();
            case INT32 -> v.asInt32().getValue();
            case INT64 -> {
                var l = v.asInt64().getValue();
                yield Math.abs(l) <= MAX_SAFE_INTEGER ? (Object) l : extended("$numberLong", Long.toString(l));
            }
            case DOUBLE -> v.asDouble().getValue();
            case DECIMAL128 -> extended("$numberDecimal", v.asDecimal128().getValue().toString());
            case OBJECT_ID -> extended("$oid", v.asObjectId().getValue().toHexString());
            case DATE_TIME -> extended("$date", Instant.ofEpochMilli(v.asDateTime().getValue()).toString());
            case NULL, UNDEFINED -> null;
            case BINARY -> {
                var b = v.asBinary();
                var inner = new LinkedHashMap<String, Object>();
                inner.put("base64", Base64.getEncoder().encodeToString(b.getData()));
                inner.put("subType", String.format("%02x", b.getType()));
                yield extended("$binary", inner);
            }
            case REGULAR_EXPRESSION -> {
                var r = v.asRegularExpression();
                var inner = new LinkedHashMap<String, Object>();
                inner.put("pattern", r.getPattern());
                inner.put("options", r.getOptions());
                yield extended("$regularExpression", inner);
            }
            case TIMESTAMP -> {
                var t = v.asTimestamp();
                var inner = new LinkedHashMap<String, Object>();
                inner.put("t", t.getTime());
                inner.put("i", t.getInc());
                yield extended("$timestamp", inner);
            }
            case MIN_KEY -> extended("$minKey", 1);
            case MAX_KEY -> extended("$maxKey", 1);
            case JAVASCRIPT -> extended("$code", v.asJavaScript().getCode());
            case SYMBOL -> extended("$symbol", v.asSymbol().getSymbol());
            default -> v.toString();
        };
    }

    private static Object extended(String key, Object value) {
        var m = new LinkedHashMap<String, Object>(1);
        m.put(key, value);
        return new MapProxy(m);
    }

    @Override
    public Object getMember(String key) {
        return read(document.get(key), writes, document, key);
    }

    @Override
    public void putMember(String key, Value value) {
        if (writes == null) {
            super.putMember(key, value);
        }
        document.put(key, written(value, writes, document));
    }

    @Override
    public boolean removeMember(String key) {
        if (writes == null) {
            return super.removeMember(key);
        }
        document.remove(key);
        // as delete does on a guest object, which is true also for a property that is not there
        return true;
    }

    @Override
    public Object getMemberKeys() {
        return ProxyArray.fromList(new ArrayList<Object>(document.keySet()));
    }

    @Override
    public boolean hasMember(String key) {
        return document.containsKey(key);
    }

    @Override
    public String toString() {
        return document.toJson();
    }

    /**
     * A {@link BsonArray} seen by the guest as a native array: read-only, or one whose elements the guest
     * can set, append and remove.
     */
    public static class Array implements ProxyArray {
        private final BsonArray array;
        private final ContentWrites writes;

        public Array(BsonArray array) {
            this(array, null);
        }

        public Array(BsonArray array, ContentWrites writes) {
            this.array = array == null ? new BsonArray() : array;
            this.writes = writes;
        }

        /**
         * @return the wrapped array, with the guest objects assigned in it converted
         */
        public BsonArray array() {
            if (writes != null) {
                writes.convert();
            }
            return array;
        }

        @Override
        public Object get(long index) {
            if (index < 0 || index >= array.size()) {
                throw new ArrayIndexOutOfBoundsException((int) index);
            }
            return read(array.get((int) index), writes, array, (int) index);
        }

        @Override
        public void set(long index, Value value) {
            if (writes == null) {
                throw new UnsupportedOperationException("read-only array");
            } else if (index < 0 || index > array.size()) {
                // BSON has no holes: an element is set where one is, or appended right after the last
                throw new ArrayIndexOutOfBoundsException((int) index);
            }

            var element = written(value, writes, array);

            if (index == array.size()) {
                array.add(element);
            } else {
                array.set((int) index, element);
            }
        }

        @Override
        public boolean remove(long index) {
            if (writes == null) {
                throw new UnsupportedOperationException("read-only array");
            } else if (index < 0 || index >= array.size()) {
                return false;
            }

            array.remove((int) index);
            return true;
        }

        @Override
        public long getSize() {
            return array.size();
        }

        @Override
        public String toString() {
            return array.toString();
        }
    }

    /**
     * The map behind a {@link MapProxy} built by {@link #toGuest}, for the converters that read
     * an extended JSON wrapper back.
     *
     * @param proxy a proxy
     * @return its map, empty when the proxy is not a {@link MapProxy}
     */
    static Map<String, ?> mapOf(Object proxy) {
        return proxy instanceof MapProxy mp ? mp.map() : Map.of();
    }
}
