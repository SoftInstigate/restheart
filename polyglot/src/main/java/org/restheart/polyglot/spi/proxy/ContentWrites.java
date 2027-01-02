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

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonNull;
import org.bson.BsonUndefined;
import org.bson.BsonValue;
import org.graalvm.polyglot.Value;
import org.restheart.polyglot.spi.GuestValues;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/**
 * What a plugin assigned in the content of a request or of a response and is still a guest object.
 *
 * <p>A string, a number or a boolean assigned to a field is written in the document at once. A guest object or
 * array is not converted when it is assigned: the field holds the object itself, as it does between two guest
 * objects. So {@code doc.o = o} followed by {@code o.x = 2} changes the document, and {@code doc.o === o} holds. The
 * objects become BSON, or JSON, once: when the handler returns, or earlier when the content is handed to something
 * that needs it whole, as a write to MongoDB. What the plugin does to an object after that is not in the content.</p>
 *
 * <p>In the document the place of such an object is kept by a value of its own, that no document read from a request
 * or from MongoDB contains: it is recognised by identity, never by what it is equal to.</p>
 *
 * <p>One instance belongs to one view of a request or of a response, and to the thread that runs the handler.</p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public final class ContentWrites {
    /** What keeps the place of a guest object, and the object. */
    private final IdentityHashMap<Object, Value> pending = new IdentityHashMap<>();
    /** The documents, objects and arrays that hold a place. */
    private final Set<Object> holders = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean converting;

    /**
     * @param v a value assigned by the guest
     * @return whether it is an object of the guest, that can still change after it is assigned
     */
    static boolean isGuestObject(Value v) {
        return !(v == null || v.isNull() || v.isBoolean() || v.isNumber() || v.isString() || v.isHostObject() || v.isProxyObject());
    }

    /**
     * @param stored what a document or an array holds
     * @return the guest object whose place it keeps, null when it is a value
     */
    Value guestObject(Object stored) {
        return pending.isEmpty() ? null : pending.get(stored);
    }

    /**
     * @param holder the document or array the object is assigned in
     * @param object the guest object
     * @return what to put in the holder in its place
     */
    BsonValue keep(BsonValue holder, Value object) {
        var place = new BsonUndefined();
        pending.put(place, object);
        holders.add(holder);
        return place;
    }

    /**
     * @param holder the object or array the guest object is assigned in
     * @param object the guest object
     * @return what to put in the holder in its place
     */
    JsonElement keep(JsonElement holder, Value object) {
        var place = new JsonObject();
        pending.put(place, object);
        holders.add(holder);
        return place;
    }

    /**
     * Converts the guest objects assigned in the content and writes them where they were assigned. It must run
     * with the context of the plugin entered, as the handler does.
     *
     * @throws IllegalArgumentException when an object cannot be converted or contains the document it is assigned in;
     *         the fields that could not be written are null
     */
    public void convert() {
        if (converting || pending.isEmpty()) {
            return;
        }

        converting = true;
        RuntimeException failure = null;

        try {
            for (var holder : holders) {
                try {
                    convert(holder);
                } catch (RuntimeException e) {
                    failure = failure == null ? e : failure;
                }
            }

            if (failure != null) {
                holders.forEach(this::forget);
            }
        } finally {
            pending.clear();
            holders.clear();
            converting = false;
        }

        if (failure != null) {
            throw failure;
        }
    }

    /**
     * Gives up the guest objects assigned in the content, when the handler failed: their fields are null.
     */
    public void discard() {
        holders.forEach(this::forget);
        pending.clear();
        holders.clear();
    }

    private void convert(Object holder) {
        switch (holder) {
            case BsonDocument d -> {
                for (var key : new ArrayList<>(d.keySet())) {
                    var object = pending.get(d.get(key));
                    if (object != null) {
                        d.put(key, bson(object, d));
                    }
                }
            }
            case BsonArray a -> {
                for (var i = 0; i < a.size(); i++) {
                    var object = pending.get(a.get(i));
                    if (object != null) {
                        a.set(i, bson(object, a));
                    }
                }
            }
            case JsonObject o -> {
                for (var key : new ArrayList<>(o.keySet())) {
                    var object = pending.get(o.get(key));
                    if (object != null) {
                        o.add(key, json(object, o));
                    }
                }
            }
            case JsonArray a -> {
                for (var i = 0; i < a.size(); i++) {
                    var object = pending.get(a.get(i));
                    if (object != null) {
                        a.set(i, json(object, a));
                    }
                }
            }
            default -> throw new IllegalStateException(holder.getClass().getName());
        }
    }

    private void forget(Object holder) {
        switch (holder) {
            case BsonDocument d -> d.replaceAll((key, v) -> pending.containsKey(v) ? BsonNull.VALUE : v);
            case BsonArray a -> a.replaceAll(v -> pending.containsKey(v) ? BsonNull.VALUE : v);
            case JsonObject o -> new ArrayList<>(o.keySet()).stream().filter(key -> pending.containsKey(o.get(key))).forEach(key -> o.add(key, JsonNull.INSTANCE));
            case JsonArray a -> {
                for (var i = 0; i < a.size(); i++) {
                    if (pending.containsKey(a.get(i))) {
                        a.set(i, JsonNull.INSTANCE);
                    }
                }
            }
            default -> { }
        }
    }

    private static BsonValue bson(Value object, BsonValue holder) {
        try {
            return notContaining(GuestValues.toBson(object), holder);
        } catch (StackOverflowError e) {
            throw new IllegalArgumentException("an object cannot contain itself");
        }
    }

    private static JsonElement json(Value object, JsonElement holder) {
        try {
            return notContaining(GuestValues.toJson(object), holder);
        } catch (StackOverflowError e) {
            throw new IllegalArgumentException("an object cannot contain itself");
        }
    }

    /**
     * A proxy assigned to a field is the document behind it and not a copy. So a document can be assigned inside
     * itself, and BSON cannot write that.
     *
     * @param value what is assigned
     * @param holder the document or array it is assigned in
     * @return the value
     * @throws IllegalArgumentException when the value is or contains the holder
     */
    static BsonValue notContaining(BsonValue value, BsonValue holder) {
        if (reaches(value, holder)) {
            throw new IllegalArgumentException("a document cannot contain itself");
        }
        return value;
    }

    /**
     * As {@link #notContaining(BsonValue, BsonValue)}, for JSON.
     *
     * @param value what is assigned
     * @param holder the object or array it is assigned in
     * @return the value
     * @throws IllegalArgumentException when the value is or contains the holder
     */
    static JsonElement notContaining(JsonElement value, JsonElement holder) {
        if (reaches(value, holder)) {
            throw new IllegalArgumentException("an object cannot contain itself");
        }
        return value;
    }

    private static boolean reaches(BsonValue value, BsonValue target) {
        if (value == target) {
            return true;
        } else if (value instanceof BsonDocument d) {
            for (var v : d.values()) {
                if (reaches(v, target)) {
                    return true;
                }
            }
        } else if (value instanceof BsonArray a) {
            for (var v : a) {
                if (reaches(v, target)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean reaches(JsonElement value, JsonElement target) {
        if (value == target) {
            return true;
        } else if (value instanceof JsonObject o) {
            for (var e : o.entrySet()) {
                if (reaches(e.getValue(), target)) {
                    return true;
                }
            }
        } else if (value instanceof JsonArray a) {
            for (var e : a) {
                if (reaches(e, target)) {
                    return true;
                }
            }
        }
        return false;
    }
}
