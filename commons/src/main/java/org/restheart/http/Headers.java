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

import java.util.Collection;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * The headers of a request or of a response. Names are case-insensitive and a header can have
 * several values.
 *
 * <p>The methods have the names of Undertow's HeaderMap, which {@code Request.getHeaders()} and
 * {@code Response.getHeaders()} returned before, so that the code written for it needs little
 * change: the names of the headers are plain strings.</p>
 */
public interface Headers {
    /**
     * @param name the name of the header
     * @return the first value of the header, or null if the header is absent
     */
    String getFirst(String name);

    /**
     * @param name the name of the header
     * @return the last value of the header, or null if the header is absent
     */
    String getLast(String name);

    /**
     * @param name the name of the header
     * @return the values of the header, or null if the header is absent. The list is live: a
     *         change to it changes the header
     */
    List<String> get(String name);

    /**
     * @param name the name of the header
     * @return how many values the header has, 0 if it is absent
     */
    int count(String name);

    /**
     * @param name the name of the header
     * @return true if the header is present
     */
    boolean contains(String name);

    /**
     * Adds a value to a header, keeping the ones it has.
     *
     * @param name the name of the header
     * @param value the value to add
     * @return these headers
     */
    Headers add(String name, String value);

    /**
     * Sets the value of a header, in place of any it has.
     *
     * @param name the name of the header
     * @param value the value
     * @return these headers
     */
    Headers put(String name, String value);

    /**
     * Sets the value of a header to a number, in place of any it has.
     *
     * @param name the name of the header
     * @param value the value
     * @return these headers
     */
    Headers put(String name, long value);

    /**
     * Sets the values of a header, in place of any it has.
     *
     * @param name the name of the header
     * @param values the values
     * @return these headers
     */
    Headers putAll(String name, Collection<String> values);

    /**
     * @param name the name of the header
     * @return the values the header had, or null if it was absent
     */
    Collection<String> remove(String name);

    /**
     * @return the names of the headers that are present
     */
    Collection<String> getHeaderNames();

    /**
     * @return how many headers are present
     */
    int size();

    /**
     * Removes every header.
     *
     * @return these headers
     */
    Headers clear();

    /**
     * Calls the action once for each value of each header.
     *
     * @param action receives the name of the header and one of its values
     */
    default void forEach(BiConsumer<String, String> action) {
        for (var name : getHeaderNames()) {
            var values = get(name);
            if (values != null) {
                for (var value : List.copyOf(values)) {
                    action.accept(name, value);
                }
            }
        }
    }
}
