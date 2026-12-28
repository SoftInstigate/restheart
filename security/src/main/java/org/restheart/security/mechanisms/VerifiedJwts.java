/*-
 * ========================LICENSE_START=================================
 * restheart-security
 * %%
 * Copyright (C) 2018 - 2026 SoftInstigate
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
package org.restheart.security.mechanisms;

import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.auth0.jwt.interfaces.JWTVerifier;
import java.util.function.LongSupplier;
import org.restheart.cache.Cache;
import org.restheart.cache.CacheFactory;

/**
 * Remembers the tokens that were verified, so that a token a client sends with each request is decoded and its
 * signature checked once, and not at each request.
 *
 * <ul>
 * <li>The key is the whole token: a token is found only if it is, character by character, one already verified.</li>
 * <li>The expiration of a remembered token is checked each time. Once it has passed the token is forgotten and
 * goes through the verifier again, which refuses it.</li>
 * <li>A token the verifier refuses is not remembered.</li>
 * <li>At most {@code size} tokens are remembered, each one for {@code ttl} milliseconds at most: a client that
 * sends ever different tokens cannot fill the memory.</li>
 * </ul>
 *
 * <p>A token is valid until it expires, as without this class: there is no list of revoked tokens.</p>
 */
final class VerifiedJwts {
    private final JWTVerifier verifier;
    private final Cache<String, DecodedJWT> verified;
    private final LongSupplier clock;

    /**
     * @param verifier verifies a token in full
     * @param size how many tokens are remembered at most
     * @param ttl for how long a token is remembered at most, in milliseconds
     * @param clock the current time, in milliseconds since the epoch
     */
    VerifiedJwts(final JWTVerifier verifier, final long size, final long ttl, final LongSupplier clock) {
        this.verifier = verifier;
        this.verified = CacheFactory.createLocalCache(size, Cache.EXPIRE_POLICY.AFTER_WRITE, ttl);
        this.clock = clock;
    }

    /**
     * @param token the token, as the client sent it
     * @return the verified token
     * @throws JWTVerificationException if the token is not valid
     */
    DecodedJWT verify(final String token) throws JWTVerificationException {
        final var remembered = verified.get(token);

        if (remembered != null && remembered.isPresent()) {
            final var jwt = remembered.get();
            final var expiresAt = jwt.getExpiresAtAsInstant();
            if (expiresAt == null || clock.getAsLong() < expiresAt.toEpochMilli()) {
                return jwt;
            }
            verified.invalidate(token);
        }

        final var jwt = verifier.verify(token);
        verified.put(token, jwt);
        return jwt;
    }
}
