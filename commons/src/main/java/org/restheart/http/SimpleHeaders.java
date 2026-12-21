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
import java.util.Collection;
import java.util.List;
import java.util.TreeMap;

/**
 * Headers kept in a map, with no server behind: for tests and for requests built in memory. Not
 * thread-safe.
 */
public final class SimpleHeaders implements Headers {
    private final TreeMap<String, List<String>> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    @Override
    public String getFirst(final String name) {
        final var values = map.get(name);
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    @Override
    public String getLast(final String name) {
        final var values = map.get(name);
        return values == null || values.isEmpty() ? null : values.getLast();
    }

    @Override
    public List<String> get(final String name) {
        return map.get(name);
    }

    @Override
    public int count(final String name) {
        final var values = map.get(name);
        return values == null ? 0 : values.size();
    }

    @Override
    public boolean contains(final String name) {
        final var values = map.get(name);
        return values != null && !values.isEmpty();
    }

    @Override
    public Headers add(final String name, final String value) {
        map.computeIfAbsent(name, k -> new ArrayList<>(1)).add(value);
        return this;
    }

    @Override
    public Headers put(final String name, final String value) {
        final var values = new ArrayList<String>(1);
        values.add(value);
        map.put(name, values);
        return this;
    }

    @Override
    public Headers put(final String name, final long value) {
        return put(name, Long.toString(value));
    }

    @Override
    public Headers putAll(final String name, final Collection<String> values) {
        map.put(name, new ArrayList<>(values));
        return this;
    }

    @Override
    public Collection<String> remove(final String name) {
        return map.remove(name);
    }

    @Override
    public Collection<String> getHeaderNames() {
        return new ArrayList<>(map.keySet());
    }

    @Override
    public int size() {
        return map.size();
    }

    @Override
    public Headers clear() {
        map.clear();
        return this;
    }

    @Override
    public String toString() {
        return map.toString();
    }
}
