package tw.colin.shengjing;


import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.swing.SwingUtilities;
import javax.swing.Timer;

import tw.colin.floatlyrics.core.Candidate;
import tw.colin.floatlyrics.core.ChineseConverter;
import tw.colin.floatlyrics.core.KugouSource;
import tw.colin.floatlyrics.core.LrclibSource;
import tw.colin.floatlyrics.core.Lyrics;
import tw.colin.floatlyrics.core.LyricsRepository;
import tw.colin.floatlyrics.core.MusixmatchSource;
import tw.colin.floatlyrics.core.NeteaseSource;
import tw.colin.floatlyrics.core.QqMusicSource;
import tw.colin.floatlyrics.core.TrackInfo;
import tw.colin.floatlyrics.core.WordLyrics;
import tw.colin.shengjing.meta.ByteSource;
import tw.colin.shengjing.meta.TagLyrics;

/**
 * Lyrics for the playing song: the file's own lyrics (embedded tag, or a .lrc next to it) first, then the
 * FloatLyrics 1.7.1 engine (NetEase → QQ Music → Kugou → LRCLIB, word timing, translation, romaji, cache),
 * wired up the same way as in FloatLyrics' LyricService.
 */
public final class LyricsController {
    public static final int ST_IDLE = 0, ST_LOADING = 1, ST_FOUND = 2, ST_NOT_FOUND = 3, ST_INSTRUMENTAL = 4, ST_ERROR = 5;

    public interface Listener {
        void onLyricsChanged();
    }

    private final Prefs prefs, offsets, localKinds;
    private final LyricsRepository repo;
    private final ExecutorService io = Executors.newSingleThreadExecutor(DAEMON);
    private final Listener listener;

    private TrackInfo track;
    private String trackHash;
    private Song song;
    private Lyrics lyrics;
    private int status = ST_IDLE;
    private String statusMsg = "";
    private String localKind;          // "內嵌歌詞" / ".lrc 檔" when the lyrics came from the file itself
    private boolean findingWords, translating;
    private int songOffset;
    private int gen;
    private int retries;

    private static final java.util.concurrent.ThreadFactory DAEMON = r -> {
        Thread t = new Thread(r, "lyrics");
        t.setDaemon(true);
        return t;
    };

    static ChineseConverter converter() {
        return new ChineseConverter(() -> LyricsController.class.getResourceAsStream("/s2tw.txt"));
    }

    public LyricsController(Listener l) {
        listener = l;
        prefs = Settings.get();
        offsets = Prefs.open("song_offsets");
        localKinds = Prefs.open("local_lyrics");
        ChineseConverter conv = converter();
        ExecutorService bg = Executors.newSingleThreadExecutor(DAEMON);
        ExecutorService enrichBg = Executors.newSingleThreadExecutor(DAEMON);
        repo = new LyricsRepository(AppDirs.sub("lyrics"), bg, enrichBg, SwingUtilities::invokeLater, conv, new LrclibSource(), new NeteaseSource());
        repo.setExtraSources(new QqMusicSource(), new KugouSource());
        repo.setWordSources(new MusixmatchSource(new File(AppDirs.home(), "musixmatch.token")));
        repo.preload();
    }

    // ------------------------------------------------------------------ state for the UI

    public Lyrics lyrics() {
        return lyrics;
    }

    public int status() {
        return status;
    }

    public boolean translating() {
        return translating;
    }

    public String statusMessage() {
        return statusMsg;
    }

    public int songOffset() {
        return songOffset;
    }

    public TrackInfo track() {
        return track;
    }

    /** "LRCLIB · 已自動匹配 · 歌名 / 歌手" style line under the panel title. */
    public String sourceLine() {
        switch (status) {
            case ST_LOADING:
                return localKind == null ? "正在搜尋歌詞…" : "讀取" + localKind + "…";
            case ST_FOUND:
                break;
            case ST_IDLE:
                return "";
            default:
                return statusMsg;
        }
        Lyrics l = lyrics;
        StringBuilder sb = new StringBuilder();
        if (localKind != null) {
            sb.append(localKind).append(" · 本機");
        } else {
            sb.append(sourceName(l.source));
            sb.append(l.manual ? " · 手動選擇" : " · 已自動匹配");
            String mt = l.matchTitle == null ? "" : l.matchTitle;
            String ma = l.matchArtist == null ? "" : l.matchArtist;
            if (!mt.isEmpty()) sb.append(" · ").append(mt).append(ma.isEmpty() ? "" : " / " + ma);
        }
        if (songOffset != 0) sb.append(" · 偏移 ").append(formatOffset(songOffset));
        return sb.toString();
    }

    /** Second info line: word timing / translation progress. */
    public String extraLine() {
        Lyrics l = lyrics;
        if (status != ST_FOUND || l == null) return "";
        if (l.estimated) return "沒有時間軸，捲動時間是估計的";
        StringBuilder sb = new StringBuilder();
        String w = WordLyrics.describe(l.wordSource, l.wordLineCount(), l.textLineCount(), l.wordLog, findingWords);
        if (!w.isEmpty()) sb.append(w);
        if (translating) sb.append(sb.length() > 0 ? " · " : "").append("翻譯中…");
        return sb.toString();
    }

    /** Badge: 逐字同步 / 逐句同步 / 估計時間. */
    public String modeLabel() {
        Lyrics l = lyrics;
        if (status != ST_FOUND || l == null) return "";
        if (l.estimated) return "估計時間";
        if (l.hasWords() && prefs.get(Settings.WORD_SYNC, true)) return "逐字同步";
        return "逐句同步";
    }

    public static String sourceName(String id) {
        if (id == null) return "";
        switch (id) {
            case "netease": return "網易雲音樂";
            case "qq": return "QQ音樂";
            case "kugou": return "酷狗音樂";
            case "lrclib": return "LRCLIB";
            case "manual": return "手動";
            default: return id;
        }
    }

    public static String formatOffset(int ms) {
        if (ms == 0) return "0 秒";
        return (ms > 0 ? "提前 " : "延後 ") + String.format(java.util.Locale.US, "%.1f", Math.abs(ms) / 1000f) + " 秒";
    }

    // ------------------------------------------------------------------ loading

    public void load(final Song s) {
        final int g = ++gen;
        song = s;
        track = new TrackInfo(s.title, s.artist, s.album, s.durationMs, "tw.colin.shengjing");
        trackHash = track.hash();
        lyrics = null;
        localKind = null;
        findingWords = translating = false;
        retries = 0;
        songOffset = offsets.get(trackHash, 0);
        status = ST_LOADING;
        statusMsg = "";
        retry.stop();
        notifyChanged();
        io.execute(new Runnable() {
            @Override
            public void run() {
                final String[] local = readLocal(s);
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        if (g != gen) return;
                        afterLocal(g, local);
                    }
                });
            }
        });
    }

    private void afterLocal(final int g, final String[] local) {
        final TrackInfo t = track;
        LyricsRepository.Result cached = repo.cached(t, options());
        if (local != null) {
            String kind = localKinds.get(trackHash, (String) null);
            if (cached != null && cached.status == LyricsRepository.Result.FOUND && cached.lyrics != null
                    && cached.lyrics.manual && kind != null) {
                localKind = kind;
                apply(cached);
                return;
            }
            localKind = local[1];
            notifyChanged();
            repo.useManualLrc(local[0], t, options(), new LyricsRepository.Callback() {
                @Override
                public void onResult(LyricsRepository.Result r) {
                    if (g != gen) return;
                    if (r.status == LyricsRepository.Result.FOUND) {
                        localKinds.put(trackHash, local[1]);
                        apply(r);
                    } else {
                        localKind = null;          // unreadable local text: search online instead
                        startOnline(g);
                    }
                }
            });
            return;
        }
        if (localKinds.has(trackHash)) localKinds.put(trackHash, null);
        if (cached != null) {
            apply(cached);
            return;
        }
        startOnline(g);
    }

    private void startOnline(final int g) {
        status = ST_LOADING;
        notifyChanged();
        repo.load(track, options(), new LyricsRepository.Callback() {
            @Override
            public void onResult(LyricsRepository.Result r) {
                if (g != gen) return;
                apply(r);
            }
        });
    }

    private final Timer retry = new Timer(20000, e -> {
        if (track != null && status == ST_ERROR) startOnline(gen);
    });

    {
        retry.setRepeats(false);
    }

    private void apply(LyricsRepository.Result r) {
        findingWords = false;
        switch (r.status) {
            case LyricsRepository.Result.FOUND:
                lyrics = r.lyrics;
                status = ST_FOUND;
                statusMsg = "";
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        maybeEnrich(false);
                        maybeFindWords();
                    }
                });
                break;
            case LyricsRepository.Result.INSTRUMENTAL:
                lyrics = null;
                status = ST_INSTRUMENTAL;
                statusMsg = "純音樂";
                break;
            case LyricsRepository.Result.ERROR:
                lyrics = null;
                status = ST_ERROR;
                statusMsg = r.message;
                if (retries < 3) {
                    retries++;
                    retry.stop();
                    retry.setInitialDelay(20000 * retries);
                    retry.start();
                }
                break;
            default:
                lyrics = null;
                status = ST_NOT_FOUND;
                statusMsg = r.message == null || r.message.isEmpty() ? "找不到歌詞" : r.message;
                break;
        }
        notifyChanged();
    }

    /** Foreign lyrics without a Chinese translation / Japanese without romaji: look in the background. */
    private void maybeEnrich(boolean force) {
        final Lyrics target = lyrics;
        final TrackInfo t = track;
        if (t == null || target == null || target.instrumental || target.isEmpty()) return;
        LyricsRepository.Options o = options();
        boolean needTrans = target.foreign && !target.hasTranslation();
        boolean needRoma = target.japanese && o.romaji && !target.hasRomaji();
        boolean realign = target.needsRealign && o.smartMatch;
        if (!force && !needTrans && !needRoma && !realign) return;
        if (!o.smartMatch && "off".equals(o.mtMode)) return;
        final int g = gen;
        final boolean quiet = !force && !needTrans && !needRoma;
        if (!quiet) {
            translating = true;
            notifyChanged();
        }
        LyricsRepository.Callback cb = new LyricsRepository.Callback() {
            @Override
            public void onResult(LyricsRepository.Result r) {
                if (g != gen || lyrics != target) return;
                translating = false;
                if (r.status == LyricsRepository.Result.FOUND && r.lyrics != null
                        && (r.lyrics.hasTranslation() || r.lyrics.hasRomaji())) {
                    lyrics = r.lyrics;
                }
                notifyChanged();
            }
        };
        if (force) repo.retranslate(t, o, cb);
        else repo.enrich(t, o, false, cb);
    }

    /** Lyrics without word timing: borrow 逐字 timing from QQ Music / Kugou / NetEase / Musixmatch. */
    private void maybeFindWords() {
        final Lyrics target = lyrics;
        final TrackInfo t = track;
        if (t == null || target == null || target.instrumental || target.isEmpty() || target.hasWords()) return;
        if (target.estimated) return;
        if (!prefs.get(Settings.WORD_SYNC, true)) return;
        final int g = gen;
        findingWords = true;
        notifyChanged();
        repo.findWords(t, options(), new LyricsRepository.Callback() {
            @Override
            public void onResult(LyricsRepository.Result r) {
                if (g != gen) return;
                findingWords = false;
                if (lyrics != null && !lyrics.hasWords()) {
                    if (r.status == LyricsRepository.Result.FOUND && r.lyrics != null && r.lyrics.hasWords()
                            && !(lyrics.hasTranslation() && !r.lyrics.hasTranslation())) {
                        lyrics = r.lyrics;
                    } else if (r.status != LyricsRepository.Result.FOUND && !r.message.isEmpty()) {
                        lyrics.wordLog = r.message;
                    }
                }
                notifyChanged();
            }
        });
    }

    LyricsRepository.Options options() {
        LyricsRepository.Options o = new LyricsRepository.Options();
        o.first = prefs.get(Settings.SOURCE_FIRST, "netease");
        o.neteaseFirst = !"lrclib".equals(o.first);
        o.s2t = prefs.get(Settings.S2T, true);
        o.smartMatch = prefs.get(Settings.SMART_MATCH, true);
        o.mtMode = prefs.get(Settings.MT_MODE, "google");
        o.romaji = prefs.get(Settings.ROMAJI, true);
        return o;
    }

    // ------------------------------------------------------------------ user actions

    /** Time on the lyrics' clock for a player position (positive offset = lyrics earlier). */
    public long lyricTime(long positionMs) {
        return positionMs + songOffset;
    }

    public void adjustOffset(int deltaMs) {
        if (trackHash == null) return;
        songOffset = deltaMs == 0 ? 0 : songOffset + deltaMs;
        if (songOffset == 0) offsets.put(trackHash, null);
        else offsets.put(trackHash, songOffset);
        notifyChanged();
    }

    /** Throw away what was saved for this song and look again (online when the file has no lyrics). */
    public void research() {
        final Song s = song;
        if (s == null) return;
        localKinds.put(trackHash, null);
        repo.forget(track, new Runnable() {
            @Override
            public void run() {
                load(s);
            }
        });
    }

    /** Skip the file's own lyrics this time and search online. */
    public void searchOnlineInstead() {
        if (track == null) return;
        final int g = ++gen;
        localKind = null;
        localKinds.put(trackHash, null);
        repo.forget(track, new Runnable() {
            @Override
            public void run() {
                if (g == gen) startOnline(g);
            }
        });
    }

    public void search(String query, LyricsRepository.ListCallback cb) {
        repo.search(query, track, cb);
    }

    public void select(Candidate c) {
        final TrackInfo t = track;
        if (t == null) return;
        final int g = ++gen;
        status = ST_LOADING;
        localKind = null;
        localKinds.put(trackHash, null);
        notifyChanged();
        repo.select(c, t, options(), new LyricsRepository.Callback() {
            @Override
            public void onResult(LyricsRepository.Result r) {
                if (g != gen) return;
                apply(r);
            }
        });
    }

    public void retranslate() {
        maybeEnrich(true);
    }

    public void settingsChanged() {
        if (song != null) load(song);
    }

    private void notifyChanged() {
        if (listener != null) listener.onLyricsChanged();
    }

    // ------------------------------------------------------------------ the file's own lyrics

    /** {text, kind} of lyrics inside the file or in a .lrc beside it; null when there are none. */
    private String[] readLocal(Song s) {
        if (prefs.get(Settings.LOCAL_FIRST, true)) {
            String t = embedded(s);
            if (usable(t)) return new String[]{t, "內嵌歌詞"};
            t = sidecar(s);
            if (usable(t)) return new String[]{t, ".lrc 檔"};
        }
        return null;
    }

    private static boolean usable(String t) {
        return t != null && t.trim().length() >= 8;
    }

    private String embedded(Song s) {
        String t = null;
        if (!s.cast) try (RandomAccessFile in = new RandomAccessFile(s.path, "r")) {
            t = TagLyrics.read(ByteSource.of(in));
        } catch (Exception ignored) {
        }
        if (usable(t)) return t;
        try {                                       // Ogg and Opus keep them in a place only ffprobe reads
            byte[] p = Ffmpeg.probe(s.path);
            return p == null ? null : new Song.Tags(p).lyrics();
        } catch (org.json.JSONException e) {
            return null;
        }
    }

    private static String sidecar(Song s) {
        if (s.path == null || s.cast) return null;
        int dot = s.path.lastIndexOf('.');
        int slash = s.path.lastIndexOf(File.separatorChar);
        String base = dot > slash ? s.path.substring(0, dot) : s.path;
        String[] names = {base + ".lrc"};
        for (String n : names) {
            File f = new File(n);
            try {
                if (!f.isFile() || f.length() > 2_000_000) continue;
                byte[] b = new byte[(int) f.length()];
                FileInputStream in = new FileInputStream(f);
                try {
                    int got = 0;
                    while (got < b.length) {
                        int r = in.read(b, got, b.length - got);
                        if (r < 0) break;
                        got += r;
                    }
                } finally {
                    in.close();
                }
                return decodeText(b);
            } catch (Exception ignored) {
                // unreadable
            }
        }
        return null;
    }

    /** .lrc files come in UTF-8, UTF-16 (BOM), Big5 or GBK. */
    static String decodeText(byte[] b) {
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) return new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) return new String(b, 2, b.length - 2, Charset.forName("UTF-16BE"));
        String[] tries = {"UTF-8", "Big5", "GB18030"};
        for (String cs : tries) {
            try {
                String s = Charset.forName(cs).newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(b)).toString();
                if (!s.isEmpty() && s.charAt(0) == '\uFEFF') s = s.substring(1);
                return s;
            } catch (CharacterCodingException ignored) {
            }
        }
        return new String(b, Charset.forName("UTF-8"));
    }

    public List<Lyrics.Line> lines() {
        return lyrics == null ? null : lyrics.lines;
    }
}
