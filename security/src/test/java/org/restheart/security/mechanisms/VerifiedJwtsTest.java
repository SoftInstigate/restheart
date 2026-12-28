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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.exceptions.SignatureVerificationException;
import com.auth0.jwt.exceptions.TokenExpiredException;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.auth0.jwt.interfaces.JWTVerifier;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

public class VerifiedJwtsTest {
    private static final Algorithm KEY = Algorithm.HMAC256("C0mpl3x@JWT!Key$With@UpperAndLowercase123456");
    private static final Algorithm OTHER_KEY = Algorithm.HMAC256("An0ther@JWT!Key$With@UpperAndLowercase123456");

    /** The real verifier, counting how many tokens it verifies in full. */
    private static final class Counting implements JWTVerifier {
        private final JWTVerifier real = JWT.require(KEY).withIssuer("test").build();
        final AtomicInteger verifications = new AtomicInteger();

        @Override
        public DecodedJWT verify(final String token) throws JWTVerificationException {
            verifications.incrementAndGet();
            return real.verify(token);
        }

        @Override
        public DecodedJWT verify(final DecodedJWT jwt) throws JWTVerificationException {
            verifications.incrementAndGet();
            return real.verify(jwt);
        }
    }

    private static String token(final Algorithm key, final String subject, final Instant expiresAt) {
        var builder = JWT.create().withIssuer("test").withSubject(subject);
        if (expiresAt != null) {
            builder = builder.withExpiresAt(expiresAt);
        }
        return builder.sign(key);
    }

    @Test
    public void aTokenIsVerifiedInFullOnce_thenOnlyItsExpirationIsChecked() {
        final var verifier = new Counting();
        final var verified = new VerifiedJwts(verifier, 100, 60_000, System::currentTimeMillis);
        final var token = token(KEY, "alice", Instant.now().plusSeconds(600));

        final var first = verified.verify(token);
        assertEquals("alice", first.getSubject());
        for (int i = 0; i < 5; i++) {
            assertSame(first, verified.verify(token));
        }
        assertEquals(1, verifier.verifications.get());
    }

    @Test
    public void eachTokenIsVerifiedByItself() {
        final var verifier = new Counting();
        final var verified = new VerifiedJwts(verifier, 100, 60_000, System::currentTimeMillis);

        assertEquals("alice", verified.verify(token(KEY, "alice", Instant.now().plusSeconds(600))).getSubject());
        assertEquals("bob", verified.verify(token(KEY, "bob", Instant.now().plusSeconds(600))).getSubject());
        assertEquals(2, verifier.verifications.get());
    }

    @Test
    public void aTokenWithAWrongSignatureIsRefusedEachTime_alsoWhenTheGoodOneIsRemembered() {
        final var verifier = new Counting();
        final var verified = new VerifiedJwts(verifier, 100, 60_000, System::currentTimeMillis);
        final var expiresAt = Instant.now().plusSeconds(600);
        final var good = token(KEY, "alice", expiresAt);
        final var forged = token(OTHER_KEY, "alice", expiresAt);

        verified.verify(good);
        assertThrows(SignatureVerificationException.class, () -> verified.verify(forged));
        assertThrows(SignatureVerificationException.class, () -> verified.verify(forged));
        // the same header and payload, with the first character of the signature changed. Not the last one:
        // it carries two bits that are not part of the signature, and changing only those leaves it valid
        final int dot = good.lastIndexOf('.') + 1;
        final var tampered = good.substring(0, dot) + (good.charAt(dot) == 'A' ? "B" : "A") + good.substring(dot + 1);
        assertThrows(JWTVerificationException.class, () -> verified.verify(tampered));
        assertEquals(4, verifier.verifications.get(), "a refused token is not remembered");
    }

    @Test
    public void anExpiredTokenIsRefused() {
        final var verifier = new Counting();
        final var verified = new VerifiedJwts(verifier, 100, 60_000, System::currentTimeMillis);
        final var expired = token(KEY, "alice", Instant.now().minusSeconds(60));

        assertThrows(TokenExpiredException.class, () -> verified.verify(expired));
        assertThrows(TokenExpiredException.class, () -> verified.verify(expired));
        assertEquals(2, verifier.verifications.get());
    }

    @Test
    public void aRememberedTokenIsNotTrustedAfterItsExpiration() {
        final var verifier = new Counting();
        final var now = new AtomicLong(System.currentTimeMillis());
        final var verified = new VerifiedJwts(verifier, 100, 3_600_000, now::get);
        final var expiresAt = Instant.now().plusSeconds(600);
        final var token = token(KEY, "alice", expiresAt);

        verified.verify(token);
        now.set(expiresAt.toEpochMilli() - 1_000);
        verified.verify(token);
        assertEquals(1, verifier.verifications.get(), "before the expiration the token is remembered");

        // at the expiration and after it the token goes through the verifier, which decides
        now.set(expiresAt.toEpochMilli());
        verified.verify(token);
        assertEquals(2, verifier.verifications.get());
        now.set(expiresAt.toEpochMilli() + 60_000);
        verified.verify(token);
        assertEquals(3, verifier.verifications.get());
    }

    @Test
    public void aTokenWithoutExpirationIsRemembered() {
        final var verifier = new Counting();
        final var verified = new VerifiedJwts(verifier, 100, 60_000, System::currentTimeMillis);
        final var token = token(KEY, "alice", null);

        verified.verify(token);
        verified.verify(token);
        assertEquals(1, verifier.verifications.get());
    }

    @Test
    public void notMoreTokensThanTheSizeAreRemembered() throws Exception {
        final var verifier = new Counting();
        final var verified = new VerifiedJwts(verifier, 10, 60_000, System::currentTimeMillis);
        final var expiresAt = Instant.now().plusSeconds(600);
        final var tokens = new String[200];
        for (int i = 0; i < tokens.length; i++) {
            tokens[i] = token(KEY, "user" + i, expiresAt);
            verified.verify(tokens[i]);
        }
        assertEquals(200, verifier.verifications.get());

        // the cache evicts in the background: give it the time, then count how many are still remembered
        Thread.sleep(200);
        for (final var token : tokens) {
            verified.verify(token);
        }
        final int stillRemembered = 400 - verifier.verifications.get();
        org.junit.jupiter.api.Assertions.assertTrue(stillRemembered <= 20, stillRemembered + " tokens were still remembered, with a size of 10");
    }
}
