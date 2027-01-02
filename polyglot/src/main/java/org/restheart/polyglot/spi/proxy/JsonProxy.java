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

import java.math.BigDecimal;
import java.util.ArrayList;

import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.restheart.polyglot.spi.GuestValues;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * A Gson {@link JsonObject} seen by the guest as a native object, lazily: a nested object or
 * array is wrapped when the plugin reads it, the document is never copied.
 *
 * <p>The content of a {@code json} request is handed over this way, so that
 * {@code req.content.user.name} is a property chain and not a parse.</p>
 *
 * <p>The content of a request and of a response is handed over writable, as a
 * {@link BsonProxy} is: {@code req.content.user.name = "x"} writes in the object itself.</p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class JsonProxy extends ReadOnlyObject {
    private final JsonObject object;
    private final ContentWrites writes;

    /**
     * @param object the object, null is an empty object; read-only
     */
    public JsonProxy(JsonObject object) {
        this(object, null);
    }

    /**
     * @param object the object, null is an empty object
     * @param writes what the guest assigns in the content the object belongs to; null for a read-only object
     */
    public JsonProxy(JsonObject object, ContentWrites writes) {
        this.object = object == null ? new JsonObject() : object;
        this.writes = writes;
    }

    /**
     * @return the wrapped object, with the guest objects assigned in it converted
     */
    public JsonObject object() {
        if (writes != null) {
            writes.convert();
        }
        return object;
    }

    /**
     * The guest view of a Gson element: a proxy for objects and arrays, a primitive otherwise.
     *
     * @param e the element
     * @return the guest value
     */
    public static Object toGuest(JsonElement e) {
        return toGuest(e, null);
    }

    /**
     * The guest view of a Gson element the guest can change: the content of a request or of a response.
     *
     * @param e the element
     * @param writes what the guest assigns in that content
     * @return as {@link #toGuest(JsonElement)}, with objects and arrays that accept assignments
     */
    public static Object writable(JsonElement e, ContentWrites writes) {
        return toGuest(e, writes);
    }

    /** What a property or an element of a writable content holds, as the guest sees it. */
    private static Object read(JsonElement e, ContentWrites writes) {
        var object = writes == null ? null : writes.guestObject(e);
        return object != null ? object : toGuest(e, writes);
    }

    /** What the guest assigned, as the element to put in an object or an array. */
    private static JsonElement written(Value value, ContentWrites writes, JsonElement holder) {
        return ContentWrites.isGuestObject(value) ? writes.keep(holder, value) : ContentWrites.notContaining(GuestValues.toJson(value), holder);
    }

    private static Object toGuest(JsonElement e, ContentWrites writes) {
        if (e == null || e.isJsonNull()) {
            return null;
        } else if (e.isJsonObject()) {
            return new JsonProxy(e.getAsJsonObject(), writes);
        } else if (e.isJsonArray()) {
            return new Array(e.getAsJsonArray(), writes);
        } else {
            return primitive(e.getAsJsonPrimitive());
        }
    }

    private static Object primitive(JsonPrimitive p) {
        if (p.isBoolean()) {
            return p.getAsBoolean();
        } else if (p.isString()) {
            return p.getAsString();
        } else {
            var n = p.getAsNumber();
            // Gson keeps numbers as LazilyParsedNumber: pick the narrowest guest number
            var bd = n instanceof BigDecimal b ? b : new BigDecimal(n.toString());
            if (bd.scale() <= 0 && bd.stripTrailingZeros().scale() <= 0) {
                try {
                    return bd.intValueExact();
                } catch (ArithmeticException notInt) {
                    try {
                        return bd.longValueExact();
                    } catch (ArithmeticException notLong) {
                        return bd.doubleValue();
                    }
                }
            }
            return bd.doubleValue();
        }
    }

    @Override
    public Object getMember(String key) {
        return read(object.get(key), writes);
    }

    @Override
    public void putMember(String key, Value value) {
        if (writes == null) {
            super.putMember(key, value);
        }
        object.add(key, written(value, writes, object));
    }

    @Override
    public boolean removeMember(String key) {
        if (writes == null) {
            return super.removeMember(key);
        }
        object.remove(key);
        // as delete does on a guest object, which is true also for a property that is not there
        return true;
    }

    @Override
    public Object getMemberKeys() {
        return ProxyArray.fromList(new ArrayList<Object>(object.keySet()));
    }

    @Override
    public boolean hasMember(String key) {
        return object.has(key);
    }

    @Override
    public String toString() {
        return object.toString();
    }

    /**
     * A Gson {@link JsonArray} seen by the guest as a native array: read-only, or one whose elements the guest
     * can set, append and remove.
     */
    public static class Array implements ProxyArray {
        private final JsonArray array;
        private final ContentWrites writes;

        public Array(JsonArray array) {
            this(array, null);
        }

        public Array(JsonArray array, ContentWrites writes) {
            this.array = array == null ? new JsonArray() : array;
            this.writes = writes;
        }

        /**
         * @return the wrapped array, with the guest objects assigned in it converted
         */
        public JsonArray array() {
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
            return read(array.get((int) index), writes);
        }

        @Override
        public void set(long index, Value value) {
            if (writes == null) {
                throw new UnsupportedOperationException("read-only array");
            } else if (index < 0 || index > array.size()) {
                // an element is set where one is, or appended right after the last: no holes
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
}
