package com.limelight.vr.viewer;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Locale;

/**
 * Turns the text of a Cardboard viewer QR code into profile bytes, the same way the Cardboard
 * SDK does (sdk/qrcode/android/.../CardboardParamsUtils.java):
 *
 * <ul>
 *   <li>{@code https://google.com/cardboard/cfg?p=<base64url DeviceParams>}: the profile is in
 *   the link itself, no network needed.</li>
 *   <li>{@code https://g.co/cardboard}: the original 2014 Cardboard, which has no profile of
 *   its own.</li>
 *   <li>Anything else (usually a short link printed on the viewer): follow HTTPS redirects,
 *   at most 5, with HEAD requests and without reading any body, until one of the above.</li>
 * </ul>
 *
 * <p>Text without a scheme gets {@code https://}; {@code http://} is upgraded to https.
 */
public final class CardboardUri {
    public static final int MAX_REDIRECTS = 5;
    private static final int TIMEOUT_MS = 5000;

    /** Opens one hop; swapped out in tests. */
    public interface Redirector {
        /** Returns the Location of a 301/302/303/307/308 answer for {@code uri}, or null. */
        String redirectLocation(URI uri) throws IOException;
    }

    /** What a link points at. */
    public static final class Result {
        /** The profile bytes, or null for the original Cardboard (use the v1 preset). */
        public final byte[] params;
        public final boolean originalCardboard;

        private Result(byte[] params, boolean originalCardboard) {
            this.params = params;
            this.originalCardboard = originalCardboard;
        }
    }

    public static final class InvalidException extends Exception {
        private static final long serialVersionUID = 1L;

        InvalidException(String message) {
            super(message);
        }
    }

    private CardboardUri() {
    }

    /** True when {@code text} is a Cardboard link whose profile can be read without network. */
    public static boolean isDirect(String text) {
        try {
            URI u = normalize(text);
            return isConfigUri(u) || isOriginalUri(u);
        } catch (InvalidException e) {
            return false;
        }
    }

    /** Resolves without network; fails for links that need a redirect. */
    public static Result resolveOffline(String text) throws InvalidException {
        URI u = normalize(text);
        Result r = direct(u);
        if (r == null) {
            throw new InvalidException("not a Cardboard viewer link");
        }
        return r;
    }

    /** Resolves a QR code's text, following redirects through {@code redirector}. */
    public static Result resolve(String text, Redirector redirector)
            throws InvalidException, IOException {
        URI u = normalize(text);
        for (int hop = 0; ; hop++) {
            Result r = direct(u);
            if (r != null) {
                return r;
            }
            if (hop >= MAX_REDIRECTS) {
                throw new InvalidException("too many redirects");
            }
            String location = redirector.redirectLocation(u);
            if (location == null) {
                throw new InvalidException("not a Cardboard viewer link");
            }
            URI next;
            try {
                next = normalize(u.resolve(location.trim()).toString());
            } catch (IllegalArgumentException e) {
                throw new InvalidException("bad redirect");
            }
            if (next.equals(u)) {
                throw new InvalidException("redirect loop");
            }
            u = next;
        }
    }

    /** The real network hop: HEAD over HTTPS, no automatic redirects, body never read. */
    public static final Redirector HTTPS = new Redirector() {
        @Override
        public String redirectLocation(URI uri) throws IOException {
            if (!"https".equals(uri.getScheme())) {
                return null;
            }
            URL url = uri.toURL();
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(TIMEOUT_MS);
                c.setReadTimeout(TIMEOUT_MS);
                c.setRequestMethod("HEAD");
                c.setRequestProperty("Accept-Encoding", "");
                int code = c.getResponseCode();
                if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) {
                    return null;
                }
                return c.getHeaderField("Location");
            } finally {
                c.disconnect();
            }
        }
    };

    private static Result direct(URI u) throws InvalidException {
        if (isOriginalUri(u)) {
            return new Result(null, true);
        }
        if (isConfigUri(u)) {
            String p = queryParameter(u.getRawQuery(), "p");
            if (p == null || p.isEmpty()) {
                throw new InvalidException("link has no viewer profile");
            }
            return new Result(decodeBase64Url(p), false);
        }
        return null;
    }

    static URI normalize(String text) throws InvalidException {
        if (text == null) {
            throw new InvalidException("empty");
        }
        String s = text.trim();
        if (s.isEmpty()) {
            throw new InvalidException("empty");
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")) {
            s = "https://" + s.substring("http://".length());
        } else if (!lower.startsWith("https://")) {
            if (lower.matches("^[a-z][a-z0-9+.-]*:.*")) {
                throw new InvalidException("unsupported scheme");
            }
            s = "https://" + s;
        }
        try {
            URI u = new URI(s);
            if (u.getHost() == null) {
                throw new InvalidException("no host");
            }
            return u;
        } catch (URISyntaxException e) {
            throw new InvalidException("not a link");
        }
    }

    private static String host(URI u) {
        String h = u.getHost().toLowerCase(Locale.ROOT);
        return h.startsWith("www.") ? h.substring(4) : h;
    }

    private static String path(URI u) {
        String p = u.getPath() == null ? "" : u.getPath();
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private static boolean isConfigUri(URI u) {
        return "google.com".equals(host(u)) && "/cardboard/cfg".equals(path(u));
    }

    private static boolean isOriginalUri(URI u) {
        return "g.co".equals(host(u)) && "/cardboard".equals(path(u)) && u.getRawQuery() == null;
    }

    private static String queryParameter(String rawQuery, String name) {
        if (rawQuery == null) {
            return null;
        }
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            if (k.equals(name)) {
                return eq < 0 ? "" : percentDecode(part.substring(eq + 1));
            }
        }
        return null;
    }

    /** Percent decoding only; '+' stays '+', since it never appears in base64url anyway. */
    private static String percentDecode(String s) {
        if (s.indexOf('%') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    sb.append((char) (hi << 4 | lo));
                    i += 2;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /**
     * Base64url without padding, as the Cardboard SDK writes it. Also takes the standard
     * alphabet and trailing '=' padding, which some generators produce.
     */
    public static byte[] decodeBase64Url(String s) throws InvalidException {
        int len = s.length();
        while (len > 0 && s.charAt(len - 1) == '=') {
            len--;
        }
        if (len % 4 == 1) {
            throw new InvalidException("bad base64");
        }
        byte[] out = new byte[len * 3 / 4];
        if (out.length > CardboardDeviceParams.MAX_SIZE) {
            throw new InvalidException("profile too large");
        }
        int acc = 0;
        int bits = 0;
        int o = 0;
        for (int i = 0; i < len; i++) {
            int v = base64Value(s.charAt(i));
            if (v < 0) {
                throw new InvalidException("bad base64");
            }
            acc = acc << 6 | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out[o++] = (byte) (acc >> bits);
                acc &= (1 << bits) - 1;
            }
        }
        return out;
    }

    private static int base64Value(char c) {
        if (c >= 'A' && c <= 'Z') {
            return c - 'A';
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 26;
        }
        if (c >= '0' && c <= '9') {
            return c - '0' + 52;
        }
        if (c == '-' || c == '+') {
            return 62;
        }
        if (c == '_' || c == '/') {
            return 63;
        }
        return -1;
    }

    /** Encodes bytes as unpadded base64url; used to store an imported profile. */
    public static String encodeBase64Url(byte[] data) {
        final String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        StringBuilder sb = new StringBuilder((data.length * 4 + 2) / 3);
        int acc = 0;
        int bits = 0;
        for (byte b : data) {
            acc = acc << 8 | (b & 0xff);
            bits += 8;
            while (bits >= 6) {
                bits -= 6;
                sb.append(alphabet.charAt((acc >> bits) & 63));
            }
            acc &= (1 << bits) - 1;
        }
        if (bits > 0) {
            sb.append(alphabet.charAt((acc << (6 - bits)) & 63));
        }
        return sb.toString();
    }
}
