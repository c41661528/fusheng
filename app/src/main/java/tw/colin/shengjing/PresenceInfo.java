package tw.colin.shengjing;

import java.util.Locale;

import tw.colin.floatlyrics.core.TextNorm;
import tw.colin.floatlyrics.core.TrackInfo;

/** What Discord is told about the song that is playing. Plain Java, so that the JVM tests can check it. */
final class PresenceInfo {
    /** Discord's limits for each line of text, in characters. */
    static final int MIN = 2, MAX = 128;

    final String title, artist, album;      // ready to send; null = leave the line out
    /** Milliseconds since the epoch. end is 0 when the song's length is not known. */
    final long start, end;
    /** The song as the file names it, for finding its cover. */
    final TrackInfo track;
    /** Where the file is, for the cover in it; never sent. Empty = not known. */
    final String file;

    private PresenceInfo(TrackInfo track, String file, long start, long end) {
        this.track = track;
        this.file = file;
        this.title = fit(track.title);
        this.artist = fit(track.artist);
        this.album = fit(track.album);
        this.start = start;
        this.end = end;
    }

    static PresenceInfo of(String title, String artist, String album, long posMs, long durMs, long nowMs) {
        return of(title, artist, album, "", posMs, durMs, nowMs);
    }

    static PresenceInfo of(String title, String artist, String album, String file, long posMs, long durMs, long nowMs) {
        long start = nowMs - Math.max(0, posMs);
        return new PresenceInfo(new TrackInfo(title, artist, album, durMs, ""), file, start, durMs > 0 ? start + durMs : 0);
    }

    /** Which cover belongs to it: the same song on another album has another one. */
    String coverKey() {
        return TextNorm.md5(track.key() + "\n" + track.album.toLowerCase(Locale.ROOT));
    }

    /** The same song at the same place. The start wobbles a little from one reading of the position to the next. */
    boolean same(PresenceInfo o) {
        return o != null && eq(title, o.title) && eq(artist, o.artist) && eq(album, o.album)
                && Math.abs(start - o.start) < 1500 && Math.abs(end - o.end) < 1500;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /** Cuts long text, and gives a one-character title (「花」) an invisible second one: Discord refuses a single one. */
    static String fit(String s) {
        s = s == null ? "" : s.trim();
        if (s.isEmpty()) return null;
        if (s.length() < MIN) return s + "\u200B";
        if (s.length() <= MAX) return s;
        int n = MAX - 1;
        if (Character.isHighSurrogate(s.charAt(n - 1))) n--;        // never half an emoji
        return s.substring(0, n) + "…";
    }
}
