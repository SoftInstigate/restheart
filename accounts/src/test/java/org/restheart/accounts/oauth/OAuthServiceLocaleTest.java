package org.restheart.accounts.oauth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.restheart.exchange.ServiceRequest;

import io.undertow.util.HeaderMap;
import io.undertow.util.Headers;

/**
 * The language of the OAuth login (#834): {@code ?locale} when the frontend knows it, else the
 * browser's {@code Accept-Language}, since the authorization is a navigation of the browser.
 */
class OAuthServiceLocaleTest {

    private static ServiceRequest<?> request(String locale, String... acceptLanguage) {
        var req = mock(ServiceRequest.class);

        Map<String, Deque<String>> params = new HashMap<>();
        if (locale != null) {
            params.put("locale", new ArrayDeque<>(List.of(locale)));
        }
        when(req.getQueryParameters()).thenReturn(params);

        var headers = new HeaderMap();
        for (var value : acceptLanguage) {
            headers.add(Headers.ACCEPT_LANGUAGE, value);
        }
        when(req.getHeaders()).thenReturn(headers);

        return req;
    }

    @Test
    void theQueryParameterWinsOverTheBrowser() throws Exception {
        assertEquals("it", OAuthService.localeOf(request("IT", "en-US,en;q=0.9")));
    }

    @Test
    void withoutTheParameterTheBrowserLanguageIsUsed() throws Exception {
        assertEquals("de", OAuthService.localeOf(request(null, "de-CH,de;q=0.9,en;q=0.8")));
        assertEquals("fr", OAuthService.localeOf(request(" ", "fr-FR")));
    }

    @Test
    void severalHeaderLinesAreReadAsOne() throws Exception {
        assertEquals("nl", OAuthService.localeOf(request(null, "en;q=0.5", "nl;q=0.9")));
    }

    @Test
    void noParameterAndNoHeaderGiveNoLanguage() throws Exception {
        assertNull(OAuthService.localeOf(request(null)));
        assertNull(OAuthService.localeOf(request(null, "*")));
        assertNull(OAuthService.localeOf(null));
    }

    @Test
    void aParameterThatIsNotALanguageIsRefused() {
        assertThrows(OAuthService.OAuthException.class, () -> OAuthService.localeOf(request("it-IT")));
        assertThrows(OAuthService.OAuthException.class, () -> OAuthService.localeOf(request("<script>")));
    }
}
