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
package org.restheart.handlers.injectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import org.junit.jupiter.api.Test;

public class DateHeaderTest {
    @Test
    public void theDateIsInTheFormatOfHttp() {
        assertEquals("Sun, 06 Nov 1994 08:49:37 GMT", DateHeader.date(784111777_000L));
        assertEquals("Sat, 26 Dec 2026 16:05:09 GMT", DateHeader.date(Instant.parse("2026-12-26T16:05:09.999Z").toEpochMilli()));
    }

    @Test
    public void theDateCanBeReadBack() {
        final long now = System.currentTimeMillis();
        final var read = ZonedDateTime.parse(DateHeader.date(now), DateTimeFormatter.RFC_1123_DATE_TIME);
        assertEquals(now / 1000, read.toEpochSecond());
    }

    @Test
    public void theResponsesOfASecondShareTheText() {
        final var first = DateHeader.date(1_000_000_000_100L);
        assertSame(first, DateHeader.date(1_000_000_000_900L));
        assertEquals("Sun, 09 Sep 2001 01:46:41 GMT", DateHeader.date(1_000_000_001_000L));
        assertEquals("Sun, 09 Sep 2001 01:46:40 GMT", DateHeader.date(1_000_000_000_000L));
    }
}
