package tw.colin.shengjing;

import java.awt.image.BufferedImage;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.swing.SwingUtilities;
import javax.swing.Timer;

import tw.colin.shengjing.analysis.CorrTimeline;
import tw.colin.shengjing.analysis.LiveAnalyzer;
import tw.colin.shengjing.analysis.WholeSongAnalyzer;
import tw.colin.shengjing.audio.AudioEngine;
import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.meta.ByteSource;

/** Owns the library, playback, the queue, lyrics and analysis. All methods belong to the UI thread. */
public final class Player implements AudioEngine.Listener {
    public static final int LOOP_OFF = 0, LOOP_ALL = 1, LOOP_ONE = 2;

    public interface UiListener {
        void onPlayerChanged();

        void onLyricsChanged();

        void onLibraryChanged();

        void onWholeChanged();

        void onMessage(String text);
    }

    private final List<UiListener> listeners = new ArrayList<>();
    private final ExecutorService io = single("io"), scanner = single("library"), wholeExec = single("whole-song");
    private final Random random = new Random();
    private final Prefs prefs = Settings.get();
    private final AudioEngine engine = new AudioEngine(this);
    private final LiveAnalyzer analyzer = new LiveAnalyzer(engine);
    private final LyricsController lyrics = new LyricsController(() -> {
        for (UiListener l : all()) l.onLyricsChanged();
    });

    private List<Song> everything = new ArrayList<>();           // with the files that can't be played
    private List<Song> library = new ArrayList<>();
    private boolean scanning, scanAgain, scanned;
    private String scanText = "";
    private List<Song> queue = new ArrayList<>();
    private int index = -1;
    private Song current;
    private volatile boolean wantPlaying;
    private volatile Guest guest;                   // while a song from another device is playing here
    /** How long after the end of a song from another device this PC's own comes back. */
    static int returnMs = 20000;
    private Song home;                              // what was here before it
    private int errorsInRow;

    private AudioFileInfo fileInfo;
    private BufferedImage cover;
    private boolean coverReady;
    private volatile int songGen;

    private WholeSongAnalyzer whole;
    private WholeSongAnalyzer.Result wholeResult;
    private int wholeDone;
    private String wholeError;

    private static ExecutorService single(String name) {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    public Player() {
        engine.setVolume(prefs.get(Settings.VOLUME, 1f));
        analyzer.start();
        new Timer(5000, e -> {
            if (wantPlaying) saveState();
        }).start();
    }

    public void begin() {
        scanner.execute(() -> {
            List<Song> l = Library.saved();
            SwingUtilities.invokeLater(() -> {
                setLibrary(l);
                restoreState();
                rescan();
            });
        });
    }

    public void quit() {
        saveState();
        wantPlaying = false;
        DiscordPresence.quit();
        if (whole != null) whole.cancel();
        analyzer.shutdown();
        engine.close();
        if (guest != null) guest.close();
        Prefs.flush();
    }

    // ------------------------------------------------------------------ listeners

    public void addListener(UiListener l) {
        listeners.add(l);
    }

    private List<UiListener> all() {
        return new ArrayList<>(listeners);
    }

    private void firePlayer() {
        for (UiListener l : all()) l.onPlayerChanged();
    }

    private void fireLibrary() {
        for (UiListener l : all()) l.onLibraryChanged();
    }

    private void fireWhole() {
        for (UiListener l : all()) l.onWholeChanged();
    }

    private void say(String s) {
        for (UiListener l : all()) l.onMessage(s);
    }

    public void setUiActive(boolean on) {
        analyzer.setUiActive(on);
    }

    // ------------------------------------------------------------------ library

    public List<String> folders() {
        List<String> out = new ArrayList<>();
        for (String s : prefs.get(Settings.FOLDERS, "").split("\n")) if (!s.trim().isEmpty()) out.add(s);
        return out;
    }

    public void setFolders(List<String> l) {
        prefs.put(Settings.FOLDERS, String.join("\n", l));
        rescan();
    }

    public void rescan() {
        if (scanning) {
            scanAgain = true;
            return;
        }
        List<String> folders = folders();
        scanning = true;
        scanText = "";
        fireLibrary();
        List<Song> known = everything;
        scanner.execute(() -> {
            long[] last = {0};
            List<Song> found = Library.scan(folders, known, (done, total) -> {
                long now = System.nanoTime();
                synchronized (last) {
                    if (now - last[0] < 150_000_000L && done < total) return;
                    last[0] = now;
                }
                SwingUtilities.invokeLater(() -> {
                    scanText = "讀取歌曲資訊 " + done + " / " + total;
                    fireLibrary();
                });
            });
            SwingUtilities.invokeLater(() -> {
                scanning = false;
                scanned = true;
                Covers.forget();
                setLibrary(found);
                if (current == null) restoreState();
                if (scanAgain) {
                    scanAgain = false;
                    rescan();
                }
            });
        });
    }

    private void setLibrary(List<Song> l) {
        everything = l;
        List<Song> p = Library.playable(l);
        Library.sort(p, sortMode());
        library = p;
        fireLibrary();
    }

    public List<Song> library() {
        return library;
    }

    public boolean scanning() {
        return scanning || !scanned;
    }

    public String scanText() {
        return scanText;
    }

    public int sortMode() {
        return prefs.get(Settings.SORT, Library.SORT_TITLE);
    }

    public void setSort(int mode) {
        prefs.put(Settings.SORT, mode);
        List<Song> l = new ArrayList<>(library);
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

    public int queueIndex() {
        return index;
    }

    public void playList(List<Song> list, int i) {
        if (list.isEmpty()) return;
        queue = new ArrayList<>(list);
        errorsInRow = 0;
        playAt(Math.max(0, Math.min(i, queue.size() - 1)));
    }

    public void playAt(int i) {
        if (i < 0 || i >= queue.size()) return;
        index = i;
        start(queue.get(i), 0, true);
    }

    public void shuffleAll(List<Song> list) {
        if (list.isEmpty()) return;
        List<Song> l = new ArrayList<>(list);
        Collections.shuffle(l, random);
        setShuffle(false);
        playList(l, 0);
    }

    public void enqueue(List<Song> l, boolean next) {
        if (l.isEmpty()) return;
        if (queue.isEmpty()) {
            playList(l, 0);
            return;
        }
        queue.addAll(next ? index + 1 : queue.size(), l);
        say(next ? "下一首會播放" : "已加入佇列");
        firePlayer();
    }

    public void removeFromQueue(int i) {
        if (i < 0 || i >= queue.size() || i == index) return;
        queue.remove(i);
        if (i < index) index--;
        firePlayer();
    }

    private void start(Song s, long posMs, boolean play) {
        Guest left = guest;
        if (!s.cast) {
            if (left != null && !left.stopped) {
                left.restMs = Math.max(0, position());
                left.replaced = true;
            }
            guest = null;
            home = null;
        }
        songGen++;
        current = s;
        wantPlaying = play;
        fileInfo = null;
        cover = null;
        coverReady = false;
        if (whole != null) whole.cancel();
        whole = null;
        wholeResult = null;
        wholeDone = 0;
        wholeError = null;
        analyzer.reset(new CorrTimeline(s.durationMs));
        if (play) open(posMs);
        else engine.close();
        if (left != null && left.song != s) left.close();
        lyrics.load(s);
        loadDetails(s, songGen);
        if (!s.cast) prefs.put(Settings.LAST_SONG, s.id);
        rest(posMs);
        pushDiscord();
        firePlayer();
        fireWhole();
    }

    /** Where the song is while nothing is open. */
    private void rest(long posMs) {
        Guest g = guest;
        if (g != null) g.restMs = posMs;
        else prefs.put(Settings.LAST_POS, posMs);
    }

    private long rest() {
        Guest g = guest;
        return g != null ? g.restMs : prefs.get(Settings.LAST_POS, 0L);
    }

    // ------------------------------------------------------------------ songs from other devices

    Guest guest() {
        return guest;
    }

    boolean sounding() {
        return engine.isSounding();
    }

    /** One is on its way: silence until it is here. */
    void holdForGuest() {
        pause();
    }

    void startGuest(Guest g) {
        if (guest == null) {
            saveState();
            home = current;
            say("播放其他裝置投放過來的歌");
        }
        Guest left = guest;
        guest = g;
        errorsInRow = 0;
        start(g.song, g.restMs, true);
        if (left != null) left.close();
        g.shown = true;
    }

    /** The sender stopped it, or it is over. If nothing follows, this PC's own song comes back, paused. */
    void stopGuest(Guest g) {
        if (g == null || guest != g) return;
        wantPlaying = false;
        g.stopped = true;
        engine.pause();
        engine.seekTo(0);
        rest(0);
        firePlayer();
        Timer t = new Timer(returnMs, e -> {
            if (guest == g && g.stopped) leaveGuest();
        });
        t.setRepeats(false);
        t.start();
    }

    void leaveGuest() {
        if (guest == null) return;
        Song s = home;
        if (s != null) {
            guest.close();
            guest = null;
            start(s, rest(), false);
        } else stopGuestHere();
    }

    /** There is nothing to go back to. */
    private void stopGuestHere() {
        wantPlaying = false;
        engine.pause();
        firePlayer();
    }

    private void open(long posMs) {
        engine.open(new AudioEngine.Source(current.path, current.rate, current.channels), posMs, true);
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
        if (current == null) {
            if (!library.isEmpty()) playList(library, 0);
            return;
        }
        if (wantPlaying && engine.isOpen()) return;
        wantPlaying = true;
        if (guest != null) guest.stopped = false;
        if (engine.isOpen()) engine.play();
        else open(rest());
        pushDiscord();
        firePlayer();
    }

    public void pause() {
        if (!wantPlaying) return;
        wantPlaying = false;
        engine.pause();
        saveState();
        pushDiscord();
        firePlayer();
    }

    public void next(boolean user) {
        if (guest != null) {
            if (user) say("這首是其他裝置投放過來的，請在那邊換歌");
            else {
                if (guest.fetch.failed()) say("連線中斷，這首歌沒有傳完");
                stopGuest(guest);
            }
            return;
        }
        if (queue.isEmpty()) return;
        int loop = loopMode();
        if (!user && loop == LOOP_ONE && errorsInRow == 0) {
            engine.seekTo(0);
            engine.play();
            pushDiscord();
            return;
        }
        int n;
        if (shuffle() && queue.size() > 1) {
            do n = random.nextInt(queue.size()); while (n == index);
        } else {
            n = index + 1;
            if (n >= queue.size()) {
                if (loop == LOOP_ALL || user) n = 0;
                else {                                       // end of the list: stop at the start of the last song
                    wantPlaying = false;
                    engine.pause();
                    engine.seekTo(0);
                    pushDiscord();
                    firePlayer();
                    return;
                }
            }
        }
        playAt(n);
    }

    public void prev() {
        if (guest != null) {
            if (position() > 3000) seekTo(0);
            else next(true);
            return;
        }
        if (queue.isEmpty()) return;
        if (position() > 3000) {
            seekTo(0);
            return;
        }
        playAt(index - 1 < 0 ? (loopMode() == LOOP_ALL ? queue.size() - 1 : 0) : index - 1);
    }

    public void seekTo(long ms) {
        if (current == null) return;
        ms = Math.max(0, Math.min(ms, Math.max(0, duration() - 500)));
        if (engine.isOpen()) engine.seekTo(ms);
        else rest(ms);
        pushDiscord();
        firePlayer();
    }

    public long position() {
        long p = engine.isOpen() ? engine.positionMs() : -1;
        return p < 0 ? rest() : p;
    }

    public long duration() {
        return current == null ? 0 : current.durationMs;
    }

    public int loopMode() {
        return prefs.get(Settings.LOOP, LOOP_OFF);
    }

    public void cycleLoop() {
        prefs.put(Settings.LOOP, (loopMode() + 1) % 3);
        firePlayer();
    }

    public boolean shuffle() {
        return prefs.get(Settings.SHUFFLE, false);
    }

    public void setShuffle(boolean on) {
        prefs.put(Settings.SHUFFLE, on);
        firePlayer();
    }

    public float volume() {
        return engine.volume();
    }

    public void setVolume(float v) {
        engine.setVolume(v);
        prefs.put(Settings.VOLUME, engine.volume());
        firePlayer();
    }

    /** From any thread. */
    void setVolumeNow(float v) {
        engine.setVolume(v);
        SwingUtilities.invokeLater(() -> setVolume(engine.volume()));
    }

    // ------------------------------------------------------------------ engine callbacks

    @Override
    public void onFormat(AudioEngine.Format f) {
        errorsInRow = 0;
        firePlayer();
    }

    @Override
    public void onEnded() {
        next(false);
    }

    @Override
    public void onDeviceLost() {
        wantPlaying = false;
        say("播放裝置已拔除，先暫停");
        saveState();
        pushDiscord();
        firePlayer();
    }

    @Override
    public void onError(String message) {
        if (guest != null) {                            // the sender is told, and may try another format
            if (message.contains("裝置")) say(message);
            guest.failed = true;
            stopGuest(guest);
            engine.close();
            return;
        }
        say("無法播放「" + (current == null ? "" : current.title) + "」：" + message);
        long at = position();
        engine.close();
        errorsInRow++;
        if (errorsInRow < 5 && queue.size() > 1 && wantPlaying && !message.contains("裝置") && loopMode() != LOOP_ONE) {
            Song failed = current;
            Timer t = new Timer(800, e -> {
                if (current == failed && wantPlaying) next(false);
            });
            t.setRepeats(false);
            t.start();
        } else {
            wantPlaying = false;
            prefs.put(Settings.LAST_POS, Math.max(0, at));
            pushDiscord();
            firePlayer();
        }
    }

    // ------------------------------------------------------------------ song details

    public AudioFileInfo fileInfo() {
        return fileInfo;
    }

    public BufferedImage cover() {
        return cover;
    }

    public boolean coverReady() {
        return coverReady;
    }

    private void loadDetails(Song s, int gen) {
        Guest g = s.cast ? guest : null;
        io.execute(() -> {
            if (gen != songGen) return;
            AudioFileInfo info = readInfo(s);
            BufferedImage art = g != null ? g.cover(900) : Covers.load(s, 900);
            SwingUtilities.invokeLater(() -> {
                if (gen != songGen) return;
                fileInfo = info;
                cover = art;
                coverReady = true;
                firePlayer();
            });
        });
    }

    /** From the file's own header; for MP4 and the like, what ffprobe found. */
    static AudioFileInfo readInfo(Song s) {
        if (s.cast) return s.info();
        try (RandomAccessFile f = new RandomAccessFile(s.path, "r")) {
            AudioFileInfo i = AudioFileInfo.read(ByteSource.of(f));
            boolean known = java.util.Set.of("flac", "mp3", "mp2", "mp1", "opus", "vorbis").contains(s.codec) || s.codec.startsWith("pcm_");
            if (i != null && i.sampleRate > 0 && known) return i;
        } catch (Exception ignored) {
        }
        return s.info();
    }

    /** {output rate text, bit text, channel text, note} for the device tab. */
    public String[] deviceInfo() {
        AudioEngine.Format f = engine.format();
        if (f == null) return new String[]{"—", "—", "—", "開始播放後會顯示實際送出的格式。"};
        String rate = AudioFileInfo.rateText(f.deviceRate);
        StringBuilder n = new StringBuilder();
        if (!f.device.isEmpty()) n.append("輸出到").append(f.device).append("。");
        n.append("播放器以 ").append(AudioFileInfo.rateText(f.rate)).append(" 送出");
        if (f.deviceRate != f.rate) n.append("，Windows 以 ").append(rate).append(" 輸出，中間會重新取樣。");
        else n.append("，和 Windows 輸出相同，不必重新取樣。");
        return new String[]{rate, "32 bit 浮點", AudioFileInfo.channelText(2), n.toString()};
    }

    // ------------------------------------------------------------------ analysis

    public LiveAnalyzer analyzer() {
        return analyzer;
    }

    public LyricsController lyrics() {
        return lyrics;
    }

    public WholeSongAnalyzer.Result wholeResult() {
        return wholeResult;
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
        Song s = current;
        if (s == null || whole != null) return;
        WholeSongAnalyzer w = new WholeSongAnalyzer();
        whole = w;
        wholeDone = 0;
        wholeError = null;
        wholeResult = null;
        fireWhole();
        wholeExec.execute(() -> w.run(s.path, s.rate > 192000 ? 176400 : s.rate, s.channels, s.durationMs, new WholeSongAnalyzer.Progress() {
            private void ui(Runnable r) {
                SwingUtilities.invokeLater(() -> {
                    if (whole != w) return;
                    r.run();
                    fireWhole();
                });
            }

            @Override
            public void onProgress(int done, int total) {
                ui(() -> wholeDone = done);
            }

            @Override
            public void onDone(WholeSongAnalyzer.Result r) {
                ui(() -> {
                    whole = null;
                    wholeResult = r;
                });
            }

            @Override
            public void onError(String msg) {
                ui(() -> {
                    whole = null;
                    wholeError = msg;
                });
            }
        }));
    }

    // ------------------------------------------------------------------ Discord / saving

    /** Paused shows nothing, like Spotify. Nor does a song from another device: that one tells Discord itself, and its texts are a stranger's. */
    public void pushDiscord() {
        if (current != null && guest == null && wantPlaying && prefs.get(Settings.DISCORD, true)) DiscordPresence.playing(current, position(), duration());
        else DiscordPresence.nothing();
    }

    private void saveState() {
        if (current == null || guest != null) return;
        StringBuilder q = new StringBuilder();
        for (int i = Math.max(0, index - 1500), to = Math.min(queue.size(), index + 1500); i < to; i++) {
            if (q.length() > 0) q.append(',');
            q.append(queue.get(i).id);
        }
        prefs.put(Settings.LAST_SONG, current.id);
        prefs.put(Settings.LAST_POS, Math.max(0L, position()));
        prefs.put(Settings.QUEUE, q.toString());
    }

    private void restoreState() {
        if (guest != null) return;
        long id = prefs.get(Settings.LAST_SONG, -1L);
        if (id < 0 || library.isEmpty()) return;
        Map<Long, Song> byId = new HashMap<>();
        for (Song s : library) byId.put(s.id, s);
        Song last = byId.get(id);
        if (last == null) return;
        List<Song> q = new ArrayList<>();
        for (String part : Arrays.asList(prefs.get(Settings.QUEUE, "").split(","))) {
            try {
                Song s = byId.get(Long.parseLong(part.trim()));
                if (s != null) q.add(s);
            } catch (NumberFormatException ignored) {
            }
        }
        if (!q.contains(last)) q = new ArrayList<>(library);
        queue = q;
        index = q.indexOf(last);
        start(last, prefs.get(Settings.LAST_POS, 0L), false);
    }
}
