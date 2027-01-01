package tw.colin.shengjing;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import tw.colin.floatlyrics.core.SongMatcher;

/**
 * Shows the current song on the user's Discord profile, through the Discord app on this PC. The cover comes from the music
 * file if the user has set up a channel for that (CoverChannel), else from iTunes, else it is the app's own picture: the same
 * order as on the phone. Everything happens on threads of its own, so a slow Discord can never hold up the music.
 */
final class DiscordPresence {
    private static final String APP_ID = "1588216856454369282", APP_NAME = "Florics";
    /** The app's own picture: its name under Art Assets in the Discord Developer Portal. Discord ignores it until it is there. */
    private static final String PICTURE = "fusheng";
    private static final long SETTLE_MS = 500, GAP_MS = 2000, RETRY_MS = 30000, COVER_WAIT_MS = 1500;
    private static final int LISTENING = 2, SHOW_DETAILS = 2, MAX_URL = 256;

    private static final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "discord"));
    private static final ExecutorService web = Executors.newSingleThreadExecutor(r -> daemon(r, "covers"));
    private static volatile PresenceInfo wanted;
    private static volatile String error;
    private static boolean used;

    // worker thread only
    private static final DiscordPipe pipe = new DiscordPipe();
    private static PresenceInfo shown;
    private static String shownImage;
    private static long sentAt = -GAP_MS;
    private static Future<?> next;
    private static String coverUrl;
    private static long coverUntil, coverSince;
    private static boolean coverPending;
    private static volatile String coverKey = "";

    private static final Set<String> coverless = Collections.synchronizedSet(new HashSet<>());
    // web thread only
    private static CoverFinder finder;
    private static CoverUpload uploads;

    private DiscordPresence() {}

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    /** Why the song isn't on Discord, or null. */
    static String error() {
        return error;
    }

    static void playing(Song s, long posMs, long durMs) {
        used = true;
        want(PresenceInfo.of(s.title, s.artist, s.album, s.path, posMs, durMs, System.currentTimeMillis()));
    }

    static void nothing() {
        if (used) want(null);
    }

    /** The link to the user's channel was changed: look for the current song's cover again. */
    static void coversChanged() {
        web.execute(() -> {
            if (uploads != null) uploads.linkSaved();
        });
        worker.execute(() -> {
            coverKey = "";
            plan(0);
        });
    }

    /** Before the program ends. */
    static void quit() {
        wanted = null;
        if (used) try {
            worker.submit(() -> {
                sentAt = -GAP_MS;
                sync();
                pipe.close();
            }).get(1500, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
    }

    private static void want(PresenceInfo p) {
        wanted = p;
        worker.execute(() -> plan(p == null ? 0 : SETTLE_MS));
    }

    private static void plan(long ms) {
        if (next != null) next.cancel(false);
        ScheduledFuture<?> f = worker.schedule(DiscordPresence::sync, Math.max(0, ms), TimeUnit.MILLISECONDS);
        next = f;
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    private static void sync() {
        try {
            PresenceInfo w = wanted;
            String image = w == null ? null : image(w);
            if (w == null ? shown == null : w.same(shown) && image.equals(shownImage)) return;
            long wait = sentAt + GAP_MS - now();
            if (w != null && coverPending) wait = Math.max(wait, coverSince + COVER_WAIT_MS - now());
            if (wait > 0) {
                plan(wait);
                return;
            }
            if (w == null && !pipe.open()) {
                shown = null;
                return;
            }
            sentAt = now();
            String wrong = "Discord 沒有開著";
            if (pipe.open() || pipe.connect(APP_ID)) {
                JSONObject a = w == null ? null : activity(w, image);
                try {
                    wrong = pipe.show(a);
                } catch (IOException e) {                                // Discord was restarted: a new pipe, and once more
                    wrong = "Discord 沒有回應";
                    if (pipe.connect(APP_ID)) try {
                        wrong = pipe.show(a);
                    } catch (IOException again) {
                        pipe.close();
                    }
                }
            }
            error = w == null ? null : wrong;
            if (wrong == null || w == null) {
                shown = w;
                shownImage = image;
            } else {
                shown = null;
                plan(RETRY_MS);
            }
        } catch (RuntimeException | JSONException e) {
            error = "Discord 沒有回應";
        }
    }

    static JSONObject activity(PresenceInfo w, String image) throws JSONException {
        JSONObject a = new JSONObject().put("name", APP_NAME).put("type", LISTENING);
        if (w.title != null) a.put("details", w.title).put("status_display_type", SHOW_DETAILS);
        if (w.artist != null) a.put("state", w.artist);
        JSONObject as = new JSONObject().put("large_image", image);
        if (w.album != null) as.put("large_text", w.album);
        a.put("assets", as);
        JSONObject t = new JSONObject().put("start", w.start);
        if (w.end > 0) t.put("end", w.end);
        return a.put("timestamps", t);
    }

    /** The address of the song's cover, or the app's own picture as long as (or if) there is none. */
    private static String image(PresenceInfo w) {
        String link = CoverChannel.link();
        String key = link == null ? w.coverKey() : w.coverKey() + "\n" + w.file;
        if (!key.equals(coverKey) || coverUntil != 0 && System.currentTimeMillis() > coverUntil) {
            coverKey = key;
            coverUntil = 0;
            coverUrl = link == null ? covers().get(w.coverKey(), (String) null) : null;
            coverPending = coverUrl == null && (link != null || !coverless.contains(w.coverKey()));
            coverSince = now();
            if (coverPending) web.execute(() -> {
                if (key.equals(coverKey)) lookUp(key, w, link);
            });
        }
        return coverUrl == null ? PICTURE : coverUrl;
    }

    private static Prefs covers() {
        return Prefs.open("covers");
    }

    /** On the web thread: the cover in the file, then iTunes. */
    private static void lookUp(String key, PresenceInfo w, String link) {
        String own = null, found = null;
        try {
            own = link == null ? null : ownCover(w, link);
        } catch (RuntimeException ignored) {                            // its text could hold the link
        }
        String id = w.coverKey();
        try {
            found = own != null ? own : covers().get(id, (String) null);
            if (found == null && !coverless.contains(id)) {
                if (finder == null) finder = new CoverFinder(new SongMatcher(LyricsController.converter()));
                found = finder.find(w.track);
                if (found != null && found.length() > MAX_URL) found = null;
                if (found == null) coverless.add(id);
                else covers().put(id, found);
            }
        } catch (IOException | RuntimeException ignored) {              // offline: asked again the next time it plays
        }
        String url = found;
        long now = System.currentTimeMillis();
        long until = own == null ? 0 : Math.max(CoverUpload.expires(own) - CoverUpload.MARGIN_MS, now + CoverUpload.PAUSE_MS);
        worker.execute(() -> {
            if (!key.equals(coverKey)) return;
            coverUrl = url;
            coverUntil = until;
            coverPending = false;
            plan(0);
        });
    }

    private static String ownCover(PresenceInfo w, String link) {
        if (!link.equals(CoverChannel.link())) return null;
        byte[] pic = Ffmpeg.picture(w.file);
        if (pic == null) return null;
        if (uploads == null) uploads = new CoverUpload(new CoverChannel(), new CoverChannel.Net(), System::currentTimeMillis);
        return CoverChannel.forStatus(uploads.url(link, CoverChannel.hash(pic), () -> CoverChannel.jpeg(w.file)));
    }
}
