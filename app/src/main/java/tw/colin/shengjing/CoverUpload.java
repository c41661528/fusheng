package tw.colin.shengjing;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts the cover from a music file where Discord can show it: in a private channel of the user's own, through a webhook
 * they made there. Every picture is uploaded once; its message is remembered, because the addresses Discord gives out
 * expire and the message is where a fresh one comes from.
 *
 * The webhook's link is as good as a password for that channel, and a failed connection's message can contain the
 * address: nothing in here may log either, or let an exception out. Plain Java, so that the JVM tests can check it.
 */
final class CoverUpload {
    /** What is known about the last upload. */
    static final int OK = 1, NO_ANSWER = 2, SLOW_DOWN = 3, LINK_GONE = 4, REFUSED = 5;

    /** The address has to last a while longer than this, or a fresh one is asked for. */
    static final long MARGIN_MS = 60 * 60 * 1000L;
    /** How long the channel is left alone after it did not answer. */
    static final long PAUSE_MS = 10 * 60 * 1000L;
    /** The longest picture address Discord takes. */
    private static final int MAX_URL = 300;
    private static final int UNKNOWN_WEBHOOK = 10015;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static final Pattern LINK = Pattern.compile(
            "https://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/api/(?:v\\d{1,2}/)?webhooks/(\\d{15,22})/([A-Za-z0-9_-]{40,120})/?");
    private static final Pattern PICTURE = Pattern.compile("https://(?:cdn\\.discordapp\\.com|media\\.discordapp\\.net)/(\\S+)");
    private static final Pattern EXPIRES = Pattern.compile("[?&]ex=([0-9a-fA-F]{1,12})(?:&|$)");
    private static final Pattern ID = Pattern.compile("\\d{1,22}");

    interface Store {
        /** What was put there, or null. */
        String get(String key);

        /** value null: forget it. */
        void put(String key, String value);

        void outcome(String webhookId, int outcome, long now);
    }

    interface Web {
        /** body null: a GET. Throws when there is no answer; an error is an answer. */
        Reply send(String url, String contentType, byte[] body) throws IOException;
    }

    interface Clock {
        long now();
    }

    /** The picture to upload; only made when it is needed. */
    interface Picture {
        /** A JPEG, or null if the file's picture can't be read. */
        byte[] jpeg();
    }

    static final class Reply {
        final int code;
        final String body;
        /** The Retry-After header, or null. */
        final String retryAfter;

        Reply(int code, String body, String retryAfter) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.retryAfter = retryAfter;
        }
    }

    private final Store store;
    private final Web web;
    private final Clock clock;
    private long pausedUntil;
    private volatile String gone;                                       // the webhook that does not exist any more
    private final Set<String> refused = new HashSet<String>();      // pictures Discord did not want, until the app restarts

    CoverUpload(Store store, Web web, Clock clock) {
        this.store = store;
        this.web = web;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ the link

    /** The webhook link in its one usual form, or null if this is not a Discord webhook link. */
    static String link(String text) {
        Matcher m = LINK.matcher(text == null ? "" : text.trim());
        return m.matches() ? "https://discord.com/api/v10/webhooks/" + m.group(1) + "/" + m.group(2) : null;
    }

    /** The public half of the link: says which webhook it is, but does not let anyone use it. */
    static String webhookId(String link) {
        Matcher m = LINK.matcher(link == null ? "" : link);
        return m.matches() ? m.group(1) : "";
    }

    /** When the address stops working, or 0 if it does not say. */
    static long expires(String url) {
        Matcher m = EXPIRES.matcher(url == null ? "" : url);
        return m.find() ? Long.parseLong(m.group(1), 16) * 1000 : 0;
    }

    /**
     * The picture's address the way it goes into the status: in Discord's own short form, "mp:attachments/…", or as a link to
     * its picture server. Both keep the whole query, because Discord shows nobody the picture without the signature in it.
     * The link Discord gives out itself, on cdn.discordapp.com, left a blank where the cover should be.
     *
     * @return null if this is not a picture on Discord, or gets longer than Discord takes
     */
    static String forStatus(String url, boolean asLink) {
        Matcher m = PICTURE.matcher(url == null ? "" : url);
        if (!m.matches()) return null;
        String s = (asLink ? "https://media.discordapp.net/" : "mp:") + m.group(1);
        return s.length() > MAX_URL ? null : s;
    }

    /** The user saved a link: try it, even if it is the one that did not work before. */
    void linkSaved() {
        gone = null;
    }

    // ------------------------------------------------------------------ the picture

    /**
     * An address of the picture that works for a while, or null when the channel can't provide one now. Blocks.
     *
     * @param hash of the picture in the file
     */
    String url(String link, String hash, Picture picture) {
        link = link(link);
        if (link == null) return null;
        String id = webhookId(link), key = id + "/" + hash;
        String known = store.get(key);
        int bar = known == null ? -1 : known.indexOf('|');
        if (bar > 0 && expires(known.substring(bar + 1)) - MARGIN_MS > clock.now()) return known.substring(bar + 1);
        if (id.equals(gone) || clock.now() < pausedUntil) return null;
        if (bar > 0) {
            Reply r = send(id, link + "/messages/" + known.substring(0, bar), null, null);
            if (r == null) return null;
            if (r.code == 200) {
                String url = remember(key, r.body);
                if (url != null) return url;                // else somebody took the picture out of the message
            } else if (r.code != 404) {
                failed(id, r);
                return null;
            } else if (errorCode(r.body) == UNKNOWN_WEBHOOK) {
                failed(id, r);
                return null;
            }
            store.put(key, null);
        }
        if (refused.contains(key)) return null;
        byte[] jpeg = picture.jpeg();
        if (jpeg == null) return null;
        String boundary = boundary(jpeg);
        Reply r = send(id, link + "?wait=true", "multipart/form-data; boundary=" + boundary, form(boundary, jpeg));
        if (r == null) return null;
        if (r.code == 200) {
            String url = remember(key, r.body);
            store.outcome(id, url == null ? REFUSED : OK, clock.now());
            if (url == null) refused.add(key);
            return url;
        }
        if (failed(id, r) == REFUSED) refused.add(key);
        return null;
    }

    /** null: no answer, and it will not be asked again for a while. */
    private Reply send(String id, String url, String contentType, byte[] body) {
        try {
            return web.send(url, contentType, body);
        } catch (IOException | RuntimeException e) {
            pausedUntil = clock.now() + PAUSE_MS;
            store.outcome(id, NO_ANSWER, clock.now());
            return null;
        }
    }

    private int failed(String id, Reply r) {
        int what;
        if (r.code == 429) {
            what = SLOW_DOWN;
            pausedUntil = clock.now() + waitMs(r);
        } else if (r.code == 401 || r.code == 403 || r.code == 404) {
            what = LINK_GONE;
            gone = id;
        } else if (r.code >= 500) {
            what = NO_ANSWER;
            pausedUntil = clock.now() + PAUSE_MS;
        } else what = REFUSED;
        store.outcome(id, what, clock.now());
        return what;
    }

    /** As long as Discord says, whichever of the two places says longer. */
    private static long waitMs(Reply r) {
        double s = -1;
        try {
            s = new JSONObject(r.body).optDouble("retry_after", -1);
        } catch (JSONException ignored) {
        }
        if (r.retryAfter != null) try {
            s = Math.max(s, Double.parseDouble(r.retryAfter.trim()));
        } catch (NumberFormatException ignored) {
        }
        return s >= 0 ? (long) Math.ceil(s * 1000) : PAUSE_MS;       // NaN fails the comparison too
    }

    private static int errorCode(String body) {
        try {
            return new JSONObject(body).optInt("code", 0);
        } catch (JSONException e) {
            return 0;
        }
    }

    /** Keeps the message's id and the picture's address; returns the address, or null if the message has none. */
    private String remember(String key, String message) {
        try {
            JSONObject o = new JSONObject(message);
            JSONArray files = o.optJSONArray("attachments");
            JSONObject f = files == null ? null : files.optJSONObject(0);
            String id = o.optString("id", ""), url = f == null ? "" : f.optString("url", "");
            if (!ID.matcher(id).matches() || url.length() > MAX_URL || !PICTURE.matcher(url).matches()) return null;
            store.put(key, id + "|" + url);
            return url;
        } catch (JSONException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the request

    /** 4096: no notification for every cover. The message has no text, and the file's name says nothing. */
    private static final String MESSAGE = "{\"flags\":4096,\"attachments\":[{\"id\":0,\"filename\":\"cover.jpg\"}]}";

    private static String boundary(byte[] jpeg) {
        return "cover" + Integer.toHexString(java.util.Arrays.hashCode(jpeg)) + Long.toHexString(System.nanoTime());
    }

    static byte[] form(String boundary, byte[] jpeg) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(jpeg.length + 600);
        add(b, ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"payload_json\"\r\n"
                + "Content-Type: application/json\r\n\r\n" + MESSAGE + "\r\n--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"files[0]\"; filename=\"cover.jpg\"\r\n"
                + "Content-Type: image/jpeg\r\n\r\n").getBytes(UTF8));
        add(b, jpeg);
        add(b, ("\r\n--" + boundary + "--\r\n").getBytes(UTF8));
        return b.toByteArray();
    }

    private static void add(ByteArrayOutputStream b, byte[] x) {
        b.write(x, 0, x.length);
    }

    /** The real thing. */
    static final class Net implements Web {
        private static final int MAX_ANSWER = 256 * 1024;

        @Override
        public Reply send(String url, String contentType, byte[] body) throws IOException {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);        // the link goes to Discord and nowhere else
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "Florics (Android)");
            c.setRequestProperty("Accept", "application/json");
            InputStream in = null;
            try {
                if (body != null) {
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", contentType);
                    c.setFixedLengthStreamingMode(body.length);
                    OutputStream out = c.getOutputStream();
                    try {
                        out.write(body);
                    } finally {
                        out.close();
                    }
                }
                int code = c.getResponseCode();
                in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while (in != null && (n = in.read(buf)) > 0) {
                    if (b.size() + n > MAX_ANSWER) throw new IOException("answer too long");
                    b.write(buf, 0, n);
                }
                return new Reply(code, new String(b.toByteArray(), UTF8), c.getHeaderField("Retry-After"));
            } finally {
                if (in != null) try {
                    in.close();
                } catch (IOException ignored) {
                }
                c.disconnect();
            }
        }
    }
}
