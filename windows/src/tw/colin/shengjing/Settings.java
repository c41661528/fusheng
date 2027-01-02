package tw.colin.shengjing;

/** Setting names and defaults; the same as in the Android app, plus what only a PC needs. */
public final class Settings {
    public static final String SOURCE_FIRST = "source_first";   // netease | qq | kugou | lrclib
    public static final String S2T = "s2t";
    public static final String SMART_MATCH = "smart_match";
    public static final String MT_MODE = "mt_mode";             // off | google
    public static final String ROMAJI = "romaji";
    public static final String WORD_SYNC = "word_sync";
    public static final String SHOW_TRANS = "show_trans";
    public static final String SHOW_ROMA = "show_roma";
    public static final String LOCAL_FIRST = "local_first";
    public static final String SORT = "sort";
    public static final String LIB_MODE = "lib_mode";           // 0 album, 1 folder, 2 all songs, 3 queue
    public static final String LOOP = "loop";
    public static final String SHUFFLE = "shuffle";
    public static final String VOLUME = "volume";
    public static final String LAST_SONG = "last_song";
    public static final String LAST_POS = "last_pos";
    public static final String QUEUE = "queue";
    public static final String GONIO_ZOOM = "gonio_zoom";
    public static final String GONIO_NORM = "gonio_norm";
    public static final String THEME_ACCENT = "theme_accent";   // ARGB, 0 = default purple
    public static final String THEME_GRAPH = "theme_graph";     // ARGB, 0 = same as the main colour
    public static final String ANALYSIS_TAB = "analysis_tab";
    public static final String DISCORD = "discord";

    public static final String RECEIVE = "receive", RECEIVE_ID = "receive_id";
    public static final String FOLDERS = "folders";             // one path per line
    public static final String LEFT_OPEN = "left_open", RIGHT_OPEN = "right_open";
    public static final String LEFT_W = "left_w", RIGHT_W = "right_w";
    public static final String WINDOW = "window";               // x,y,w,h,maximised

    private Settings() {}

    public static Prefs get() {
        return Prefs.open("settings");
    }
}
