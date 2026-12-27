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
package org.restheart.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.restheart.http.HttpExchange;

public class PipelinedHandlerDescribeTest {
    private static class First extends PipelinedHandler {
        @Override
        public void handleRequest(final HttpExchange exchange) throws Exception {
            next(exchange);
        }
    }

    private static class Second extends First {
    }

    private static class Third extends First {
    }

    @Test
    public void theHandlersOfAPipelineInTheOrderTheyRun() {
        assertEquals("First", new First().describe());
        assertEquals("First > Second > Third", PipelinedHandler.pipe(new First(), new Second(), new Third()).describe());
    }

    @Test
    public void whatAHandlerRunsInsideItselfIsInParentheses() {
        final var wrapped = PipelinedHandler.pipe(new Second(), new Third());
        final var pipeline = PipelinedHandler.pipe(new First(), PipelinedWrappingHandler.wrap(wrapped), new Third());
        assertEquals("First > PipelinedWrappingHandler(Second > Third) > Third", pipeline.describe());
    }

    @Test
    public void aHandlerWithoutANameOfItsOwnHasThatOfItsClass() {
        final var anonymous = new PipelinedHandler() {
            @Override
            public void handleRequest(final HttpExchange exchange) {
            }
        };
        assertEquals("PipelinedHandlerDescribeTest$1", anonymous.describe());
    }
}
