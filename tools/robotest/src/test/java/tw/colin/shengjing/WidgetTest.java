package tw.colin.shengjing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.appwidget.AppWidgetManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcel;
import android.util.SizeF;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowAppWidgetManager;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowToast;

/** The home screen widget follows the player, and its buttons work whether or not the app is running. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {26, 29, 35}, qualifiers = "w390dp-h860dp-xxhdpi")
public class WidgetTest {
    private Application app;
    private ShadowAppWidgetManager wm;
    private int id;
    private ServiceController<PlayerService> ctl;
    private PlayerService svc;

    interface Cond {
        boolean ok() throws Exception;
    }

    @Before
    public void phone() throws Exception {
        app = RuntimeEnvironment.getApplication();
        wm = shadowOf(AppWidgetManager.getInstance(app));
        music(6);
    }

    /** The phone's media library: n songs, or the one that is asked for by its id. */
    private void music(final int n) {
        ContentProvider p = new ContentProvider() {
            @Override
            public boolean onCreate() {
                return true;
            }

            @Override
            public Cursor query(Uri uri, String[] cols, String sel, String[] args, String sort) {
                MatrixCursor c = new MatrixCursor(cols);
                for (int i = 1; i <= n; i++) {
                    if (sel != null && sel.startsWith("_id = ") && !sel.equals("_id = " + i)) continue;
                    Object[] r = new Object[cols.length];
                    for (int k = 0; k < r.length; k++) {
                        switch (cols[k]) {
                            case "_id": r[k] = (long) i; break;
                            case "title": r[k] = "Song " + (char) ('A' + i - 1); break;
                            case "artist": r[k] = "Artist " + i; break;
                            case "album": r[k] = "Album"; break;
                            case "_data": r[k] = "/storage/emulated/0/Music/" + i + ".flac"; break;
                            case "_display_name": r[k] = i + ".flac"; break;
                            case "mime_type": r[k] = "audio/flac"; break;
                            case "relative_path": r[k] = "Music/"; break;
                            case "duration": r[k] = 200000L; break;
                            default: r[k] = (long) i;
                        }
                    }
                    c.addRow(r);
                }
                return c;
            }

            @Override
            public String getType(Uri uri) {
                return null;
            }

            @Override
            public Uri insert(Uri uri, ContentValues v) {
                return null;
            }

            @Override
            public int delete(Uri uri, String s, String[] a) {
                return 0;
            }

            @Override
            public int update(Uri uri, ContentValues v, String s, String[] a) {
                return 0;
            }
        };
        ShadowContentResolver.registerProviderInternal("media", p);
    }

    private void allow() {
        shadowOf(app).grantPermissions("android.permission.READ_MEDIA_AUDIO", "android.permission.READ_EXTERNAL_STORAGE");
    }

    private void place() {
        id = wm.createWidget(PlayerWidget.class, R.layout.widget_card);
    }

    private void start() {
        ctl = Robolectric.buildService(PlayerService.class).create();
        svc = ctl.get();
    }

    private static void until(String what, Cond c) throws Exception {
        for (int i = 0; i < 400; i++) {
            Rig.idle();
            if (c.ok()) return;
            Thread.sleep(10);
        }
        throw new AssertionError("never happened: " + what);
    }

    private View shown() {
        return wm.getViewFor(id);
    }

    private String title() {
        return ((TextView) shown().findViewById(R.id.wg_title)).getText().toString();
    }

    private String button() {
        return String.valueOf(shown().findViewById(R.id.wg_play).getContentDescription());
    }

    private void loaded() throws Exception {
        until("library", new Cond() {
            @Override
            public boolean ok() {
                return svc.libraryLoaded();
            }
        });
    }

    private void shows(final String title, final String button) throws Exception {
        until(title + " / " + button + ", still " + title() + " / " + button(), new Cond() {
            @Override
            public boolean ok() {
                return title().equals(title) && button().equals(button);
            }
        });
    }

    /** What the system does with a tap on one of the widget's buttons. */
    private void tap(String action) {
        Intent i = new Intent(app, PlayerService.class).setAction(action).putExtra(PlayerService.EXTRA_FOREGROUND, true);
        if (svc == null) {
            ctl = Robolectric.buildService(PlayerService.class, i).create();
            svc = ctl.get();
        } else {
            ctl.withIntent(i);
        }
        svc.onStartCommand(i, 0, 1);
    }

    @After
    public void off() {
        if (svc != null) ctl.destroy();
    }

    private void gone() {
        ctl.destroy();
        svc = null;
        assertNull(PlayerService.get());
    }

    @Test
    public void emptyUntilSomethingWasPlayed() throws Exception {
        place();
        assertEquals("Florics", title());
        assertEquals("點一下選歌來聽", ((TextView) shown().findViewById(R.id.wg_artist)).getText().toString());
        assertEquals("播放", button());
    }

    @Test
    public void followsThePlayer() throws Exception {
        allow();
        place();
        start();
        loaded();
        svc.playList(svc.library(), 1);
        shows("Song B", "暫停");
        svc.pause();                                           // headset, notification and app all end up here
        shows("Song B", "播放");
        svc.play();
        shows("Song B", "暫停");
        svc.next(true);
        shows("Song C", "暫停");
        svc.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        shows("Song C", "播放");
        svc.play();
        shows("Song C", "暫停");
        gone();                                                // closed while playing: must not go on claiming that it plays
        shows("Song C", "播放");
        // the phone restarted: only what is on disk is left
        new PlayerWidget().onUpdate(app, AppWidgetManager.getInstance(app), new int[]{id});
        shows("Song C", "播放");
    }

    @Test
    public void playWhenTheAppIsNotRunning() throws Exception {
        allow();
        lastSong(3, 65000, "1,3,5");
        place();
        shows("Song C", "播放");                                // added before the player ever ran in this version
        tap(PlayerService.ACT_TOGGLE);
        assertNotNull("notification at once", shadowOf(svc).getLastForegroundNotification());
        shows("Song C", "暫停");
        assertTrue(svc.wantsPlaying());
        assertEquals(65000, svc.position());
        tap(PlayerService.ACT_NEXT);
        shows("Song E", "暫停");                                // the queue of last time came back too
        tap(PlayerService.ACT_TOGGLE);
        shows("Song E", "播放");
        assertFalse((Boolean) Rig.get(svc, "foreground"));
    }

    @Test
    public void nextAndBackWhenTheAppIsNotRunning() throws Exception {
        allow();
        lastSong(3, 65000, "1,3,5");
        place();
        tap(PlayerService.ACT_NEXT);
        shows("Song E", "暫停");
        gone();
        lastSong(3, 65000, "1,3,5");
        tap(PlayerService.ACT_PREV);
        shows("Song C", "暫停");                                // more than three seconds in: back to its start, and playing
        assertEquals(0, svc.position());
        tap(PlayerService.ACT_PREV);
        shows("Song A", "暫停");
    }

    private void lastSong(long song, long pos, String queue) {
        Settings.get(app).edit().putLong(Settings.LAST_SONG, song).putLong(Settings.LAST_POS, pos).putString(Settings.QUEUE, queue).commit();
    }

    @Test
    public void withoutPermissionItSaysSo() throws Exception {
        lastSong(3, 0, "3");
        place();
        tap(PlayerService.ACT_TOGGLE);
        Rig.idle();
        assertTrue(ShadowToast.getTextOfLatestToast().contains("請先打開 Florics"));
        assertTrue(shadowOf(svc).isStoppedBySelf());
        assertTrue(shadowOf(svc).isForegroundStopped());
        assertEquals("播放", button());
    }

    @Test
    public void nothingWhenAnotherAppKeepsTheSound() throws Exception {
        allow();
        lastSong(3, 0, "3");
        place();
        start();
        loaded();
        shows("Song C", "播放");
        shadowOf((AudioManager) app.getSystemService(Context.AUDIO_SERVICE)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED);
        tap(PlayerService.ACT_TOGGLE);
        Rig.idle();
        assertFalse(svc.wantsPlaying());
        assertFalse((Boolean) Rig.get(svc, "foreground"));
        assertEquals("播放", button());
    }

    @Test
    public void goesOnAfterACall() throws Exception {
        allow();
        place();
        start();
        loaded();
        svc.playList(svc.library(), 0);
        shows("Song A", "暫停");
        svc.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        shows("Song A", "播放");
        assertTrue("stays in the foreground, or Android 15 won't let it go on", (Boolean) Rig.get(svc, "foreground"));
        svc.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        shows("Song A", "暫停");
        svc.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        svc.pause();                                           // paused by hand during the call: stays paused
        assertFalse((Boolean) Rig.get(svc, "foreground"));
        svc.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        Rig.idle();
        assertFalse(svc.wantsPlaying());
    }

    @Test
    public void tapsGoWhereTheyShould() throws Exception {
        WidgetState st = WidgetLookTest.state("T", "A", null);
        for (float[] s : new float[][]{{170, 200}, {340, 180}}) {
            RemoteViews v = PlayerWidget.one(app, st, true, s[0], s[1], 1e6);
            View x = v.apply(app, new FrameLayout(app));
            int before = shadowOf(app).getAllStartedServices().size();
            x.performClick();
            assertEquals(MainActivity.class.getName(), shadowOf(app).getNextStartedActivity().getComponent().getClassName());
            for (int[] b : new int[][]{{R.id.wg_prev, 0}, {R.id.wg_play, 1}, {R.id.wg_next, 2}}) {
                assertTrue(x.findViewById(b[0]).performClick());
                Intent i = shadowOf(app).getNextStartedService();
                assertEquals(new String[]{PlayerService.ACT_PREV, PlayerService.ACT_TOGGLE, PlayerService.ACT_NEXT}[b[1]], i.getAction());
                assertTrue(i.getBooleanExtra(PlayerService.EXTRA_FOREGROUND, false));
            }
        }
    }

    @Test
    public void picturesStaySmallEnough() throws Exception {
        WidgetState st = WidgetLookTest.state("T", "A", Rig.art(1));
        List<float[]> all = new ArrayList<float[]>();
        for (float w = 110; w <= 400; w += 29) for (float h = 110; h <= 700; h += 59) all.add(new float[]{w, h});
        long limit = (long) (1.5 * 4 * app.getResources().getDisplayMetrics().widthPixels * app.getResources().getDisplayMetrics().heightPixels);
        for (float[] s : all) {
            Bundle o = new Bundle();
            o.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, (int) s[0]);
            o.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, (int) (s[0] * 1.9f));
            o.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, (int) (s[1] * .55f));
            o.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, (int) s[1]);
            if (Build.VERSION.SDK_INT >= 31) {
                ArrayList<SizeF> l = new ArrayList<SizeF>();
                l.add(new SizeF(s[0], s[1]));
                l.add(new SizeF(s[0] * 1.9f, s[1] * .55f));
                l.add(new SizeF(s[0] * 1.5f, s[1]));
                o.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, l);
            }
            RemoteViews v = PlayerWidget.build(app, st, true, o, 1);
            java.lang.reflect.Method m = RemoteViews.class.getMethod("estimateMemoryUsage");
            long used = ((Number) m.invoke(v)).longValue();
            assertTrue(s[0] + " x " + s[1] + ": " + used + " of " + limit, used > 0 && used < limit);
        }
    }

    @Test
    public void survivesTheTripToTheLauncher() throws Exception {
        WidgetState st = WidgetLookTest.state("Title", "A", Rig.art(1));
        Bundle o = new Bundle();
        o.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 170);
        o.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 300);
        o.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120);
        o.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 200);
        Parcel p = Parcel.obtain();
        PlayerWidget.build(app, st, true, o, 1).writeToParcel(p, 0);
        p.setDataPosition(0);
        View x = RemoteViews.CREATOR.createFromParcel(p).apply(app, new FrameLayout(app));
        assertEquals("Title", ((TextView) x.findViewById(R.id.wg_title)).getText().toString());
    }

    @Test
    public void rememberedOnDisk() throws Exception {
        assertNull(WidgetState.load(app));
        WidgetState st = WidgetLookTest.state("歌", "手", Rig.art(4));
        st.save(app);
        WidgetState b = WidgetState.load(app);
        assertEquals("歌", b.title);
        assertEquals("手", b.artist);
        assertEquals(640, b.cover.getWidth());
        assertEquals(st.colors.bg, b.colors.bg);
        assertEquals(st.colors.tint, b.colors.tint);
        assertEquals(st.colors.behind, b.colors.behind, 0);
        WidgetLookTest.state("next", "", null).save(app);        // the next song has no cover: the old one must not stay
        b = WidgetState.load(app);
        assertEquals("next", b.title);
        assertNull(b.cover);
        app.getSharedPreferences("widget", 0).edit().putBoolean("cover", true).commit();
        new java.io.File(app.getFilesDir(), "widget_cover.jpg").delete();
        assertNull(WidgetState.load(app).cover);                 // the picture went missing: still a proper widget
    }
}
