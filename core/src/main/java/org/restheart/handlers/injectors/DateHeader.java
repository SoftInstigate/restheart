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

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.restheart.exchange.ServiceRequest;
import org.restheart.exchange.ServiceResponse;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.WildcardInterceptor;

import com.google.common.net.HttpHeaders;


/**
 * Sets the Date response header
 *
 * According to the HTTP specification, the `Date` header should be included in all responses,
 * except when the server lacks an accurate clock.
 *
 * In Undertow, the `Date` header is added via {@code ThreadLocal<SimpleDateFormat>}.
 * However, this approach is not optimal for virtual threads.
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 */
@RegisterPlugin(name = "dateHeader", description = "Sets the Date response header", enabledByDefault = true, requiredinterceptor = true)
public class DateHeader implements WildcardInterceptor {
    private static final String DATE = HttpHeaders.DATE;
    private static final String RFC1123_PATTERN = "EEE, dd MMM yyyy HH:mm:ss z";
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern(RFC1123_PATTERN, Locale.US);
    private static final ZoneId GMT = ZoneId.of("GMT");

    /** The text of a second: the header has no fractions, so all the responses of a second share it. */
    private record Formatted(long second, String text) {
    }

    private static volatile Formatted last = new Formatted(-1, null);

    @Override
    public void handle(ServiceRequest<?> request, ServiceResponse<?> response) throws Exception {
        response.headers().add(DATE, date(System.currentTimeMillis()));
    }

    /**
     * @param millis the time, in milliseconds since the epoch
     * @return the value of the Date header for that time
     */
    static String date(final long millis) {
        final long second = Math.floorDiv(millis, 1000);
        var formatted = last;
        if (formatted.second != second) {
            formatted = new Formatted(second, FORMATTER.format(Instant.ofEpochSecond(second).atZone(GMT)));
            last = formatted;
        }
        return formatted.text;
    }

    @Override
    public boolean resolve(ServiceRequest<?> request, ServiceResponse<?> response) {
        return true;
    }
}
