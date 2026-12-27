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
package org.restheart.utils;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.ByteArrayRequest;
import org.restheart.exchange.ByteArrayResponse;
import org.restheart.plugins.ByteArrayService;
import org.restheart.plugins.InterceptPoint;
import org.restheart.plugins.Plugin;
import org.restheart.plugins.RegisterPlugin;

public class PluginUtilsNameTest {
    @RegisterPlugin(name = "annotated", description = "a test service", dontIntercept = {InterceptPoint.RESPONSE, InterceptPoint.REQUEST_AFTER_AUTH})
    private static class Annotated implements ByteArrayService {
        @Override
        public void handle(final ByteArrayRequest request, final ByteArrayResponse response) {
        }
    }

    private static class Plain implements ByteArrayService {
        @Override
        public void handle(final ByteArrayRequest request, final ByteArrayResponse response) {
        }
    }

    private static class Named implements Plugin {
        @SuppressWarnings("unused")
        private final String name;

        Named(final String name) {
            this.name = name;
        }
    }

    @Test
    public void theNameIsThatOfTheAnnotation() {
        assertEquals("annotated", PluginUtils.name(new Annotated()));
        assertEquals("annotated", PluginUtils.name(new Annotated()));
    }

    @Test
    public void withoutTheAnnotationTheNameIsThatOfEachInstance() {
        assertEquals("first", PluginUtils.name(new Named("first")));
        assertEquals("second", PluginUtils.name(new Named("second")));
    }

    @Test
    public void theInterceptPointsAreThoseOfTheAnnotation_andACallerCannotChangeThem() {
        final var points = PluginUtils.dontIntercept(new Annotated());
        assertArrayEquals(new InterceptPoint[] {InterceptPoint.RESPONSE, InterceptPoint.REQUEST_AFTER_AUTH}, points);
        points[0] = InterceptPoint.ANY;
        assertNotSame(points, PluginUtils.dontIntercept(new Annotated()));
        assertEquals(InterceptPoint.RESPONSE, PluginUtils.dontIntercept(new Annotated())[0]);
        assertEquals(0, PluginUtils.dontIntercept(new Plain()).length);
    }

    @RegisterPlugin(name = "notIntercepted", description = "a test service", dontIntercept = InterceptPoint.ANY)
    private static class NotIntercepted implements ByteArrayService {
        @Override
        public void handle(final ByteArrayRequest request, final ByteArrayResponse response) {
        }
    }

    @Test
    public void aServiceIsNotInterceptedAtThePointsOfItsAnnotation_andAtNoneWithAny() {
        assertTrue(PluginUtils.dontIntercept(new Annotated(), InterceptPoint.RESPONSE));
        assertTrue(PluginUtils.dontIntercept(new Annotated(), InterceptPoint.REQUEST_AFTER_AUTH));
        assertFalse(PluginUtils.dontIntercept(new Annotated(), InterceptPoint.REQUEST_BEFORE_EXCHANGE_INIT));
        assertTrue(PluginUtils.dontIntercept(new NotIntercepted(), InterceptPoint.REQUEST_BEFORE_EXCHANGE_INIT));
        assertFalse(PluginUtils.dontIntercept(new Plain(), InterceptPoint.RESPONSE));
        assertFalse(PluginUtils.dontIntercept(null, InterceptPoint.RESPONSE));
    }
}
