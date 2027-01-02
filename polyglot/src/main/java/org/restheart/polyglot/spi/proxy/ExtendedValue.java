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

import java.util.LinkedHashMap;
import java.util.Map;

import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonValue;
import org.graalvm.polyglot.Value;
import org.restheart.polyglot.spi.GuestValues;

/**
 * A BSON value with no guest equivalent, as an ObjectId or a date, read from a content the guest can change: the
 * object of extended JSON the guest sees, {@code { $oid: "..." }}, that writes back.
 *
 * <p>The document holds an ObjectId and not an object with a {@code $oid}: this object is built when the field is
 * read. It knows the field it was read from, so that {@code doc._id.$oid = "..."} puts a new ObjectId there, and
 * {@code doc.when.$date = "..."} a new date. A value that is not valid for its type is an error at the assignment
 * and leaves the document as it was.</p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
final class ExtendedValue extends MapProxy {
    private final Map<String, Object> root;
    private final Map<String, Object> level;
    private final Place place;

    /**
     * @param root the extended JSON of the value, as {@link BsonProxy#toGuest} builds it
     * @param place where the value was read from
     */
    ExtendedValue(Map<String, Object> root, Place place) {
        this(root, root, place);
    }

    private ExtendedValue(Map<String, Object> root, Map<String, Object> level, Place place) {
        super(level);
        this.root = root;
        this.level = level;
        this.place = place;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object getMember(String key) {
        // what is inside, as the base64 of { $binary: { base64, subType } }, writes back through the same place
        return level.get(key) instanceof Map<?, ?> inner ? new ExtendedValue(root, (Map<String, Object>) inner, place) : super.getMember(key);
    }

    @Override
    public void putMember(String key, Value value) {
        if (level == root && root.size() == 1 && root.containsKey(key)) {
            // { $oid: value }: the same rules as an object literal assigned to the field, a native Date in $date included
            var replaced = GuestValues.extended(key, value);
            place.replace(replaced);

            if (BsonProxy.toGuest(replaced) instanceof MapProxy canonical) {
                root.clear();
                root.putAll(canonical.map());
            }
        } else {
            var had = level.containsKey(key);
            var before = level.put(key, plain(value));

            try {
                place.replace(GuestValues.mapToBson(root));
            } catch (RuntimeException e) {
                if (had) {
                    level.put(key, before);
                } else {
                    level.remove(key);
                }
                throw e;
            }
        }
    }

    @Override
    public boolean removeMember(String key) {
        if (level.containsKey(key)) {
            var before = new LinkedHashMap<>(level);
            level.remove(key);

            try {
                place.replace(GuestValues.mapToBson(root));
            } catch (RuntimeException e) {
                level.clear();
                level.putAll(before);
                throw e;
            }
        }

        return true;
    }

    private static Object plain(Value v) {
        if (v == null || v.isNull()) {
            return null;
        } else if (v.isBoolean()) {
            return v.asBoolean();
        } else if (v.isString()) {
            return v.asString();
        } else if (v.isNumber() && v.fitsInInt()) {
            return v.asInt();
        } else if (v.isNumber() && v.fitsInLong()) {
            return v.asLong();
        } else if (v.isNumber() && v.fitsInDouble()) {
            return v.asDouble();
        }
        return GuestValues.toBson(v);
    }

    /**
     * Where a value was read from: a field of a document or an element of an array.
     */
    static final class Place {
        private final BsonDocument document;
        private final String key;
        private final BsonArray array;
        private final int index;
        private BsonValue held;

        Place(BsonDocument document, String key, BsonValue held) {
            this.document = document;
            this.key = key;
            this.array = null;
            this.index = -1;
            this.held = held;
        }

        Place(BsonArray array, int index, BsonValue held) {
            this.document = null;
            this.key = null;
            this.array = array;
            this.index = index;
            this.held = held;
        }

        void replace(BsonValue value) {
            // the place is the value's for as long as the value is there: after the field was assigned or removed, or
            // the array changed under it, writing would change another value
            var there = document != null ? document.get(key) : index < array.size() ? array.get(index) : null;

            if (there != held) {
                throw new IllegalStateException("this value is no longer where it was read from: read it again");
            }

            if (document != null) {
                document.put(key, value);
            } else {
                array.set(index, value);
            }

            held = value;
        }
    }
}
