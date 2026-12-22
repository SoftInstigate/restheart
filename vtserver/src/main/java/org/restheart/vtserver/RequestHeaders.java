/*-
 * ========================LICENSE_START=================================
 * restheart-vtserver
 * %%
 * Copyright (C) 2026 SoftInstigate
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
package org.restheart.vtserver;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.restheart.http.Headers;
import org.restheart.http.SimpleHeaders;

/**
 * The headers of a request, as the bytes received and where each name and value is: a string is created
 * only for a value that is asked for. They become a map when they are changed or listed.
 */
final class RequestHeaders implements Headers {
    private final byte[] head;
    /** for each header: name offset, name length, value offset, value length */
    private final int[] spans;
    private SimpleHeaders map;

    RequestHeaders(final byte[] head, final int[] spans) {
        this.head = head;
        this.spans = spans;
    }

    private Headers map() {
        if (map == null) {
            map = new SimpleHeaders();
            for (int i = 0; i < spans.length; i += 4) {
                map.add(new String(head, spans[i], spans[i + 1], StandardCharsets.ISO_8859_1), value(i));
            }
        }
        return map;
    }

    private String value(final int i) {
        return new String(head, spans[i + 2], spans[i + 3], StandardCharsets.ISO_8859_1);
    }

    private int find(final String name, final int from) {
        final int length = name.length();
        next: for (int i = from; i < spans.length; i += 4) {
            if (spans[i + 1] != length) {
                continue;
            }
            for (int k = 0, at = spans[i]; k < length; k++) {
                final int a = head[at + k];
                final int b = name.charAt(k);
                if (a != b && (lower(a) != lower(b))) {
                    continue next;
                }
            }
            return i;
        }
        return -1;
    }

    private static int lower(final int c) {
        return c >= 'A' && c <= 'Z' ? c + 32 : c;
    }

    @Override
    public String first(final String name) {
        if (map != null) {
            return map.first(name);
        }
        final int i = find(name, 0);
        return i < 0 ? null : value(i);
    }

    @Override
    public String last(final String name) {
        final var all = all(name);
        return all == null ? null : all.getLast();
    }

    @Override
    public List<String> all(final String name) {
        if (map != null) {
            return map.all(name);
        }
        List<String> ret = null;
        for (int i = find(name, 0); i >= 0; i = find(name, i + 4)) {
            if (ret == null) {
                ret = new ArrayList<>(2);
            }
            ret.add(value(i));
        }
        return ret;
    }

    @Override
    public int count(final String name) {
        final var all = all(name);
        return all == null ? 0 : all.size();
    }

    @Override
    public boolean contains(final String name) {
        return map != null ? map.contains(name) : find(name, 0) >= 0;
    }

    @Override
    public Headers add(final String name, final String value) {
        map().add(name, value);
        return this;
    }

    @Override
    public Headers set(final String name, final String value) {
        map().set(name, value);
        return this;
    }

    @Override
    public Headers set(final String name, final long value) {
        map().set(name, value);
        return this;
    }

    @Override
    public Headers setAll(final String name, final Collection<String> values) {
        map().setAll(name, values);
        return this;
    }

    @Override
    public Collection<String> remove(final String name) {
        return map != null || contains(name) ? map().remove(name) : null;
    }

    @Override
    public Collection<String> names() {
        return map().names();
    }

    @Override
    public int size() {
        return map().size();
    }

    @Override
    public Headers clear() {
        map().clear();
        return this;
    }

    @Override
    public String toString() {
        return map().toString();
    }
}
