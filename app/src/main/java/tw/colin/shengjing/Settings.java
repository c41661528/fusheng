package tw.colin.shengjing;

import android.content.Context;
import android.content.SharedPreferences;

/** Preference keys and defaults. Lyric options default to FloatLyrics' own defaults. */
public final class Settings {
    public static final String FILE = "settings";

    public static final String SOURCE_FIRST = "source_first";   // netease | qq | kugou | lrclib
    public static final String S2T = "s2t";
    public static final String SMART_MATCH = "smart_match";
    public static final String MT_MODE = "mt_mode";             // off | google
    public static final String ROMAJI = "romaji";
    public static final String WORD_SYNC = "word_sync";
    public static final String SHOW_TRANS = "show_trans";
    public static final String SHOW_ROMA = "show_roma";
    public static final String LOCAL_FIRST = "local_first";     // use embedded / .lrc lyrics first
    public static final String SORT = "sort";
    public static final String LIB_MODE = "lib_mode";            // 0 album, 1 folder, 2 all songs
    public static final String LOOP = "loop";                   // 0 off, 1 all, 2 one
    public static final String SHUFFLE = "shuffle";
    public static final String VOLUME = "volume";
    public static final String LAST_SONG = "last_song";
    public static final String LAST_POS = "last_pos";
    public static final String QUEUE = "queue";                 // comma-separated ids
    public static final String GONIO_ZOOM = "gonio_zoom";
    public static final String GONIO_NORM = "gonio_norm";
    public static final String THEME_ACCENT = "theme_accent";   // ARGB, 0 = default purple
    public static final String THEME_GRAPH = "theme_graph";     // ARGB, 0 = same as the main colour

    public static final String NOW_LYRICS = "now_lyrics";       // 播放 page shows the full lyrics instead of the cover
    public static final String ANALYSIS_TAB = "analysis_tab";   // 0 spectrum, 1 stereo field
    public static final String DISCORD = "discord";             // show the song on the user's Discord profile
    public static final String DISCORD_COVER_LINK = "discord_cover_link";   // the file's own cover: false mp:…, true https://media.discordapp.net/…

    public static final String CAST_TYPED = "cast_typed";       // devices added by address, one per line: address, id, name (tabs between)

    private Settings() {}

    public static SharedPreferences get(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }
}
