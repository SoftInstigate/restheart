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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.restheart.http.Headers;

import io.undertow.util.HeaderMap;
import io.undertow.util.HttpString;

/** The headers of an Undertow exchange, seen as {@link Headers}: a view, not a copy. */
final class UndertowHeaders implements Headers {
    private final HeaderMap map;

    UndertowHeaders(final HeaderMap map) {
        this.map = map;
    }

    @Override
    public String getFirst(final String name) {
        return map.getFirst(name);
    }

    @Override
    public String getLast(final String name) {
        return map.getLast(name);
    }

    @Override
    public List<String> get(final String name) {
        return map.get(name);
    }

    @Override
    public int count(final String name) {
        return map.count(name);
    }

    @Override
    public boolean contains(final String name) {
        return map.contains(name);
    }

    @Override
    public Headers add(final String name, final String value) {
        map.add(HttpString.tryFromString(name), value);
        return this;
    }

    @Override
    public Headers put(final String name, final String value) {
        map.put(HttpString.tryFromString(name), value);
        return this;
    }

    @Override
    public Headers put(final String name, final long value) {
        map.put(HttpString.tryFromString(name), value);
        return this;
    }

    @Override
    public Headers putAll(final String name, final Collection<String> values) {
        map.putAll(HttpString.tryFromString(name), values);
        return this;
    }

    @Override
    public Collection<String> remove(final String name) {
        return map.remove(name);
    }

    @Override
    public Collection<String> getHeaderNames() {
        final var names = new ArrayList<String>(map.size());
        for (var name : map.getHeaderNames()) {
            names.add(name.toString());
        }
        return names;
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
