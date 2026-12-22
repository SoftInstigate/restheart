/*-
 * ========================LICENSE_START=================================
 * restheart-core
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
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
package org.restheart.handlers;

import org.restheart.http.HttpExchange;

/**
 * Moves the request to a thread that is allowed to block, a virtual one, when it is not on one
 * already: see {@link HttpExchange#runBlocking}.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
public class WorkingThreadsPoolDispatcher extends PipelinedHandler {
    /** To be put in a pipe. */
    public WorkingThreadsPoolDispatcher() {
        this(null);
    }

    /**
     * @param next what to run on that thread
     */
    public WorkingThreadsPoolDispatcher(final PipelinedHandler next) {
        super(next);
    }

    @Override
    public void handleRequest(final HttpExchange exchange) throws Exception {
        exchange.runBlocking(() -> next(exchange));
    }
}
