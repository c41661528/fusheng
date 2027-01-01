package tw.colin.shengjing;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import tw.colin.floatlyrics.core.ChineseConverter;
import tw.colin.floatlyrics.core.SongMatcher;

/**
 * Shows the current song on the user's Discord profile through the Discord Social SDK; the native half is
 * src/main/cpp/discord_jni.cpp. The Discord app on the phone does the talking: it has to be installed and signed
 * in, and there is no account linking and no token here. The cover comes from the music file if the user has set up a
 * channel for that (CoverChannel), else from iTunes, else it is the app's own picture.
 *
 * The SDK is loaded when the first song plays, and everything to do with it happens on one thread of its own, so
 * that a slow Discord can never hold up the music. In a build without the SDK all of this quietly does nothing.
 */
final class DiscordPresence {
    private static final String TAG = "FuShengDiscord";
    private static final String SDK_INIT = "com.discord.socialsdk.DiscordSocialSdkInit";
    /** Skipping through songs must not flood Discord: let things settle first, then keep a distance. */
    private static final long SETTLE_MS = 500, GAP_MS = 2000;
    private static final long PUMP_MS = 500, PUMP_AFTER_MS = 5000, RETRY_MS = 30000;
    /** How long a new song waits for its cover, before it is shown with the app's picture for the time being. */
    private static final long COVER_WAIT_MS = 1500;
    /** The app's own picture: its name under Art Assets in the Discord Developer Portal. */
    private static final String PICTURE = "fusheng";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static Boolean builtIn;
    private static Handler worker;
    private static volatile boolean broken;
    private static volatile PresenceInfo wanted;
    private static volatile String error;

    // worker thread only
    private static PresenceInfo shown;
    private static boolean retry;
    private static long sentAt = -GAP_MS;
    private static String shownImage;
    private static SharedPreferences covers;            // song -> address of its cover
    private static CoverFinder finder;
    private static CoverUpload uploads;                 // used on the web thread
    private static Context ctx;
    private static final Set<String> coverless = Collections.synchronizedSet(new HashSet<String>());     // looked for since the app started, in vain
    private static String coverUrl;
    private static long coverUntil;                     // when to look again, because the address expires; 0 = never
    private static long coverSince;
    private static boolean coverPending;
    private static volatile String coverKey = "";
    private static final ExecutorService web = Executors.newSingleThreadExecutor();

    private DiscordPresence() {}

    /**
     * What the SDK is given as the app's activity. It ties its connection to Discord to that activity, so with the real
     * one the status would vanish when the app is swiped away while the music plays on, and there would be none at all
     * for a song started from the widget. This one is never on screen: it only passes everything on to a context that
     * lives as long as the process.
     */
    private static final class Host extends Activity {
        Host(Context app) {
            attachBaseContext(app.createConfigurationContext(app.getResources().getConfiguration()));
        }
    }

    /** Whether this build has the SDK in it, and it works on this phone. */
    static boolean available() {
        if (builtIn == null) {
            try {
                Class.forName(SDK_INIT, false, DiscordPresence.class.getClassLoader());
                builtIn = true;
            } catch (ClassNotFoundException e) {
                builtIn = false;
            }
        }
        return builtIn && !broken;
    }

    /** Why Discord did not take the last update, or null. */
    static String error() {
        return error;
    }

    static void playing(Context c, Song s, long posMs, long durMs) {
        if (!available()) return;
        if (worker == null) start(c.getApplicationContext());
        want(PresenceInfo.of(s.title, s.artist, s.album, s.uri.toString(), posMs, durMs, System.currentTimeMillis()));
    }

    static void nothing() {
        if (worker != null) want(null);
    }

    /** The link to the user's channel, or how its pictures are given to Discord, was changed: look for the current song's cover again. */
    static void coversChanged() {
        if (worker == null) return;
        worker.post(new Runnable() {
            @Override
            public void run() {
                coverKey = "";
                if (uploads != null) uploads.linkSaved();
            }
        });
        worker.removeCallbacks(sync);
        worker.post(sync);
    }

    private static void want(PresenceInfo p) {
        wanted = p;
        worker.removeCallbacks(sync);
        worker.postDelayed(sync, p == null ? 0 : SETTLE_MS);
    }

    private static void start(final Context app) {
        HandlerThread t = new HandlerThread("discord");
        t.start();
        worker = new Handler(t.getLooper());
        worker.post(new Runnable() {
            @Override
            public void run() {
                try {
                    long id = Long.parseLong(app.getString(R.string.discord_app_id).trim());
                    if (id == 0) throw new IllegalStateException("no application id");
                    // by name, so that the app also compiles without the SDK; this loads the SDK's own library too
                    Class.forName(SDK_INIT).getMethod("setEngineActivity", Activity.class).invoke(null, new Host(app));
                    System.loadLibrary("fusheng_discord");
                    ctx = app;
                    covers = app.getSharedPreferences("covers", Context.MODE_PRIVATE);
                    uploads = new CoverUpload(new CoverChannel(app), new CoverUpload.Net(), new CoverUpload.Clock() {
                        @Override
                        public long now() {
                            return System.currentTimeMillis();
                        }
                    });
                    finder = new CoverFinder(new SongMatcher(new ChineseConverter(new ChineseConverter.Opener() {
                        @Override
                        public InputStream open() throws IOException {
                            return app.getAssets().open("s2tw.txt");
                        }
                    })));
                    nativeStart(id, utf8(app.getString(R.string.app_name)));
                } catch (Exception | LinkageError e) {
                    broken = true;
                    Log.w(TAG, "the Discord SDK does not work here", e);
                }
            }
        });
    }

    private static final Runnable sync = new Runnable() {
        @Override
        public void run() {
            if (broken) return;
            PresenceInfo w = wanted;
            String image = w == null ? null : image(w);
            if (w == null ? shown == null : !retry && w.same(shown) && image.equals(shownImage)) return;
            long now = SystemClock.uptimeMillis(), wait = sentAt + GAP_MS - now;
            if (w != null && coverPending) wait = Math.max(wait, coverSince + COVER_WAIT_MS - now);
            if (wait > 0) {
                worker.postDelayed(this, wait);
                return;
            }
            sentAt = now;
            shown = w;
            shownImage = image;
            retry = false;
            if (w == null) {
                error = null;
                nativeClear();
                Log.i(TAG, "cleared");
            } else nativeShow(utf8(w.title), utf8(w.artist), utf8(w.album), utf8(image), w.start, w.end);
            worker.removeCallbacks(pump);
            worker.post(pump);
        }
    };

    /** The address of the song's cover, or the app's own picture as long as (or if) there is none. */
    private static String image(final PresenceInfo w) {
        final String link = CoverChannel.link(ctx);
        final boolean asLink = Settings.get(ctx).getBoolean(Settings.DISCORD_COVER_LINK, false);
        // with a channel, two files with the same tags may have different pictures
        final String key = link == null ? w.coverKey() : w.coverKey() + "\n" + w.file + "\n" + asLink;
        if (!key.equals(coverKey) || coverUntil != 0 && System.currentTimeMillis() > coverUntil) {
            coverKey = key;
            coverUntil = 0;
            coverUrl = link == null ? covers.getString(w.coverKey(), null) : null;
            coverPending = coverUrl == null && (link != null || !coverless.contains(w.coverKey()));
            coverSince = SystemClock.uptimeMillis();
            if (coverPending) web.execute(new Runnable() {
                @Override
                public void run() {
                    if (key.equals(coverKey)) lookUp(key, w, link, asLink);       // else skipped on meanwhile
                }
            });
        }
        return coverUrl == null ? PICTURE : coverUrl;
    }

    /** On the web thread: the cover in the file, then iTunes. */
    private static void lookUp(final String key, PresenceInfo w, String link, boolean asLink) {
        String own = link == null ? null : ownCover(w, link, asLink);
        final String id = w.coverKey();
        String found = own != null ? own : covers.getString(id, null);
        final boolean ask = found == null && !coverless.contains(id);
        boolean answered = false;
        if (ask) {
            try {
                found = finder.find(w.track);
                answered = true;
            } catch (IOException e) {
                Log.i(TAG, "no answer about the cover: " + e.getMessage());      // offline: asked again the next time it plays
            }
            if (answered) Log.i(TAG, found == null ? "no cover found" : "cover found");
        }
        final String url = found;
        final boolean keep = ask && found != null, none = answered && found == null;
        final long now = System.currentTimeMillis();
        // never at once, whatever the phone's clock says
        final long until = own == null ? 0 : Math.max(CoverUpload.expires(own) - CoverUpload.MARGIN_MS, now + CoverUpload.PAUSE_MS);
        worker.post(new Runnable() {
            @Override
            public void run() {
                if (keep) covers.edit().putString(id, url).apply();
                if (none) coverless.add(id);
                if (!key.equals(coverKey)) return;
                coverUrl = url;
                coverUntil = until;
                coverPending = false;
                worker.removeCallbacks(sync);
                worker.post(sync);
            }
        });
    }

    /** The address of the file's own cover in the user's channel, ready for the status, or null. */
    private static String ownCover(PresenceInfo w, String link, boolean asLink) {
        if (!link.equals(CoverChannel.link(ctx))) return null;          // changed or removed while this was waiting
        final byte[] pic = CoverChannel.embedded(ctx, w.file);
        if (pic == null || pic.length == 0) return null;
        String url = CoverUpload.forStatus(uploads.url(link, CoverChannel.hash(pic), new CoverUpload.Picture() {
            @Override
            public byte[] jpeg() {
                return CoverChannel.jpeg(pic);
            }
        }), asLink);
        // never the address or the link
        Log.i(TAG, url == null ? "own cover not available" : asLink ? "own cover ready, as a link" : "own cover ready, as mp:");
        return url;
    }

    /** The SDK only gets on with its work, and only reports back, when asked to. */
    private static final Runnable pump = new Runnable() {
        @Override
        public void run() {
            String r = nativePump();
            if (r != null) {
                error = r.isEmpty() ? null : r;
                Log.i(TAG, r.isEmpty() ? "shown" : "refused: " + r);
                if (!r.isEmpty() && wanted != null) {       // Discord may only be starting up, or signed out
                    retry = true;
                    worker.removeCallbacks(sync);
                    worker.postDelayed(sync, RETRY_MS);
                }
            }
            if (wanted != null || SystemClock.uptimeMillis() - sentAt < PUMP_AFTER_MS) worker.postDelayed(this, PUMP_MS);
        }
    };

    /** Real UTF-8: JNI's own string functions would mangle emoji. */
    private static byte[] utf8(String s) {
        return s == null ? null : s.getBytes(UTF8);
    }

    private static native void nativeStart(long appId, byte[] appName);

    private static native void nativeShow(byte[] title, byte[] artist, byte[] album, byte[] image, long start, long end);

    private static native void nativeClear();

    /** null: nothing new. Otherwise the outcome of the last update: empty when Discord took it, or what was wrong. */
    private static native String nativePump();
}
