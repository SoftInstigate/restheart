package org.restheart.accounts.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Locale;

import org.junit.jupiter.api.Test;

/** The email as user id is trimmed and lowercase (#846). */
class EmailsTest {
    @Test
    void lowercasesAndTrims() {
        assertEquals("mario@acme.com", Emails.normalize("  Mario@Acme.COM "));
    }

    @Test
    void leavesALowercaseEmailAsItIs() {
        assertEquals("mario@acme.com", Emails.normalize("mario@acme.com"));
    }

    @Test
    void nullStaysNull() {
        assertNull(Emails.normalize(null));
    }

    @Test
    void doesNotDependOnTheDefaultLocale() {
        // in Turkish "I".toLowerCase() is a dotless ı: the id must not change with the JVM's locale
        var before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            assertEquals("ilaria@acme.it", Emails.normalize("ILARIA@ACME.IT"));
        } finally {
            Locale.setDefault(before);
        }
    }
}
