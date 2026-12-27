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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Headers kept in memory, with no server behind: for the responses of a server that has no type of its own for
 * them, for tests and for requests built in memory. Not thread-safe.
 *
 * <p>The headers are few, so they are in two arrays, in the order they were added, and a name is found by going
 * through them: no node is allocated for a header and no tree is kept in order. The names are compared without
 * regard to case; the case of a name is that of the first time it was added.</p>
 */
public final class SimpleHeaders implements Headers {
    private String[] names = new String[8];
    /** for each name its only value, a String, or the list of its values, once they are more or the list was asked for */
    private Object[] values = new Object[8];
    private int size;
    /** how many times a header was added or removed: forEach refuses an action that does it */
    private int changes;

    private int find(final String name) {
        final int length = name.length();
        for (int i = 0; i < size; i++) {
            final var candidate = names[i];
            // the names are mostly the same constants: the same object, or the same length, before comparing the characters
            if (candidate == name || candidate.length() == length && candidate.equalsIgnoreCase(name)) {
                return i;
            }
        }
        return -1;
    }

    private void append(final String name, final Object value) {
        if (size == names.length) {
            names = Arrays.copyOf(names, size * 2);
            values = Arrays.copyOf(values, size * 2);
        }
        names[size] = name;
        values[size] = value;
        size++;
        changes++;
    }

    /** The values of the header at i as a list, which from now on is what the header keeps: a change to it changes the header. */
    @SuppressWarnings("unchecked")
    private List<String> list(final int i) {
        if (values[i] instanceof String value) {
            final var list = new ArrayList<String>(2);
            list.add(value);
            values[i] = list;
            return list;
        }
        return (List<String>) values[i];
    }

    @Override
    public String first(final String name) {
        final int i = find(name);
        if (i < 0) {
            return null;
        }
        if (values[i] instanceof String value) {
            return value;
        }
        final var list = list(i);
        return list.isEmpty() ? null : list.getFirst();
    }

    @Override
    public String last(final String name) {
        final int i = find(name);
        if (i < 0) {
            return null;
        }
        if (values[i] instanceof String value) {
            return value;
        }
        final var list = list(i);
        return list.isEmpty() ? null : list.getLast();
    }

    @Override
    public List<String> all(final String name) {
        final int i = find(name);
        return i < 0 ? null : list(i);
    }

    @Override
    public int count(final String name) {
        final int i = find(name);
        return i < 0 ? 0 : values[i] instanceof String ? 1 : list(i).size();
    }

    @Override
    public boolean contains(final String name) {
        final int i = find(name);
        return i >= 0 && (values[i] instanceof String || !list(i).isEmpty());
    }

    @Override
    public Headers add(final String name, final String value) {
        final int i = find(name);
        if (i < 0) {
            append(name, value);
        } else {
            list(i).add(value);
        }
        return this;
    }

    @Override
    public Headers set(final String name, final String value) {
        final int i = find(name);
        if (i < 0) {
            append(name, value);
        } else {
            values[i] = value;
        }
        return this;
    }

    @Override
    public Headers set(final String name, final long value) {
        return set(name, Long.toString(value));
    }

    @Override
    public Headers setAll(final String name, final Collection<String> values) {
        final var list = new ArrayList<>(values);
        final int i = find(name);
        if (i < 0) {
            append(name, list);
        } else {
            this.values[i] = list;
        }
        return this;
    }

    @Override
    public Collection<String> remove(final String name) {
        final int i = find(name);
        if (i < 0) {
            return null;
        }
        final var removed = list(i);
        size--;
        System.arraycopy(names, i + 1, names, i, size - i);
        System.arraycopy(values, i + 1, values, i, size - i);
        names[size] = null;
        values[size] = null;
        changes++;
        return removed;
    }

    @Override
    public Collection<String> names() {
        return new ArrayList<>(Arrays.asList(names).subList(0, size));
    }

    /**
     * Goes through the headers once, in the order they were added, with no copy and no lookup by name. The action
     * must not add or remove headers: a {@link ConcurrentModificationException} is thrown if it does.
     */
    @Override
    @SuppressWarnings("unchecked")
    public void forEach(final BiConsumer<String, String> action) {
        final int expected = changes;
        for (int i = 0; i < size; i++) {
            if (values[i] instanceof String value) {
                action.accept(names[i], value);
            } else {
                final var list = (List<String>) values[i];
                for (int k = 0; k < list.size(); k++) {
                    action.accept(names[i], list.get(k));
                }
            }
            if (changes != expected) {
                throw new ConcurrentModificationException("a header was added or removed while going through the headers");
            }
        }
    }

    @Override
    public int size() {
        return size;
    }

    @Override
    public Headers clear() {
        Arrays.fill(names, 0, size, null);
        Arrays.fill(values, 0, size, null);
        size = 0;
        changes++;
        return this;
    }

    @Override
    public String toString() {
        final var ret = new StringBuilder("{");
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                ret.append(", ");
            }
            ret.append(names[i]).append('=').append(values[i] instanceof String value ? List.of(value) : values[i]);
        }
        return ret.append('}').toString();
    }
}
