package tw.colin.shengjing;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Size;
import android.widget.Toast;

import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import tw.colin.shengjing.analysis.CorrTimeline;
import tw.colin.shengjing.analysis.LiveAnalyzer;
import tw.colin.shengjing.analysis.WholeSongAnalyzer;
import tw.colin.shengjing.audio.AudioEngine;
import tw.colin.shengjing.audio.PcmConvert;
import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.meta.ByteSource;

/** Owns playback, the queue, the media session / notification, lyrics and analysis. */
public final class PlayerService extends Service implements AudioEngine.Listener, LyricsController.Listener,
        AudioManager.OnAudioFocusChangeListener {

    public static final String ACT_TOGGLE = "tw.colin.shengjing.TOGGLE";
    public static final String ACT_NEXT = "tw.colin.shengjing.NEXT";
    public static final String ACT_PREV = "tw.colin.shengjing.PREV";
    public static final String ACT_CLOSE = "tw.colin.shengjing.CLOSE";
    /** Set when the intent came through startForegroundService: the notification has to be up right away. */
    static final String EXTRA_FOREGROUND = "foreground";
    private static final String CHANNEL = "playback";
    private static final int NOTIF_ID = 1;

    public static final int LOOP_OFF = 0, LOOP_ALL = 1, LOOP_ONE = 2;

    public interface UiListener {
        void onPlayerChanged();

        void onLyricsChanged();

        void onLibraryChanged();

        void onWholeChanged();
    }

    private static PlayerService inst;

    public static PlayerService get() {
        return inst;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<UiListener> listeners = new ArrayList<UiListener>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService wholeExec = Executors.newSingleThreadExecutor();
    private final Random random = new Random();

    private SharedPreferences prefs;
    private AudioEngine engine;
    private LiveAnalyzer analyzer;
    private LyricsController lyrics;
    private MediaSession session;
    private NotificationManager nm;
    private AudioManager am;
    private AudioFocusRequest focusReq;

    private List<Song> library = new ArrayList<Song>();
    private boolean libraryLoaded, libraryLoading;
    private List<Song> queue = new ArrayList<Song>();
    private int index = -1;
    private boolean queueDirty = true;
    private Song publishedSong;
    private Bitmap publishedCover;
    private long publishedDuration;
    private Song current;
    private boolean wantPlaying;
    private boolean resumeOnFocus;
    private boolean foreground;
    private boolean noisyRegistered;
    private int errorsInRow;

    private AudioEngine.Format format;
    private AudioFileInfo fileInfo;
    private Bitmap cover;
    private boolean coverReady;
    private volatile int songGen;
    /** The home screen widget's view of the current song; null until its cover has been read. */
    private WidgetState widget, widgetShown;
    private boolean widgetShownPlaying;
    /** A tap on the widget that waits for the library to be read. */
    private String waiting;

    private WholeSongAnalyzer whole;
    private WholeSongAnalyzer.Result wholeResult;
    private int wholeDone;
    private String wholeError;
    private long wholeSongId = -1;

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        prefs = Settings.get(this);
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        engine = new AudioEngine(this, this);
        engine.setVolume(prefs.getFloat(Settings.VOLUME, 1f));
        analyzer = new LiveAnalyzer(engine);
        analyzer.start();
        lyrics = new LyricsController(this, this);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "播放控制", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        session = new MediaSession(this, "player");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                play();
            }

            @Override
            public void onPause() {
                pause();
            }

            @Override
            public void onSkipToNext() {
                next(true);
            }

            @Override
            public void onSkipToPrevious() {
                prev();
            }

            @Override
            public void onSeekTo(long pos) {
                seekTo(pos);
            }

            @Override
            public void onStop() {
                pause();
            }
        });
        session.setActive(true);
        loadLibrary(false);
        main.postDelayed(saver, 5000);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (intent != null && intent.getBooleanExtra(EXTRA_FOREGROUND, false)) {
            fromWidget(a);
            return START_NOT_STICKY;
        }
        if (ACT_TOGGLE.equals(a)) toggle();
        else if (ACT_NEXT.equals(a)) next(true);
        else if (ACT_PREV.equals(a)) prev();
        else if (ACT_CLOSE.equals(a)) {
            pause();
            stopForegroundCompat(true);
            nm.cancel(NOTIF_ID);
        }
        return START_NOT_STICKY;
    }

    /** The widget's buttons. The app may not have been running: then the last song is brought back first. */
    private void fromWidget(String a) {
        enterForeground();                       // Android wants this within seconds, whatever happens next
        waiting = a;
        if (current == null && !(libraryLoaded && !library.isEmpty())) {
            loadLibrary(libraryLoaded);
            if (libraryLoading) return;          // goes on in loadLibrary
        }
        runWaiting();
    }

    private void runWaiting() {
        String a = waiting;
        waiting = null;
        if (a == null) return;
        if (current == null && library.isEmpty()) {
            Toast.makeText(this, Library.canRead(this) ? "手機裡沒有找到音樂檔" : "請先打開 " + getString(R.string.app_name) + "，允許讀取音樂",
                    Toast.LENGTH_LONG).show();
            stopForegroundCompat(true);
            nm.cancel(NOTIF_ID);
            if (listeners.isEmpty()) stopSelf();
            return;
        }
        if (ACT_TOGGLE.equals(a) || queue.isEmpty()) toggle();
        else if (ACT_NEXT.equals(a)) next(true);
        else if (ACT_PREV.equals(a)) {
            prev();
            if (!wantPlaying) play();            // back to the start of a paused song: nobody would notice that on the widget
        }
        if (!wantPlaying) {
            stopForegroundCompat(false);
            updateNotification();
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!isPlaying()) {
            saveState();
            stopForegroundCompat(true);
            nm.cancel(NOTIF_ID);
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        saveState();
        wantPlaying = false;
        pushWidget();
        DiscordPresence.nothing();
        songGen++;                 // ignore pending reads after the service goes away
        main.removeCallbacksAndMessages(null);
        listeners.clear();
        if (whole != null) whole.cancel();
        whole = null;
        io.shutdownNow();
        wholeExec.shutdownNow();
        analyzer.shutdown();
        engine.close();
        abandonFocus();
        unregisterNoisy();
        session.release();
        nm.cancel(NOTIF_ID);
        if (inst == this) inst = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------------ listeners

    public void addListener(UiListener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(UiListener l) {
        listeners.remove(l);
    }

    private void firePlayer() {
        for (UiListener l : new ArrayList<UiListener>(listeners)) l.onPlayerChanged();
    }

    @Override
    public void onLyricsChanged() {
        for (UiListener l : new ArrayList<UiListener>(listeners)) l.onLyricsChanged();
    }

    private void fireLibrary() {
        for (UiListener l : new ArrayList<UiListener>(listeners)) l.onLibraryChanged();
    }

    private void fireWhole() {
        for (UiListener l : new ArrayList<UiListener>(listeners)) l.onWholeChanged();
    }

    public void setUiActive(boolean on) {
        analyzer.setUiActive(on);
    }

    // ------------------------------------------------------------------ library

    public void loadLibrary(final boolean force) {
        // A permission result can still reach an activity holding the old service.
        if (io.isShutdown() || libraryLoading || (libraryLoaded && !force)) return;
        if (!Library.canRead(this)) return;
        libraryLoading = true;
        io.execute(new Runnable() {
            @Override
            public void run() {
                final List<Song> list = Library.scan(PlayerService.this);
                Library.sort(list, prefs.getInt(Settings.SORT, Library.SORT_TITLE));
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (io.isShutdown()) return;
                        libraryLoading = false;
                        libraryLoaded = true;
                        library = list;
                        if (current == null) restoreState();
                        fireLibrary();
                        runWaiting();
                    }
                });
            }
        });
    }

    public List<Song> library() {
        return library;
    }

    public boolean libraryLoaded() {
        return libraryLoaded;
    }

    public void setSort(int mode) {
        prefs.edit().putInt(Settings.SORT, mode).apply();
        List<Song> l = new ArrayList<Song>(library);
        Library.sort(l, mode);
        library = l;
        fireLibrary();
    }

    // ------------------------------------------------------------------ queue / transport

    public Song current() {
        return current;
    }

    public List<Song> queue() {
        return queue;
    }

    public void playList(List<Song> list, int i) {
        if (list.isEmpty()) return;
        queue = new ArrayList<Song>(list);
        index = Math.max(0, Math.min(i, queue.size() - 1));
        errorsInRow = 0;
        start(queue.get(index), 0, true);
    }

    public void shuffleAll(List<Song> list) {
        if (list.isEmpty()) return;
        List<Song> l = new ArrayList<Song>(list);
        Collections.shuffle(l, random);
        setShuffle(false);
        playList(l, 0);
    }

    private void start(Song s, long posMs, boolean play) {
        if (io.isShutdown()) return;
        songGen++;
        queueDirty = true;          // the persisted window moves with the current index
        current = s;
        wantPlaying = play;
        format = null;
        fileInfo = null;
        cover = null;
        coverReady = false;
        widget = null;
        if (whole != null) whole.cancel();
        whole = null;
        wholeResult = null;
        wholeDone = 0;
        wholeError = null;
        wholeSongId = s.id;
        analyzer.reset(new CorrTimeline(s.durationMs));
        // the notification first: from Android 15 on only a foreground service or the app on screen gets the audio focus
        if (play) {
            goForeground();
            wantPlaying = requestFocus();
        }
        engine.open(s.uri, posMs, wantPlaying);
        if (wantPlaying) registerNoisy();
        else if (play) stopForegroundCompat(false);
        lyrics.load(s);
        loadSongDetails(s, songGen);
        updateSession();
        updateNotification();
        firePlayer();
        fireWhole();
        prefs.edit().putLong(Settings.LAST_SONG, s.id).putLong(Settings.LAST_POS, posMs).apply();
    }

    public boolean isPlaying() {
        return engine.isPlaying();
    }

    public boolean wantsPlaying() {
        return wantPlaying;
    }

    public void toggle() {
        if (wantPlaying) pause();
        else play();
    }

    public void play() {
        if (io.isShutdown()) return;
        if (current == null) {
            if (!library.isEmpty()) playList(library, 0);
            return;
        }
        boolean before = wantPlaying;
        wantPlaying = true;
        goForeground();                          // before asking for the focus, see start()
        if (!requestFocus()) {
            wantPlaying = before;
            if (!before) stopForegroundCompat(false);
            updateNotification();
            return;
        }
        if (!engine.isOpen()) engine.open(current.uri, prefs.getLong(Settings.LAST_POS, 0), true);
        else engine.play();
        registerNoisy();
        updateSession();
        updateNotification();
        firePlayer();
    }

    public void pause() {
        pause(false);
    }

    /** hold: only for a moment (a call, a spoken direction), so stay in the foreground to be allowed to go on after it. */
    private void pause(boolean hold) {
        wantPlaying = false;
        resumeOnFocus = false;
        engine.pause();
        unregisterNoisy();
        saveState();
        updateSession();
        if (!hold) stopForegroundCompat(false);
        updateNotification();
        firePlayer();
    }

    public void next(boolean user) {
        if (queue.isEmpty()) return;
        int loop = loopMode();
        if (!user && loop == LOOP_ONE) {
            engine.seekTo(0);
            engine.play();
            updateSession();              // the notification's progress starts over too
            return;
        }
        int n;
        if (prefs.getBoolean(Settings.SHUFFLE, false) && queue.size() > 1) {
            do n = random.nextInt(queue.size()); while (n == index);
        } else {
            n = index + 1;
            if (n >= queue.size()) {
                if (loop == LOOP_ALL || user) n = 0;
                else {                                        // end of the list: stop at the start of the last song
                    wantPlaying = false;
                    engine.pause();
                    engine.seekTo(0);
                    unregisterNoisy();
                    stopForegroundCompat(false);
                    updateSession();
                    updateNotification();
                    firePlayer();
                    return;
                }
            }
        }
        index = n;
        start(queue.get(index), 0, true);
    }

    public void prev() {
        if (queue.isEmpty()) return;
        if (position() > 3000) {
            seekTo(0);
            return;
        }
        index = index - 1 < 0 ? (loopMode() == LOOP_ALL ? queue.size() - 1 : 0) : index - 1;
        start(queue.get(index), 0, true);
    }

    public void seekTo(long ms) {
        if (current == null) return;
        engine.seekTo(Math.max(0, Math.min(ms, Math.max(0, duration() - 500))));
        updateSession();
        firePlayer();
    }

    public long position() {
        long p = engine.positionMs();
        return p < 0 ? prefs.getLong(Settings.LAST_POS, 0) : p;
    }

    public long duration() {
        if (current == null) return 0;
        if (current.durationMs > 0) return current.durationMs;
        return format == null ? 0 : format.durationUs / 1000;
    }

    public int loopMode() {
        return prefs.getInt(Settings.LOOP, LOOP_OFF);
    }

    public void cycleLoop() {
        prefs.edit().putInt(Settings.LOOP, (loopMode() + 1) % 3).apply();
        firePlayer();
    }

    public boolean shuffle() {
        return prefs.getBoolean(Settings.SHUFFLE, false);
    }

    public void setShuffle(boolean on) {
        prefs.edit().putBoolean(Settings.SHUFFLE, on).apply();
        firePlayer();
    }

    public float volume() {
        return engine.volume();
    }

    public void setVolume(float v) {
        engine.setVolume(v);
        prefs.edit().putFloat(Settings.VOLUME, v).apply();
    }

    // ------------------------------------------------------------------ engine callbacks

    @Override
    public void onFormat(AudioEngine.Format f) {
        format = f;
        errorsInRow = 0;
        // The decoder can report a missing duration after the cover has already been published.
        if (duration() != publishedDuration) updateSession();
        else pushDiscord();
        firePlayer();
    }

    @Override
    public void onEnded() {
        next(false);
    }

    @Override
    public void onError(String message) {
        Song s = current;
        Toast.makeText(this, "無法播放「" + (s == null ? "" : s.title) + "」：" + message, Toast.LENGTH_LONG).show();
        errorsInRow++;
        if (errorsInRow < 5 && queue.size() > 1 && wantPlaying) {
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    next(false);
                }
            }, 800);
        } else {
            wantPlaying = false;
            stopForegroundCompat(false);
            updateSession();
            updateNotification();
            firePlayer();
        }
    }

    // ------------------------------------------------------------------ song details

    public AudioEngine.Format format() {
        return format;
    }

    public AudioFileInfo fileInfo() {
        return fileInfo;
    }

    public Bitmap cover() {
        return cover;
    }

    /** False for the moment between starting a song and having read its picture (or found that it has none). */
    public boolean coverReady() {
        return coverReady;
    }

    private void loadSongDetails(final Song s, final int gen) {
        io.execute(new Runnable() {
            @Override
            public void run() {
                if (gen != songGen) return;                 // skipped on meanwhile
                final AudioFileInfo fi = readInfo(s);
                if (gen != songGen) return;
                final Bitmap art = readCover(PlayerService.this, s);
                if (gen != songGen) return;
                final WidgetState ws = WidgetState.of(s, art);
                if (gen == songGen) ws.save(PlayerService.this);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != songGen) return;
                        fileInfo = fi;
                        cover = art;
                        coverReady = true;
                        widget = ws;
                        updateSession();
                        updateNotification();
                        firePlayer();
                    }
                });
            }
        });
    }

    private AudioFileInfo readInfo(Song s) {
        AudioFileInfo info = null;
        ParcelFileDescriptor pfd = null;
        FileInputStream in = null;
        try {
            pfd = getContentResolver().openFileDescriptor(s.uri, "r");
            if (pfd != null) {
                in = new FileInputStream(pfd.getFileDescriptor());
                info = AudioFileInfo.read(ByteSource.of(in.getChannel()));
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (in != null) in.close();
                if (pfd != null) pfd.close();
            } catch (Exception ignored) {
            }
        }
        if (info != null && info.sampleRate > 0) return info;
        // MP4 / ALAC / anything else: what the platform's extractor says
        android.media.MediaExtractor ex = new android.media.MediaExtractor();
        try {
            ex.setDataSource(this, s.uri, null);
            for (int i = 0; i < ex.getTrackCount(); i++) {
                android.media.MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(android.media.MediaFormat.KEY_MIME);
                if (m == null || !m.startsWith("audio/")) continue;
                AudioFileInfo a = new AudioFileInfo();
                a.format = s.formatBadge();
                a.sampleRate = f.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE);
                a.channels = f.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT);
                a.lossless = m.contains("alac") || m.contains("flac") || m.contains("raw");
                if (f.containsKey("bits-per-sample")) a.bits = f.getInteger("bits-per-sample");
                if (a.bits == 0 && Build.VERSION.SDK_INT >= 31) {
                    MediaMetadataRetriever r = new MediaMetadataRetriever();
                    try {
                        r.setDataSource(this, s.uri);
                        String b = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE);
                        if (b != null) a.bits = Integer.parseInt(b.trim());
                    } catch (Exception ignored) {
                    } finally {
                        try {
                            r.release();
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (a.bits > 0 && m.contains("alac")) a.lossless = true;
                if (!a.lossless) a.bits = 0;
                return a;
            }
        } catch (Exception ignored) {
        } finally {
            ex.release();
        }
        return info;
    }

    static Bitmap readCover(Context ctx, Song s) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, s.uri);
            byte[] pic = r.getEmbeddedPicture();
            if (pic != null) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                int sample = 1;
                while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 640) sample *= 2;
                o = new BitmapFactory.Options();
                o.inSampleSize = sample;
                Bitmap b = BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
                if (b != null) return b;
            }
        } catch (Exception ignored) {
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return ctx.getContentResolver().loadThumbnail(s.uri, new Size(640, 640), null);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** {output rate text, bit text, channel text, note} for the device tab. */
    public String[] deviceInfo() {
        String mixer = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
        int mixerHz = 0;
        try {
            mixerHz = mixer == null ? 0 : Integer.parseInt(mixer.trim());
        } catch (NumberFormatException ignored) {
        }
        AudioEngine.Format f = format;
        AudioTrack t = engine.track();
        String devName = "";
        int deviceHz = 0;
        if (t != null) {
            try {
                AudioDeviceInfo d = t.getRoutedDevice();
                if (d != null) {
                    devName = deviceTypeName(d.getType());
                    CharSequence pn = d.getProductName();
                    if (pn != null && pn.length() > 0 && d.getType() != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
                        devName += "（" + pn + "）";
                    int[] rates = d.getSampleRates();
                    if (rates != null && rates.length == 1) deviceHz = rates[0];
                }
            } catch (Exception ignored) {
            }
        }
        int outHz = deviceHz > 0 ? deviceHz : mixerHz;
        String rate = AudioFileInfo.rateText(outHz);
        String bits = f == null ? "—" : "32 bit 浮點";
        String ch = f == null ? "—" : AudioFileInfo.channelText(f.trackChannels);
        StringBuilder note = new StringBuilder();
        if (!devName.isEmpty()) note.append("輸出到").append(devName).append("。");
        if (f != null) {
            note.append("播放器以 ").append(AudioFileInfo.rateText(f.trackRate)).append(" 送出");
            if (outHz > 0 && outHz != f.trackRate) note.append("，系統以 ").append(rate).append(" 輸出，中間會重新取樣");
            else if (outHz > 0) note.append("，和系統輸出相同，不必重新取樣");
            note.append("。解碼器輸出 ").append(PcmConvert.describe(f.pcmEncoding)).append("。");
        } else {
            note.append("開始播放後會顯示實際送出的格式。");
        }
        return new String[]{rate, bits, ch, note.toString()};
    }

    private static String deviceTypeName(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "手機喇叭";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "有線耳機";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "藍牙耳機";
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return "USB 音效裝置";
            case AudioDeviceInfo.TYPE_HDMI: return "HDMI";
            case 26: /* TYPE_BLE_HEADSET */
            case 27: /* TYPE_BLE_SPEAKER */ return "藍牙 LE 耳機";
            default: return "音訊裝置";
        }
    }

    // ------------------------------------------------------------------ analysis access

    public LiveAnalyzer analyzer() {
        return analyzer;
    }

    public AudioEngine engine() {
        return engine;
    }

    public LyricsController lyrics() {
        return lyrics;
    }

    public WholeSongAnalyzer.Result wholeResult() {
        return current != null && wholeSongId == current.id ? wholeResult : null;
    }

    public boolean wholeRunning() {
        return whole != null;
    }

    public int wholeDone() {
        return wholeDone;
    }

    public String wholeError() {
        return wholeError;
    }

    public void startWholeAnalysis() {
        final Song s = current;
        if (s == null || whole != null || wholeExec.isShutdown()) return;
        final WholeSongAnalyzer w = new WholeSongAnalyzer();
        whole = w;
        wholeDone = 0;
        wholeError = null;
        wholeResult = null;
        wholeSongId = s.id;
        fireWhole();
        wholeExec.execute(new Runnable() {
            @Override
            public void run() {
                w.run(PlayerService.this, s.uri, s.durationMs, new WholeSongAnalyzer.Progress() {
                    @Override
                    public void onProgress(final int done, int total) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (whole != w) return;
                                wholeDone = done;
                                fireWhole();
                            }
                        });
                    }

                    @Override
                    public void onDone(final WholeSongAnalyzer.Result r) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (whole != w) return;
                                whole = null;
                                wholeResult = r;
                                fireWhole();
                            }
                        });
                    }

                    @Override
                    public void onError(final String msg) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (whole != w) return;
                                whole = null;
                                wholeError = msg;
                                fireWhole();
                            }
                        });
                    }
                });
            }
        });
    }

    // ------------------------------------------------------------------ focus / noisy

    private boolean requestFocus() {
        if (focusReq == null) {
            focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setOnAudioFocusChangeListener(this, main)
                    .setWillPauseWhenDucked(false)
                    .build();
        }
        return am.requestAudioFocus(focusReq) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        if (focusReq != null) am.abandonAudioFocusRequest(focusReq);
    }

    @Override
    public void onAudioFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                pause();
                abandonFocus();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                if (wantPlaying) {
                    pause(true);
                    resumeOnFocus = true;
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                engine.setVolume(prefs.getFloat(Settings.VOLUME, 1f) * 0.3f);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                engine.setVolume(prefs.getFloat(Settings.VOLUME, 1f));
                if (resumeOnFocus) {
                    resumeOnFocus = false;
                    play();
                }
                break;
        }
    }

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) pause();
        }
    };

    private void registerNoisy() {
        if (noisyRegistered) return;
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        noisyRegistered = true;
    }

    private void unregisterNoisy() {
        if (!noisyRegistered) return;
        try {
            unregisterReceiver(noisy);
        } catch (Exception ignored) {
        }
        noisyRegistered = false;
    }

    // ------------------------------------------------------------------ session / notification

    WidgetState widgetState() {
        return widget != null ? widget : widgetShown;
    }

    /** Brings the home screen widget up to date; nothing happens when it already shows this. */
    private void pushWidget() {
        WidgetState st = widgetState();
        if (st == null || (widget == null && wantPlaying)) return;       // a new song: wait for its cover, it takes a moment
        if (st == widgetShown && wantPlaying == widgetShownPlaying) return;
        widgetShown = st;
        widgetShownPlaying = wantPlaying;
        PlayerWidget.push(this, st, wantPlaying);
    }

    /** The app's main colour changed: a widget without a cover uses it. */
    void repaintWidget() {
        WidgetState st = widgetState();
        PlayerWidget.push(this, st != null ? st : WidgetState.load(this), wantPlaying);
    }

    /** Brings Discord up to date; nothing is sent when it already shows this. Paused shows nothing, like Spotify. */
    void pushDiscord() {
        if (current != null && wantPlaying && prefs.getBoolean(Settings.DISCORD, true))
            DiscordPresence.playing(this, current, position(), duration());
        else DiscordPresence.nothing();
    }

    private void updateSession() {
        Song s = current;
        if (s == null) return;
        pushWidget();
        pushDiscord();
        // A seek or pause only needs a playback-state update. Avoid re-sending the bitmap over Binder.
        long duration = duration();
        if (s != publishedSong || cover != publishedCover || duration != publishedDuration) {
            MediaMetadata.Builder mb = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, s.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, s.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, s.album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, duration);
            if (cover != null) mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover);
            session.setMetadata(mb.build());
            publishedSong = s;
            publishedCover = cover;
            publishedDuration = duration;
        }
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(wantPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        position(), wantPlaying ? 1f : 0f)
                .build());
    }

    private PendingIntent action(String a, int code) {
        Intent i = new Intent(this, PlayerService.class).setAction(a);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNotification() {
        final Song s = current;
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(s == null ? getString(R.string.app_name) : s.title)
                .setContentText(s == null ? "正在接上剛才的歌…" : s.subtitle())
                .setContentIntent(content)
                .setDeleteIntent(action(ACT_CLOSE, 4))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setShowWhen(false)
                .setOngoing(wantPlaying)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_prev), "上一首", action(ACT_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, wantPlaying ? R.drawable.ic_pause : R.drawable.ic_play),
                        wantPlaying ? "暫停" : "播放", action(ACT_TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_next), "下一首", action(ACT_NEXT, 3)).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (cover != null) b.setLargeIcon(cover);
        return b.build();
    }

    private void updateNotification() {
        if (current == null) return;
        if (!wantPlaying && !foreground && !hasNotification()) return;
        try {
            nm.notify(NOTIF_ID, buildNotification());
        } catch (SecurityException ignored) {
        }
    }

    private boolean hasNotification() {
        try {
            for (android.service.notification.StatusBarNotification n : nm.getActiveNotifications())
                if (n.getId() == NOTIF_ID) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    private void goForeground() {
        if (current != null) enterForeground();
    }

    private void enterForeground() {
        Notification n = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(NOTIF_ID, n);
            foreground = true;
        } catch (RuntimeException e) {
            // starting a foreground service from the background can be refused; keep playing anyway
            try {
                nm.notify(NOTIF_ID, n);
            } catch (SecurityException ignored) {
            }
        }
    }

    private void stopForegroundCompat(boolean remove) {
        if (!foreground) return;
        stopForeground(remove ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
        foreground = false;
    }

    // ------------------------------------------------------------------ persistence

    private final Runnable saver = new Runnable() {
        @Override
        public void run() {
            if (wantPlaying) saveState();
            main.postDelayed(this, 5000);
        }
    };

    private void saveState() {
        if (current == null) return;
        SharedPreferences.Editor edit = prefs.edit().putLong(Settings.LAST_SONG, current.id)
                .putLong(Settings.LAST_POS, Math.max(0, engine.positionMs()));
        // The five-second position checkpoint usually has the same queue of up to 3000 IDs.
        if (queueDirty) {
            StringBuilder q = new StringBuilder();
            int from = Math.max(0, index - 1500), to = Math.min(queue.size(), index + 1500);
            for (int i = from; i < to; i++) {
                if (q.length() > 0) q.append(',');
                q.append(queue.get(i).id);
            }
            edit.putString(Settings.QUEUE, q.toString());
            queueDirty = false;
        }
        edit.apply();
    }

    private void restoreState() {
        long id = prefs.getLong(Settings.LAST_SONG, -1);
        if (id < 0 || library.isEmpty()) return;
        java.util.Map<Long, Song> byId = new java.util.HashMap<Long, Song>();
        for (Song s : library) byId.put(s.id, s);
        Song last = byId.get(id);
        if (last == null) return;
        List<Song> q = new ArrayList<Song>();
        for (String part : prefs.getString(Settings.QUEUE, "").split(",")) {
            try {
                Song s = byId.get(Long.parseLong(part.trim()));
                if (s != null) q.add(s);
            } catch (NumberFormatException ignored) {
            }
        }
        if (!q.contains(last)) q = new ArrayList<Song>(library);
        queue = q;
        index = q.indexOf(last);
        start(last, prefs.getLong(Settings.LAST_POS, 0), false);
    }
}
