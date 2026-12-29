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
package org.restheart.undertow;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.restheart.http.Headers;

import io.undertow.util.HeaderMap;
import io.undertow.util.HttpString;

/** The headers of an Undertow exchange, seen as {@link Headers}: a view, not a copy. */
final class UndertowHeaders implements Headers {
    /**
     * The names RESTHeart reads or writes on most requests, already converted: the conversion of a
     * name copies it and computes its hash. The table is fixed, since a client chooses the other names.
     */
    private static final Map<String, HttpString> KNOWN = known(
            "Accept", "Accept-Encoding", "Accept-Language", "Auth-Token", "Authorization", "Cache-Control", "Connection",
            "Content-Encoding", "Content-Length", "Content-Type", "Cookie", "Date", "ETag", "Host",
            "If-Match", "If-None-Match", "Last-Event-ID", "Location", "Origin", "Set-Cookie", "Transfer-Encoding",
            "Upgrade", "Vary", "WWW-Authenticate", "X-Forwarded-For", "X-Forwarded-Host", "X-Forwarded-Proto",
            "X-Powered-By",
            "Access-Control-Allow-Credentials", "Access-Control-Allow-Headers", "Access-Control-Allow-Methods",
            "Access-Control-Allow-Origin", "Access-Control-Expose-Headers");

    private final HeaderMap map;

    UndertowHeaders(final HeaderMap map) {
        this.map = map;
    }

    private static Map<String, HttpString> known(final String... names) {
        final var ret = new HashMap<String, HttpString>();
        for (final var name : names) {
            ret.put(name, HttpString.tryFromString(name));
        }
        return ret;
    }

    private static HttpString converted(final String name) {
        final var known = KNOWN.get(name);
        return known != null ? known : HttpString.tryFromString(name);
    }

    @Override
    public String first(final String name) {
        final var known = KNOWN.get(name);
        return known != null ? map.getFirst(known) : map.getFirst(name);
    }

    @Override
    public String last(final String name) {
        final var known = KNOWN.get(name);
        return known != null ? map.getLast(known) : map.getLast(name);
    }

    @Override
    public List<String> all(final String name) {
        final var known = KNOWN.get(name);
        return known != null ? map.get(known) : map.get(name);
    }

    @Override
    public int count(final String name) {
        final var known = KNOWN.get(name);
        return known != null ? map.count(known) : map.count(name);
    }

    @Override
    public boolean contains(final String name) {
        final var known = KNOWN.get(name);
        return known != null ? map.contains(known) : map.contains(name);
    }

    @Override
    public Headers add(final String name, final String value) {
        map.add(converted(name), value);
        return this;
    }

    @Override
    public Headers set(final String name, final String value) {
        map.put(converted(name), value);
        return this;
    }

    @Override
    public Headers set(final String name, final long value) {
        map.put(converted(name), value);
        return this;
    }

    @Override
    public Headers setAll(final String name, final Collection<String> values) {
        map.putAll(converted(name), values);
        return this;
    }

    @Override
    public Collection<String> remove(final String name) {
        final var known = KNOWN.get(name);
        return known != null ? map.remove(known) : map.remove(name);
    }

    @Override
    public Collection<String> names() {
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
