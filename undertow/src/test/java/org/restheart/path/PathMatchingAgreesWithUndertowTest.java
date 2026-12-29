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
package org.restheart.path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

/**
 * The classes in this package are a copy of Undertow's, and a copy can drift from its original
 * without anything saying so. This is where the two are held together: for the same registered
 * paths and the same request path, the copy must answer exactly what Undertow 2.4 answers.
 *
 * <p>The test lives as long as undertow-core is on the classpath of commons. When it goes, the
 * expected values it has pinned by then become the specification.</p>
 */
class PathMatchingAgreesWithUndertowTest {
    private static final List<String> PREFIXES = List.of("/", "/a", "/a/b", "/a/b/c", "/ab", "/coll", "/coll/", "db/coll", "/x//y", "/long/path/with/many/segments");

    private static final List<String> EXACT = List.of("/a", "/a/b/", "/exact", "exact2", "/coll/_size");

    private static final List<String> TEMPLATES = List.of("/{tenant}/coll", "/{tenant}/coll/{id}", "/t/{a}/{b}", "/t/fixed/{b}", "/files/*",
            "/plain", "/{only}", "/trailing/{id}/", "noslash/{x}", "/t/{a}/x/{b}/y");

    private static final List<String> PROBES = List.of("", "/", "//", "/a", "/a/", "/a/b", "/a/b/", "/a/b/c", "/a/b/c/d", "/a/bc", "/ab", "/abc", "/ab/c",
            "/coll", "/coll/", "/coll/doc", "/coll/_size", "/db/coll", "/db/coll/doc", "/x//y", "/x//y/z", "/x/y", "/exact", "/exact/", "/exact2", "/other",
            "/long/path/with/many/segments", "/long/path/with/many/segments/more", "/long/path/with/many", "/t/1/2", "/t/1/2/", "/t/fixed/2", "/t/1/x/2/y",
            "/t/1/x/2/z", "/acme/coll", "/acme/coll/42", "/acme/coll/42/extra", "/files/a/b/c.txt", "/files/", "/files", "/plain", "/plain/", "/single",
            "/trailing/7/", "/trailing/7", "/noslash/9", "/a%20b/c", "/a?x=1", "/è/coll");

    @Test
    void prefixAndExactPathsMatchAsInUndertow() {
        var ours = new PathMatcher<String>("default");
        var theirs = new io.undertow.util.PathMatcher<String>("default");

        for (var p : PREFIXES) {
            ours.addPrefixPath(p, "prefix " + p);
            theirs.addPrefixPath(p, "prefix " + p);
        }
        for (var p : EXACT) {
            ours.addExactPath(p, "exact " + p);
            theirs.addExactPath(p, "exact " + p);
        }

        assertEquals(new TreeMap<>(theirs.getPaths()), new TreeMap<>(ours.getPaths()));
        assertEquals(theirs.getExactPathMatchesSet(), ours.getExactPathMatchesSet());
        assertEquals(theirs.getPathMatchesSet(), ours.getPathMatchesSet());

        for (var probe : PROBES) {
            var expected = theirs.match(probe);
            var actual = ours.match(probe);
            assertEquals(expected.getValue(), actual.getValue(), "value for " + probe);
            assertEquals(expected.getMatched(), actual.getMatched(), "matched for " + probe);
            assertEquals(expected.getRemaining(), actual.getRemaining(), "remaining for " + probe);
            assertEquals(theirs.getExactPath(probe), ours.getExactPath(probe), "exact path for " + probe);
            assertEquals(theirs.getPrefixPath(probe), ours.getPrefixPath(probe), "prefix path for " + probe);
        }
    }

    @Test
    void removedPathsStopMatchingAsInUndertow() {
        var ours = new PathMatcher<String>();
        var theirs = new io.undertow.util.PathMatcher<String>();

        for (var p : PREFIXES) {
            ours.addPrefixPath(p, p);
            theirs.addPrefixPath(p, p);
        }
        for (var p : EXACT) {
            ours.addExactPath(p, p);
            theirs.addExactPath(p, p);
        }

        // the default handler too: "/" as a prefix replaces it, and removing "/" clears it
        for (var removed : List.of("/a/b", "/coll/", "/")) {
            ours.removePrefixPath(removed);
            theirs.removePrefixPath(removed);
        }
        ours.removeExactPath("/exact");
        theirs.removeExactPath("/exact");

        for (var probe : PROBES) {
            var expected = theirs.match(probe);
            var actual = ours.match(probe);
            assertEquals(expected.getValue(), actual.getValue(), "value for " + probe);
            assertEquals(expected.getMatched(), actual.getMatched(), "matched for " + probe);
            assertEquals(expected.getRemaining(), actual.getRemaining(), "remaining for " + probe);
        }

        ours.clearPaths();
        theirs.clearPaths();
        assertNull(ours.match("/a").getValue());
        assertNull(theirs.match("/a").getValue());
    }

    @Test
    void emptyPathsAreRefusedAsInUndertow() {
        var ours = new PathMatcher<String>();
        var theirs = new io.undertow.util.PathMatcher<String>();

        assertThrows(IllegalArgumentException.class, () -> theirs.addPrefixPath("", "x"));
        assertThrows(IllegalArgumentException.class, () -> ours.addPrefixPath("", "x"));
        assertThrows(IllegalArgumentException.class, () -> theirs.addExactPath("", "x"));
        assertThrows(IllegalArgumentException.class, () -> ours.addExactPath("", "x"));
        assertThrows(IllegalArgumentException.class, () -> theirs.removePrefixPath(null));
        assertThrows(IllegalArgumentException.class, () -> ours.removePrefixPath(null));
    }

    @Test
    void templatesMatchAsInUndertow() {
        var ours = new PathTemplateMatcher<String>();
        var theirs = new io.undertow.util.PathTemplateMatcher<String>();

        for (var t : TEMPLATES) {
            ours.add(t, "template " + t);
            theirs.add(t, "template " + t);
        }

        for (var probe : PROBES) {
            var expected = theirs.match(probe);
            var actual = ours.match(probe);
            if (expected == null) {
                assertNull(actual, "no match expected for " + probe);
            } else {
                assertNotNull(actual, "match expected for " + probe);
                assertEquals(expected.getValue(), actual.getValue(), "value for " + probe);
                assertEquals(expected.getMatchedTemplate(), actual.getMatchedTemplate(), "template for " + probe);
                assertEquals(expected.getParameters(), actual.getParameters(), "parameters for " + probe);
                // the order of the parameters is part of the contract: the map is a LinkedHashMap
                assertEquals(new ArrayList<>(expected.getParameters().keySet()), new ArrayList<>(actual.getParameters().keySet()), "order for " + probe);
            }
        }

        for (var t : TEMPLATES) {
            assertEquals(theirs.get(t), ours.get(t), "get " + t);
        }

        ours.remove("/t/fixed/{b}");
        theirs.remove("/t/fixed/{b}");
        assertEquals(theirs.match("/t/fixed/2").getValue(), ours.match("/t/fixed/2").getValue());
    }

    @Test
    void templatesAreParsedComparedAndRefusedAsInUndertow() {
        for (var a : TEMPLATES) {
            var ourA = PathTemplate.create(a);
            var theirA = io.undertow.util.PathTemplate.create(a);
            assertEquals(theirA.getBase(), ourA.getBase(), "base of " + a);
            assertEquals(theirA.getTemplateString(), ourA.getTemplateString(), "string of " + a);
            assertEquals(theirA.getParameterNames(), ourA.getParameterNames(), "parameters of " + a);

            for (var b : TEMPLATES) {
                var expected = Integer.signum(theirA.compareTo(io.undertow.util.PathTemplate.create(b)));
                assertEquals(expected, Integer.signum(ourA.compareTo(PathTemplate.create(b))), a + " compared to " + b);
            }

            for (var probe : PROBES) {
                var expectedParams = new TreeMap<String, String>();
                var actualParams = new TreeMap<String, String>();
                // PathTemplate.matches expects a path that is not empty: PathTemplateMatcher normalizes it first
                var path = probe.isEmpty() ? "/" : probe;
                assertEquals(theirA.matches(path, expectedParams), ourA.matches(path, actualParams), a + " matches " + path);
                assertEquals((Map<String, String>) expectedParams, actualParams, a + " parameters for " + path);
            }
        }

        for (var broken : List.of("/a/{open", "/a/{x}y", "/{a}{b}")) {
            assertThrows(RuntimeException.class, () -> io.undertow.util.PathTemplate.create(broken), "Undertow refuses " + broken);
            assertThrows(IllegalArgumentException.class, () -> PathTemplate.create(broken), "the copy refuses " + broken);
        }
        assertThrows(IllegalArgumentException.class, () -> io.undertow.util.PathTemplate.create(null));
        assertThrows(IllegalArgumentException.class, () -> PathTemplate.create(null));

        var ours = new PathTemplateMatcher<String>().add("/dup/{a}", "one");
        var theirs = new io.undertow.util.PathTemplateMatcher<String>().add("/dup/{a}", "one");
        assertThrows(IllegalStateException.class, () -> theirs.add("/dup/{b}", "two"));
        assertThrows(IllegalStateException.class, () -> ours.add("/dup/{b}", "two"));
    }
}
