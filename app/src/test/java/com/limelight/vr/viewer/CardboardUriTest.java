package com.limelight.vr.viewer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

public class CardboardUriTest {
    private static final String CFG = "https://google.com/cardboard/cfg?p=" + CardboardDeviceParamsTest.IO_2015;

    /** Redirects from a table, and records every hop. */
    private static final class FakeRedirector implements CardboardUri.Redirector {
        final Map<String, String> table = new HashMap<>();
        final List<String> visited = new ArrayList<>();

        @Override
        public String redirectLocation(URI uri) {
            visited.add(uri.toString());
            return table.get(uri.toString());
        }
    }

    private static final CardboardUri.Redirector NO_NETWORK = new CardboardUri.Redirector() {
        @Override
        public String redirectLocation(URI uri) throws IOException {
            throw new IOException("network used for " + uri);
        }
    };

    @Test
    public void directLinksNeedNoNetwork() throws Exception {
        String[] links = {
                CFG,
                "http://google.com/cardboard/cfg?p=" + CardboardDeviceParamsTest.IO_2015,
                "www.google.com/cardboard/cfg/?p=" + CardboardDeviceParamsTest.IO_2015,
                "  HTTPS://Google.com/cardboard/cfg?x=1&p=" + CardboardDeviceParamsTest.IO_2015 + "&y  ",
        };
        byte[] expected = CardboardUri.decodeBase64Url(CardboardDeviceParamsTest.IO_2015);
        for (String link : links) {
            assertTrue(link, CardboardUri.isDirect(link));
            CardboardUri.Result r = CardboardUri.resolve(link, NO_NETWORK);
            assertFalse(r.originalCardboard);
            assertArrayEquals(link, expected, r.params);
            assertArrayEquals(link, expected, CardboardUri.resolveOffline(link).params);
        }
    }

    @Test
    public void originalCardboardLink() throws Exception {
        for (String link : new String[]{"https://g.co/cardboard", "g.co/cardboard", "http://g.co/cardboard/"}) {
            CardboardUri.Result r = CardboardUri.resolve(link, NO_NETWORK);
            assertTrue(link, r.originalCardboard);
            assertNull(r.params);
        }
    }

    @Test
    public void followsShortLinkRedirects() throws Exception {
        FakeRedirector f = new FakeRedirector();
        f.table.put("https://goo.gl/abc", "http://example.com/x");
        f.table.put("https://example.com/x", "/cardboard-path");
        f.table.put("https://example.com/cardboard-path", CFG);
        CardboardUri.Result r = CardboardUri.resolve("goo.gl/abc", f);
        assertArrayEquals(CardboardUri.decodeBase64Url(CardboardDeviceParamsTest.IO_2015), r.params);
        assertEquals(3, f.visited.size());
        // http hops are upgraded to https before they are opened.
        for (String v : f.visited) {
            assertTrue(v, v.startsWith("https://"));
        }
    }

    @Test
    public void redirectLimitsAndDeadEnds() throws IOException {
        FakeRedirector loop = new FakeRedirector();
        loop.table.put("https://a.example/1", "https://a.example/1");
        expectInvalid("https://a.example/1", loop);

        FakeRedirector chain = new FakeRedirector();
        for (int i = 0; i < 10; i++) {
            chain.table.put("https://a.example/" + i, "https://a.example/" + (i + 1));
        }
        expectInvalid("https://a.example/0", chain);
        assertEquals(CardboardUri.MAX_REDIRECTS, chain.visited.size());

        expectInvalid("https://example.com/not-a-viewer", new FakeRedirector());
        expectInvalid("https://google.com/cardboard/cfg", NO_NETWORK);
        expectInvalid("https://google.com/cardboard/cfg?p=", NO_NETWORK);
        expectInvalid("https://google.com/cardboard/cfg?p=a*b", NO_NETWORK);
        expectInvalid("", NO_NETWORK);
        expectInvalid("ftp://google.com/cardboard/cfg?p=AA", NO_NETWORK);
        expectInvalid("javascript:alert(1)", NO_NETWORK);
        try {
            CardboardUri.resolveOffline("https://goo.gl/abc");
            fail("short link resolved offline");
        } catch (CardboardUri.InvalidException expected) {
            // ok
        }
    }

    private static void expectInvalid(String link, CardboardUri.Redirector r) throws IOException {
        try {
            CardboardUri.resolve(link, r);
            fail("expected InvalidException for " + link);
        } catch (CardboardUri.InvalidException expected) {
            // ok
        }
    }

    @Test
    public void base64RoundTripAndAlphabets() throws Exception {
        Random rnd = new Random(1);
        for (int len = 0; len < 70; len++) {
            byte[] b = new byte[len];
            rnd.nextBytes(b);
            String enc = CardboardUri.encodeBase64Url(b);
            assertEquals(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b), enc);
            assertArrayEquals(b, CardboardUri.decodeBase64Url(enc));
            assertArrayEquals(b, CardboardUri.decodeBase64Url(java.util.Base64.getEncoder().encodeToString(b)));
        }
    }
}
