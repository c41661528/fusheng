package tw.colin.shengjing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.media.AudioManager;
import android.media.MediaFormat;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Looper;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowMediaExtractor;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.shadows.util.DataSource;

import tw.colin.shengjing.audio.SongPcm;
import tw.colin.shengjing.cast.FakeRenderer;

/** The player with a pretend DLNA device (tools/fakedevice) instead of the phone's speaker. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {26, 35}, qualifiers = "w390dp-h860dp-xxhdpi")
public class CastServiceTest {
    private static final int RATE = 8000;
    private Application app;
    private ServiceController<PlayerService> ctl;
    private PlayerService svc;
    private FakeRenderer tv;
    private final List<byte[]> files = new ArrayList<byte[]>();
    private long[] ms = {60000, 60000, 60000};

    interface Cond {
        boolean ok() throws Exception;
    }

    @Before
    public void phone() throws Exception {
        app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions("android.permission.READ_MEDIA_AUDIO", "android.permission.READ_EXTERNAL_STORAGE");
        tv = new FakeRenderer();
        CastLan.fixed = tv;
        CastFinder.fixed = tv.search();
    }

    @After
    public void off() {
        if (svc != null) ctl.destroy();
        tv.die();
        CastLan.fixed = null;
        CastFinder.fixed = null;
    }

    private static byte[] wav(long ms, int seed) {
        int n = (int) (ms * RATE / 1000);
        ByteBuffer b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + n * 2).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt(n * 2);
        for (int i = 0; i < n; i++) b.putShort((short) (i * 7 + seed));
        return b.array();
    }

    private void start() throws Exception {
        final File dir = app.getCacheDir();
        for (int i = 0; i < ms.length; i++) {
            files.add(wav(ms[i], i * 1000));
            try (FileOutputStream o = new FileOutputStream(new File(dir, (i + 1) + ".wav"))) {
                o.write(files.get(i));
            }
        }
        ContentProvider p = new ContentProvider() {
            @Override
            public boolean onCreate() {
                return true;
            }

            @Override
            public Cursor query(Uri uri, String[] cols, String sel, String[] args, String sort) {
                MatrixCursor c = new MatrixCursor(cols);
                for (int i = 1; i <= ms.length; i++) {
                    if (sel != null && sel.startsWith("_id = ") && !sel.equals("_id = " + i)) continue;
                    Object[] r = new Object[cols.length];
                    for (int k = 0; k < r.length; k++) {
                        switch (cols[k]) {
                            case "title": r[k] = "Song " + (char) ('A' + i - 1); break;
                            case "artist": r[k] = "Artist"; break;
                            case "album": r[k] = "Album"; break;
                            case "_data": r[k] = "/storage/emulated/0/Music/" + i + ".wav"; break;
                            case "_display_name": r[k] = i + ".wav"; break;
                            case "mime_type": r[k] = "audio/x-wav"; break;
                            case "relative_path": r[k] = "Music/"; break;
                            case "duration": r[k] = ms[i - 1]; break;
                            default: r[k] = (long) i;
                        }
                    }
                    c.addRow(r);
                }
                return c;
            }

            @Override
            public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
                return ParcelFileDescriptor.open(new File(dir, uri.getLastPathSegment() + ".wav"), ParcelFileDescriptor.MODE_READ_ONLY);
            }

            @Override
            public String getType(Uri uri) {
                return "audio/x-wav";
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
        android.content.pm.ProviderInfo pi = new android.content.pm.ProviderInfo();
        pi.authority = "media";
        pi.exported = true;
        pi.applicationInfo = app.getApplicationInfo();
        p.attachInfo(app, pi);
        ShadowContentResolver.registerProviderInternal("media", p);
        ctl = Robolectric.buildService(PlayerService.class).create();
        svc = ctl.get();
        until("library", new Cond() {
            @Override
            public boolean ok() {
                return svc.libraryLoaded();
            }
        });
    }

    private void until(String what, Cond c) throws Exception {
        for (int i = 0; i < 2500; i++) {
            Rig.idle();
            if (c.ok()) return;
            Thread.sleep(10);
        }
        throw new AssertionError("never happened: " + what + "; device " + tv.state() + " " + tv.log + ", playing " + svc.isPlaying()
                + ", said " + ShadowToast.getTextOfLatestToast());
    }

    private void device(final String state) throws Exception {
        until("device " + state, new Cond() {
            @Override
            public boolean ok() {
                return tv.state().equals(state);
            }
        });
    }

    private void logged(final String what, final int times) throws Exception {
        until(what + " x" + times, new Cond() {
            @Override
            public boolean ok() {
                return tv.count(what) >= times;
            }
        });
    }

    private void song(final String title) throws Exception {
        until("song " + title, new Cond() {
            @Override
            public boolean ok() {
                return svc.current().title.equals(title);
            }
        });
    }

    private void cast() throws Exception {
        svc.castTo(tv.renderer());
        assertTrue(svc.castJoining());
        until("connected", new Cond() {
            @Override
            public boolean ok() {
                return svc.castName() != null;
            }
        });
        assertEquals("客廳 & 電視", svc.castName());
        assertFalse(svc.castJoining());
    }

    /** The song runs on the device, and the phone knows it. */
    private void running() throws Exception {
        device("PLAYING");
        until("position", new Cond() {
            @Override
            public boolean ok() throws Exception {
                return ((Caster) Rig.get(svc, "cast")).player.running();
            }
        });
    }

    private void button(String action) {
        svc.onStartCommand(new Intent(app, PlayerService.class).setAction(action), 0, 1);
    }

    private MediaController remote() {
        return new MediaController(app, svc.sessionToken());
    }

    private void silentPhone() {
        assertFalse("the phone's own player must be closed", svc.engine().isOpen());
    }

    private boolean awake() throws Exception {
        return ((Caster) Rig.get(svc, "cast")).isAwake();
    }

    @Test
    public void movesOverAndObeysEverything() throws Exception {
        start();
        svc.playList(svc.library(), 0);
        svc.seekTo(20000);
        long at = svc.position();
        cast();
        silentPhone();
        running();
        assertEquals("same position", at, svc.position(), 3000);
        assertEquals(svc.position(), tv.place(), 1500);
        assertTrue(Arrays.equals(files.get(0), tv.fetched));                    // the original file
        assertTrue(svc.isPlaying());
        assertTrue(awake());
        assertTrue((Boolean) Rig.get(svc, "foreground"));
        assertFalse(svc.castConverted());
        assertTrue(svc.castLine(1).startsWith("客廳 & 電視："));
        assertNull(svc.castLine(2));
        assertEquals("投放到 客廳 & 電視", String.valueOf(((android.app.Notification) Rig.call(svc, "buildNotification")).extras.getCharSequence("android.subText")));

        button(PlayerService.ACT_TOGGLE);                                       // notification and widget
        device("PAUSED_PLAYBACK");
        assertFalse(svc.isPlaying());
        assertTrue("a paused device keeps the service for a while", (Boolean) Rig.get(svc, "foreground"));
        svc.toggle();                                                           // the play page
        device("PLAYING");

        svc.seekTo(40000);
        logged("seek 0:00:40", 1);
        assertEquals(40000, svc.position(), 2000);

        button(PlayerService.ACT_NEXT);
        song("Song B");
        logged("uri", 2);
        running();
        assertTrue(Arrays.equals(files.get(1), tv.fetched));
        silentPhone();
        button(PlayerService.ACT_PREV);
        song("Song A");
        running();
        silentPhone();

        svc.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);                   // a game on the phone
        assertTrue(svc.isPlaying());
        silentPhone();
    }

    @Test
    public void mediaSessionButtonsAndVolume() throws Exception {
        start();
        svc.playList(svc.library(), 0);
        cast();
        running();
        // what the lock screen and a headset use
        android.media.session.MediaSession.Callback cb = (android.media.session.MediaSession.Callback) callback();
        cb.onPause();
        device("PAUSED_PLAYBACK");
        cb.onPlay();
        device("PLAYING");
        cb.onSeekTo(30000);
        logged("seek 0:00:30", 1);
        cb.onSkipToNext();
        song("Song B");
        running();

        assertTrue(svc.hasVolume());
        assertEquals(20 / 50f, svc.volume(), 0.001);
        svc.setVolume(0.5f);
        logged("volume 25", 1);
        android.media.VolumeProvider vp = (android.media.VolumeProvider) Rig.get(svc, "castVolume");
        assertEquals(50, vp.getMaxVolume());
        assertEquals(25, vp.getCurrentVolume());
        vp.onAdjustVolume(1);                                                   // the phone's volume key
        logged("volume 27", 1);
        vp.onSetVolumeTo(10);
        logged("volume 10", 1);
        float own = Settings.get(app).getFloat(Settings.VOLUME, 1f);
        assertEquals("the phone's own volume is left alone", 1f, own, 0);
    }

    private Object callback() throws Exception {
        return Rig.get(Rig.get(Rig.get(svc, "session"), "mCallback"), "mCallback");
    }

    @Test
    public void nextSongByItselfAndTheLoops() throws Exception {
        ms = new long[]{5000, 5000, 60000};
        start();
        svc.playList(svc.library(), 0);
        cast();
        song("Song B");                                                         // nobody touched anything
        silentPhone();
        assertTrue(awake());
        running();
        Settings.get(app).edit().putInt(Settings.LOOP, PlayerService.LOOP_ONE).commit();
        int n = tv.count("uri");
        logged("uri", n + 1);
        assertEquals("Song B", svc.current().title);
        running();
        Settings.get(app).edit().putInt(Settings.LOOP, PlayerService.LOOP_OFF).commit();
        song("Song C");
        running();
        svc.seekTo(57500);
        until("the end of the list", new Cond() {
            @Override
            public boolean ok() {
                return !svc.isPlaying();
            }
        });
        assertEquals("Song C", svc.current().title);
        silentPhone();
        assertEquals(0, svc.position());
        assertNotNull(svc.castName());
    }

    @Test
    public void deviceGone() throws Exception {
        start();
        svc.playList(svc.library(), 0);
        cast();
        running();
        svc.seekTo(30000);
        logged("seek 0:00:30", 1);
        Thread.sleep(1500);
        Caster c = (Caster) Rig.get(svc, "cast");
        tv.die();
        until("back on the phone", new Cond() {
            @Override
            public boolean ok() {
                return svc.castName() == null;
            }
        });
        onThePhonePaused(c, "和裝置的連線中斷了", 30000, 46000);
    }

    @Test
    public void wifiGone() throws Exception {
        start();
        svc.playList(svc.library(), 0);
        cast();
        running();
        svc.seekTo(30000);
        logged("seek 0:00:30", 1);
        Caster c = (Caster) Rig.get(svc, "cast");
        c.player.networkLost("Wi-Fi 中斷了");
        until("back on the phone", new Cond() {
            @Override
            public boolean ok() {
                return svc.castName() == null;
            }
        });
        onThePhonePaused(c, "Wi-Fi 中斷了", 29000, 33000);
    }

    private void onThePhonePaused(Caster was, String why, long from, long to) throws Exception {
        assertFalse(svc.isPlaying());
        assertFalse(svc.wantsPlaying());
        assertFalse(was.isAwake());
        assertFalse((Boolean) Rig.get(svc, "foreground"));
        long p = Settings.get(app).getLong(Settings.LAST_POS, -1);
        assertTrue("at " + p, p >= from && p <= to);
        assertTrue(ShadowToast.showedToast("「客廳 & 電視」：" + why + "。已回到這支手機並暫停"));
        assertEquals("Song A", svc.current().title);
        // and nothing that was still on its way may start it
        svc.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        for (int i = 0; i < 20; i++) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
            assertFalse(svc.wantsPlaying());
        }
        assertEquals("Song A", svc.current().title);
    }

    /** A song fails, and before the next one is tried the device is gone: that next one must not start on the phone. */
    @Test
    public void goneWhileSkippingABrokenSong() throws Exception {
        start();
        tv.refuses = "audio/";
        svc.playList(svc.library(), 0);
        cast();
        until("the failure", new Cond() {
            @Override
            public boolean ok() throws Exception {
                return (Integer) Rig.get(svc, "errorsInRow") > 0 && String.valueOf(ShadowToast.getTextOfLatestToast()).contains("無法播放");
            }
        });
        ((Caster) Rig.get(svc, "cast")).player.networkLost("Wi-Fi 中斷了");
        until("back on the phone", new Cond() {
            @Override
            public boolean ok() {
                return svc.castName() == null;
            }
        });
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));
        assertFalse(svc.wantsPlaying());
        assertEquals("Song A", svc.current().title);
    }

    @Test
    public void backToThisPhone() throws Exception {
        start();
        svc.playList(svc.library(), 0);
        cast();
        running();
        Caster c = (Caster) Rig.get(svc, "cast");
        svc.seekTo(25000);
        logged("seek 0:00:25", 1);
        svc.castToPhone();
        assertNull(svc.castName());
        assertTrue("asked for, so it goes on", svc.wantsPlaying());
        assertTrue(svc.engine().isOpen());
        assertEquals(25000, Settings.get(app).getLong(Settings.LAST_POS, -1), 2500);
        device("STOPPED");
        assertFalse(c.isAwake());

        cast();
        running();
        svc.pause();
        device("PAUSED_PLAYBACK");
        svc.castToPhone();
        assertFalse("was paused, stays paused", svc.wantsPlaying());
    }

    @Test
    public void theDevicesOwnRemoteControl() throws Exception {
        start();
        svc.playList(svc.library(), 0);
        cast();
        running();
        Thread.sleep(4500);                                                     // past the time it has to settle
        tv.userStop();
        until("noticed", new Cond() {
            @Override
            public boolean ok() {
                return !svc.wantsPlaying();
            }
        });
        assertEquals("stopped is not ended", "Song A", svc.current().title);
        assertNotNull(svc.castName());
        silentPhone();
        assertEquals(PlaybackState.STATE_PAUSED, remoteState());
    }

    private int remoteState() throws Exception {
        PlaybackState s = remote().getPlaybackState();
        return s == null ? PlaybackState.STATE_PAUSED : s.getState();
    }

    @Test
    public void sleepsSomeMinutesIntoAPause() throws Exception {
        start();
        svc.playList(svc.library(), 0);
        cast();
        running();
        svc.pause();
        device("PAUSED_PLAYBACK");
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(4));
        assertTrue(awake());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2));
        assertFalse(awake());
        assertFalse((Boolean) Rig.get(svc, "foreground"));
        svc.play();
        assertTrue(awake());
        assertTrue((Boolean) Rig.get(svc, "foreground"));
        device("PLAYING");
    }

    @Test
    public void closedFromTheNotificationAndUnreachable() throws Exception {
        start();
        svc.playList(svc.library(), 0);
        cast();
        running();
        Caster c = (Caster) Rig.get(svc, "cast");
        button(PlayerService.ACT_CLOSE);
        assertNull(svc.castName());
        assertFalse(svc.wantsPlaying());
        assertFalse(c.isAwake());
        device("STOPPED");

        tw.colin.shengjing.cast.Renderer r = tv.renderer();
        tv.die();
        svc.play();
        svc.castTo(r);
        until("said so", new Cond() {
            @Override
            public boolean ok() {
                return !svc.castJoining();
            }
        });
        assertTrue(ShadowToast.getTextOfLatestToast().contains("連不上"));
        assertNull(svc.castId());
        assertTrue("everything stays as it was", svc.wantsPlaying());
    }

    /** The device can't read the file, so it is sent as plain samples, and the app says so. */
    @Test
    public void saysWhenTheSongIsConverted() throws Exception {
        tv.sink = "http-get:*:audio/mpeg:*,http-get:*:audio/L16;rate=44100;channels=2:DLNA.ORG_PN=LPCM";
        start();
        MediaFormat f = MediaFormat.createAudioFormat("audio/raw", RATE, 1);
        f.setLong(MediaFormat.KEY_DURATION, 60000000L);
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(app, svc.library().get(0).uri, null), f,
                Arrays.copyOfRange(files.get(0), 44, files.get(0).length));
        svc.playList(svc.library(), 0);
        cast();
        running();
        assertTrue(tv.fetchedType, tv.fetchedType.startsWith("audio/L16"));
        assertEquals("a minute at 44.1 kHz", 60 * 44100 * 4, tv.fetched.length, 44100 * 4 / 10);
        assertTrue(svc.castConverted());
        assertTrue(svc.castLine(1), svc.castLine(1).endsWith("，因為裝置不支援原本的格式"));
        assertEquals("44.1 kHz", svc.deviceInfo()[0]);
        assertEquals("16 bit", svc.deviceInfo()[1]);
        tv.sink = "";
    }

    /** The decoder's side of sending a song as WAV. There is no real decoder here: the track's bytes come out as they are. */
    @Test
    public void decodesOnDemand() throws Exception {
        start();
        Uri u = svc.library().get(0).uri;
        int n = 50000;
        ByteBuffer b = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) b.putShort((short) (i % 30000)).putShort((short) -(i % 30000));
        MediaFormat f = MediaFormat.createAudioFormat("audio/raw", 44100, 2);
        f.setLong(MediaFormat.KEY_DURATION, n * 1000000L / 44100);
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(app, u, null), f, b.array());
        SongPcm p = new SongPcm(app, u, 44100, n);
        assertEquals(44100, p.rate());
        assertEquals(n, p.frames());
        float[] x = new float[1000];
        int got = 0;
        for (int k; (k = p.read(x, 0, 500)) >= 0; ) {
            for (int i = 0; i < k; i++, got++) {
                assertEquals("left " + got, got % 30000 / 32768f, x[2 * i], 1e-6);
                assertEquals("right " + got, -(got % 30000) / 32768f, x[2 * i + 1], 1e-6);
            }
        }
        assertEquals(n, got);
        p.close();
    }
}
