package tw.colin.shengjing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.session.MediaController;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import tw.colin.floatlyrics.core.Candidate;
import tw.colin.floatlyrics.core.LyricsRepository;
import tw.colin.floatlyrics.core.TextNorm;
import tw.colin.floatlyrics.core.TrackInfo;
import tw.colin.shengjing.ui.Backdrop;
import tw.colin.shengjing.ui.CoverView;
import tw.colin.shengjing.ui.Pager;
import tw.colin.shengjing.ui.Sheet;
import tw.colin.shengjing.ui.Ui;

/**
 * The frame around three swipeable pages ({@link LibraryPage}, {@link NowPage}, {@link AnalysisPage}): bottom
 * navigation, the mini player, the menus and dialogs, and the link to {@link PlayerService}.
 */
public final class MainActivity extends Activity implements PlayerService.UiListener {
    private static final int REQ_PERMS = 1;
    private static final String[] PAGE_NAMES = {"音樂庫", "播放", "分析"};
    private static final int[] PAGE_ICONS = {R.drawable.ic_tab_library, R.drawable.ic_tab_play, R.drawable.ic_tab_analysis};
    private static final int MINI_H = 62;

    private final Handler main = new Handler(Looper.getMainLooper());
    PlayerService svc;
    SharedPreferences prefs;
    ArtLoader art;
    Backdrop backdrop;
    private boolean resumed;

    private Pager pager;
    private LibraryPage library;
    private NowPage now;
    private AnalysisPage analysis;

    private LinearLayout column, tabBar;
    private final ImageView[] tabIcons = new ImageView[3];
    private final TextView[] tabNames = new TextView[3];
    private final View[] tabCells = new View[3];
    private View pill;
    private boolean typing;                // keyboard up: the navigation and mini player step aside

    private FrameLayout mini;
    private CoverView miniCover;
    private TextView miniTitle, miniSub;
    private ImageButton miniPlay;
    private View miniProgress;
    private long miniCoverSong = -1;
    private long lastShownSong = -1;
    private int startPage = 1;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(null);
        prefs = Settings.get(this);
        Ui.applyTheme(prefs.getInt(Settings.THEME_ACCENT, 0), prefs.getInt(Settings.THEME_GRAPH, 0));
        art = new ArtLoader(this);
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) w.setNavigationBarContrastEnforced(false);
        if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false);
        else w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        // nothing to play yet: start where the music is
        startPage = b != null ? b.getInt("page", 1) : prefs.getLong(Settings.LAST_SONG, -1) >= 0 ? 1 : 0;
        setContentView(buildRoot());
        if (b != null) library.reopen(b.getString("group"));
        startService(new Intent(this, PlayerService.class));
        askPermissions();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", pager.page());
        out.putString("group", library.openKey());
    }

    private static String musicPermission() {
        return Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE";
    }

    private void askPermissions() {
        List<String> want = new ArrayList<String>();
        if (!Library.canRead(this)) want.add(musicPermission());
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            want.add("android.permission.POST_NOTIFICATIONS");
        if (!want.isEmpty()) requestPermissions(want.toArray(new String[0]), REQ_PERMS);
    }

    void grantMusic() {
        askPermissions();
        if (!shouldShowRequestPermissionRationale(musicPermission())) openAppSettings();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (svc != null) svc.loadLibrary(true);
        library.refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        attach();
        main.post(tick);
    }

    @Override
    protected void onPause() {
        resumed = false;
        main.removeCallbacks(tick);
        if (svc != null) svc.setUiActive(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (svc != null) svc.removeListener(this);
        art.shutdown();
        super.onDestroy();
    }

    private void attach() {
        PlayerService s = PlayerService.get();
        if (s == null) {
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (resumed) attach();
                }
            }, 50);
            return;
        }
        if (svc != s) {
            if (svc != null) svc.removeListener(this);
            svc = s;
            svc.addListener(this);
        }
        svc.setUiActive(true);
        svc.loadLibrary(false);
        library.refresh();
        onPlayerChanged();
        onLyricsChanged();
        onWholeChanged();
    }

    // ================================================================== frame

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        backdrop = new Backdrop(this);
        root.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(-1, -1));
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                int l, t, r, bt, ime = 0;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    l = s.left;
                    t = s.top;
                    r = s.right;
                    bt = s.bottom;
                    if (in.isVisible(WindowInsets.Type.ime())) ime = in.getInsets(WindowInsets.Type.ime()).bottom;
                } else {
                    l = in.getSystemWindowInsetLeft();
                    t = in.getSystemWindowInsetTop();
                    r = in.getSystemWindowInsetRight();
                    bt = in.getSystemWindowInsetBottom();
                    if (bt > dp(120)) ime = bt;           // before Android 11 the keyboard comes as a tall bottom inset
                }
                typing = ime > bt || ime > dp(120);
                column.setPadding(l, t, r, typing ? ime : 0);
                tabBar.setPadding(0, 0, 0, bt);           // the bar's own colour runs down to the edge of the screen
                tabBar.setVisibility(typing ? View.GONE : View.VISIBLE);
                boolean low = getResources().getConfiguration().screenHeightDp < 480;
                for (TextView n : tabNames) n.setVisibility(low && getResources().getConfiguration().screenWidthDp > 480 ? View.GONE : View.VISIBLE);
                placeMini();
                return in;
            }
        });

        pager = new Pager(this);
        library = new LibraryPage(this);
        now = new NowPage(this);
        analysis = new AnalysisPage(this, pager);
        pager.addView(library);
        pager.addView(now);
        pager.addView(analysis);
        pager.addNoSwipe(now.seek);
        pager.setOnPageChange(new Pager.OnPageChange() {
            @Override
            public void onPageChanged(int p) {
                markTab(p);
                if (p != 0) library.leaveSearch();
                if (p == 2 && svc != null) analysis.refreshSlow(true);
            }

            @Override
            public void onScrolled(float pos) {
                follow(pos);
            }
        });
        FrameLayout stage = new FrameLayout(this);
        stage.addView(pager, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(buildMini(), new FrameLayout.LayoutParams(-1, dp(MINI_H), Gravity.BOTTOM));
        column.addView(stage, Ui.lp(-1, 0, 1));
        column.addView(buildTabBar(), Ui.lp(-1, -2));
        pager.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (r - l == or - ol) return;
                if (ol == or) pager.setPage(startPage, false);     // first layout
                v.post(new Runnable() {
                    @Override
                    public void run() {
                        markTab(pager.page());
                        follow(pager.page());
                    }
                });
            }
        });
        return root;
    }

    private View buildTabBar() {
        tabBar = new LinearLayout(this);
        tabBar.setBackgroundColor(Ui.NAV);
        FrameLayout f = new FrameLayout(this);
        pill = new View(this);
        pill.setBackground(Ui.round(Ui.alpha(Ui.ACCENT_TEXT, 0x38), dp(15)));
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(58), dp(30));
        pp.topMargin = dp(7);
        f.addView(pill, pp);
        LinearLayout r = Ui.row(this);
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(0, dp(7), 0, dp(8));
            tabIcons[i] = Ui.icon(this, PAGE_ICONS[i], Ui.TEXT2);
            c.addView(tabIcons[i], Ui.margins(Ui.lp(dp(24), dp(24)), 0, dp(3), 0, dp(3)));
            tabNames[i] = Ui.text(this, PAGE_NAMES[i], 12, Ui.TEXT2);
            tabNames[i].setSingleLine(true);
            c.addView(tabNames[i], Ui.margins(Ui.lp(-2, -2), 0, dp(4), 0, 0));
            c.setContentDescription(PAGE_NAMES[i]);
            c.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // tapping 音樂庫 again goes back to the top level, like other apps
                    if (idx == 0 && pager.page() == 0) library.back();
                    pager.setPage(idx, true);
                }
            });
            tabCells[i] = c;
            r.addView(c, Ui.lp(0, -2, 1));
        }
        f.addView(r, new FrameLayout.LayoutParams(-1, -2));
        tabBar.addView(f, Ui.lp(-1, -2));
        return tabBar;
    }

    private void markTab(int p) {
        for (int i = 0; i < 3; i++) {
            boolean on = i == p;
            tabIcons[i].setImageTintList(ColorStateList.valueOf(on ? Ui.ACCENT_TEXT : Ui.TEXT2));
            tabNames[i].setTextColor(on ? Ui.TEXT : Ui.TEXT2);
            tabNames[i].setTypeface(Typeface.create(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL));
            tabCells[i].setSelected(on);
        }
    }

    /** Everything that moves with the swipe: the mark on the tabs, the glow behind 播放, the mini player. */
    private void follow(float pos) {
        float tw = tabCells[0].getWidth();
        if (tw > 0) pill.setTranslationX(pos * tw + (tw - pill.getLayoutParams().width) / 2f);
        backdrop.setAlpha(Math.max(0, 1 - Math.abs(pos - 1)));
        placeMini();
    }

    void showPage(int p) {
        pager.setPage(p, true);
    }

    boolean pageVisible(int p) {
        return pager.isVisible(p);
    }

    // ================================================================== mini player

    private View buildMini() {
        mini = new FrameLayout(this);
        mini.setBackgroundColor(0xFF231F30);
        LinearLayout r = Ui.row(this);
        r.setPadding(dp(12), 0, dp(6), 0);
        r.setBackground(Ui.rowRipple());
        miniCover = new CoverView(this, dp(7));
        r.addView(miniCover, Ui.lp(dp(44), dp(44)));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        miniTitle = Ui.text(this, "", 14.5f, Ui.TEXT);
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(TextUtils.TruncateAt.END);
        miniSub = Ui.text(this, "", 12.5f, Ui.TEXT2);
        miniSub.setSingleLine(true);
        miniSub.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(miniTitle);
        t.addView(miniSub, Ui.margins(Ui.lp(-2, -2), 0, dp(3), 0, 0));
        r.addView(t, Ui.margins(Ui.lp(0, -2, 1), dp(12), 0, dp(6), 0));
        miniPlay = Ui.iconButton(this, R.drawable.ic_play, "播放", Ui.TEXT);
        miniPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (svc != null) svc.toggle();
            }
        });
        ImageButton next = Ui.iconButton(this, R.drawable.ic_next, "下一首", Ui.TEXT);
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (svc != null) svc.next(true);
            }
        });
        r.addView(miniPlay, Ui.lp(dp(48), dp(48)));
        r.addView(next, Ui.lp(dp(48), dp(48)));
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPage(1);
            }
        });
        mini.addView(r, new FrameLayout.LayoutParams(-1, -1));
        View track = new View(this);
        track.setBackgroundColor(0x1FFFFFFF);
        mini.addView(track, new FrameLayout.LayoutParams(-1, dp(2), Gravity.TOP));
        miniProgress = new View(this);
        miniProgress.setBackgroundColor(Ui.ACCENT_TEXT);
        miniProgress.setPivotX(0);
        miniProgress.setScaleX(0);
        mini.addView(miniProgress, new FrameLayout.LayoutParams(-1, dp(2), Gravity.TOP));
        mini.setVisibility(View.INVISIBLE);
        return mini;
    }

    /** Slides out of the way as 播放 comes in, without changing the size of any page. */
    private void placeMini() {
        boolean has = svc != null && svc.current() != null && !typing;
        int space = has ? dp(MINI_H) : 0;
        library.setBottomSpace(space);
        analysis.setBottomSpace(space);
        int w = Math.max(1, pager.getWidth());
        float away = Math.min(1, Math.abs(pager.getScrollX() / (float) w - 1));
        mini.setTranslationY((1 - away) * dp(MINI_H));
        mini.setVisibility(has && away > 0.01f ? View.VISIBLE : View.INVISIBLE);
    }

    // ================================================================== refresh

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            onTick();
            main.postDelayed(this, 33);
        }
    };

    private void onTick() {
        if (svc == null) return;
        long pos = svc.position(), dur = svc.duration();
        now.tick(pos, dur, svc.lyrics().lyricTime(pos), pager.isVisible(1));
        if (mini.getVisibility() == View.VISIBLE) miniProgress.setScaleX(dur > 0 ? Math.min(1f, pos / (float) dur) : 0);
        if (pager.isVisible(2)) analysis.tick();
    }

    @Override
    public void onPlayerChanged() {
        if (svc == null) return;
        Song s = svc.current();
        boolean playing = svc.wantsPlaying();
        now.showSong();
        // the volume keys are for the device then, also while it is paused
        boolean away = svc.castName() != null;
        if (away != (getMediaController() != null)) setMediaController(away ? new MediaController(this, svc.sessionToken()) : null);
        miniPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        miniPlay.setContentDescription(playing ? "暫停" : "播放");
        if (s != null) {
            Ui.setText(miniTitle, s.title);
            Ui.setText(miniSub, s.subtitle());
            if (svc.coverReady() || miniCoverSong < 0) {
                miniCover.set(svc.cover(), miniCoverSong >= 0);
                miniCoverSong = s.id;
            }
        }
        library.refreshMarks();
        placeMini();
        if (pager.isVisible(2)) analysis.refreshSlow(true);
        if (s != null && lastShownSong != s.id) {
            lastShownSong = s.id;
            analysis.clearSpectrum();
        }
    }

    @Override
    public void onLyricsChanged() {
        if (svc != null) now.showLyricsState();
    }

    @Override
    public void onLibraryChanged() {
        library.refresh();
        onPlayerChanged();
    }

    @Override
    public void onWholeChanged() {
        if (svc != null) analysis.showWhole();
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    String appLabel() {
        String v = "";
        try {
            v = " " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return getString(R.string.app_name) + v;
    }

    @Override
    public void onBackPressed() {
        if (pager.page() == 0 && library.back()) return;
        if (pager.page() != 1) {
            // with nothing to play, 播放 is an empty page: leave instead
            if (svc != null && svc.current() == null) moveTaskToBack(true);
            else pager.setPage(1, true);
        } else if (now.showingLyrics()) now.showLyrics(false, true);
        else moveTaskToBack(true);
    }

    void openAppSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception ignored) {
        }
    }

    // ================================================================== 播放 menu: lyrics, volume, colours

    void nowMenu() {
        if (svc == null) return;
        final LyricsController lc = svc.lyrics();
        final Sheet s = new Sheet(this);
        if (svc.hasVolume()) s.slider(R.drawable.ic_volume, svc.castName() == null ? "App 音量" : "裝置音量", 100, Math.round(svc.volume() * 100), new Sheet.OnValue() {
            @Override
            public void onValue(int v) {
                svc.setVolume(v / 100f);
            }
        });
        s.stepper(R.drawable.ic_clock, "歌詞時間", "延後 0.5 秒", "提前 0.5 秒", new Sheet.Stepper() {
            @Override
            public String step(int dir) {
                lc.adjustOffset(dir * 500);
                return offsetText(lc);
            }
        }, offsetText(lc));
        if (lc.songOffset() != 0) s.item(R.drawable.ic_close, "重設歌詞時間", new Runnable() {
            @Override
            public void run() {
                lc.adjustOffset(0);
            }
        });
        String where = lc.sourceLine(), mode = lc.modeLabel(), extra = lc.extraLine();
        if (!mode.isEmpty()) extra = extra.isEmpty() ? mode : mode + " · " + extra;
        s.item(R.drawable.ic_search, "手動搜尋歌詞", where.isEmpty() ? null
                : "目前：" + where + (extra.isEmpty() ? "" : "\n" + extra), new Runnable() {
            @Override
            public void run() {
                showSearchDialog();
            }
        });
        s.item(R.drawable.ic_refresh, "重新自動搜尋歌詞", new Runnable() {
            @Override
            public void run() {
                lc.research();
            }
        });
        if (lc.sourceLine().contains("本機")) s.item(R.drawable.ic_globe, "這次改用網路歌詞", new Runnable() {
            @Override
            public void run() {
                lc.searchOnlineInstead();
            }
        });
        if (lc.lyrics() != null && lc.lyrics().foreign) s.item(R.drawable.ic_refresh, "重新翻譯", new Runnable() {
            @Override
            public void run() {
                lc.retranslate();
            }
        });
        s.item(R.drawable.ic_lyrics, "歌詞設定", "翻譯、羅馬音、逐字填色、來源", new Runnable() {
            @Override
            public void run() {
                lyricsSettings();
            }
        });
        s.item(R.drawable.ic_palette, "顏色設定", new Runnable() {
            @Override
            public void run() {
                ColorSettingsDialog.show(MainActivity.this);
            }
        });
        if (DiscordPresence.available()) s.toggle(R.drawable.ic_globe, "在 Discord 顯示正在聽的歌",
                DiscordPresence.error() == null ? "手機要裝 Discord 並登入；封面會用歌名和歌手向 iTunes 查" : "Discord 沒有回應，請確認已登入",
                prefs.getBoolean(Settings.DISCORD, true), new Sheet.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                prefs.edit().putBoolean(Settings.DISCORD, on).apply();
                if (svc != null) svc.pushDiscord();
            }
        });
        if (DiscordPresence.available()) s.item(R.drawable.ic_album, "Discord 用檔案裡的封面", CoverChannel.status(this), new Runnable() {
            @Override
            public void run() {
                if (CoverChannel.link(MainActivity.this) == null) coverChannelDialog();
                else coverChannelSettings();
            }
        });
        s.show();
    }

    private static String offsetText(LyricsController lc) {
        return lc.songOffset() == 0 ? "準時" : LyricsController.formatOffset(lc.songOffset());
    }

    private Sheet.OnToggle bool(final String key, final boolean reload) {
        return new Sheet.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                prefs.edit().putBoolean(key, on).apply();
                if (reload && svc != null) svc.lyrics().settingsChanged();
                else onLyricsChanged();
            }
        };
    }

    private void lyricsSettings() {
        Sheet s = new Sheet(this).title("歌詞設定", null, null);
        s.toggle(0, "顯示翻譯", null, prefs.getBoolean(Settings.SHOW_TRANS, true), bool(Settings.SHOW_TRANS, false));
        s.toggle(0, "顯示羅馬音", null, prefs.getBoolean(Settings.SHOW_ROMA, true), bool(Settings.SHOW_ROMA, false));
        s.toggle(0, "逐字填色", null, prefs.getBoolean(Settings.WORD_SYNC, true), bool(Settings.WORD_SYNC, true));
        s.toggle(0, "外語歌自動翻譯", "用 Google 翻譯", !"off".equals(prefs.getString(Settings.MT_MODE, "google")), new Sheet.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                prefs.edit().putString(Settings.MT_MODE, on ? "google" : "off").apply();
                if (svc != null) svc.lyrics().settingsChanged();
            }
        });
        s.toggle(0, "簡體轉繁體", null, prefs.getBoolean(Settings.S2T, true), bool(Settings.S2T, true));
        s.toggle(0, "優先用檔案內的歌詞", null, prefs.getBoolean(Settings.LOCAL_FIRST, true), bool(Settings.LOCAL_FIRST, true));
        s.divider();
        s.item(0, "優先的歌詞來源", sourceFirst(), new Runnable() {
            @Override
            public void run() {
                chooseSource();
            }
        });
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager())
            s.item(0, "讀取同資料夾的 .lrc 檔", "需要「所有檔案存取權」", new Runnable() {
                @Override
                public void run() {
                    askAllFiles();
                }
            });
        s.show();
    }

    private static final String[] SOURCES = {"netease", "qq", "kugou", "lrclib"};

    private String sourceFirst() {
        return LyricsController.sourceName(prefs.getString(Settings.SOURCE_FIRST, "netease"));
    }

    private void chooseSource() {
        String cur = prefs.getString(Settings.SOURCE_FIRST, "netease");
        Sheet s = new Sheet(this).title("先找哪個來源", "找不到會換下一個", null);
        for (final String id : SOURCES) {
            s.choice(LyricsController.sourceName(id), id.equals(cur), new Runnable() {
                @Override
                public void run() {
                    prefs.edit().putString(Settings.SOURCE_FIRST, id).apply();
                }
            });
        }
        s.show();
    }

    private void askAllFiles() {
        Dialogs.tint(new AlertDialog.Builder(this)
                .setTitle("讀取 .lrc 歌詞檔")
                .setMessage("Android 只讓 App 讀音樂檔本身。要讀和歌曲放在一起的 .lrc 檔，需要在系統設定開啟「所有檔案存取權」。不開也可以，會用檔案內嵌的歌詞或上網找。")
                .setPositiveButton("前往設定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            openAppSettings();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show());
    }

    /** With a channel set up: how its pictures are given to Discord, and the way to its link. */
    private void coverChannelSettings() {
        final boolean cur = prefs.getBoolean(Settings.DISCORD_COVER_LINK, false);
        Sheet s = new Sheet(this).title("Discord 用檔案裡的封面", CoverChannel.status(this), null);
        s.section("給 Discord 的封面網址。狀態上的封面是空白時，換另一種試試");
        for (final boolean asLink : new boolean[]{false, true}) {
            s.choice(asLink ? "https://media.discordapp.net/…" : "mp:attachments/…（預設）", asLink == cur, new Runnable() {
                @Override
                public void run() {
                    if (asLink == cur) return;
                    prefs.edit().putBoolean(Settings.DISCORD_COVER_LINK, asLink).apply();
                    DiscordPresence.coversChanged();
                    toast("已更改，正在播的歌會馬上更新");
                }
            });
        }
        s.divider();
        s.item(0, "更換或移除連結", new Runnable() {
            @Override
            public void run() {
                coverChannelDialog();
            }
        });
        s.show();
    }

    /** Sets, changes or removes the link to the user's own channel. The link itself is never shown again. */
    private void coverChannelDialog() {
        final boolean has = CoverChannel.link(this) != null;
        final EditText et = new EditText(this);
        et.setHint(has ? "貼上新的連結來更換" : "https://discord.com/api/webhooks/…");
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        et.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        et.setSaveEnabled(false);
        Dialogs.tint(et);
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(et);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Discord 用檔案裡的封面")
                .setMessage("在自己 Discord 伺服器的私人頻道建立 webhook（頻道設定 → 整合），把連結貼在這裡。播歌時，檔案裡的封面會上傳到那個頻道，"
                        + "再顯示在你的 Discord 狀態上。\n\n連結不要給別人：有連結的人都能在那個頻道發文。它只存在這支手機的 App 裡，不會跟著備份。")
                .setView(f)
                .setPositiveButton("儲存", null)
                .setNegativeButton("取消", null);
        if (has) b.setNeutralButton("移除", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int w) {
                CoverChannel.setLink(MainActivity.this, null);
                DiscordPresence.coversChanged();
                toast("已移除連結，不會再上傳封面");
            }
        });
        final AlertDialog d = Dialogs.tint(b.show());
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {     // stays open if it is wrong
            @Override
            public void onClick(View v) {
                String link = CoverUpload.link(et.getText().toString());
                if (link == null) {
                    et.setError("這不是 Discord 的 webhook 連結");
                    return;
                }
                if (!link.equals(CoverChannel.link(MainActivity.this))) CoverChannel.setLink(MainActivity.this, link);
                DiscordPresence.coversChanged();
                d.dismiss();
                toast("已儲存，下次更新狀態時會上傳封面");
            }
        });
    }

    void showSearchDialog() {
        if (svc == null || svc.lyrics().track() == null) {
            toast("先播放一首歌");
            return;
        }
        TrackInfo t = svc.lyrics().track();
        final EditText et = new EditText(this);
        et.setText(t.artist.isEmpty() ? t.title : t.title + " " + t.artist);
        et.setSelectAllOnFocus(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        Dialogs.tint(et);
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(et);
        Dialogs.tint(new AlertDialog.Builder(this)
                .setTitle("搜尋歌詞")
                .setView(f)
                .setPositiveButton("搜尋", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        runSearch(et.getText().toString().trim());
                    }
                })
                .setNegativeButton("取消", null)
                .show());
    }

    private void runSearch(String q) {
        if (q.isEmpty() || svc == null) return;
        final AlertDialog progress = new AlertDialog.Builder(this).setMessage("搜尋中…").setCancelable(true).show();
        svc.lyrics().search(q, new LyricsRepository.ListCallback() {
            @Override
            public void onResult(final List<Candidate> list, String error) {
                if (isFinishing() || isDestroyed()) return;
                progress.dismiss();
                if (list.isEmpty()) {
                    toast(error != null ? error : "沒有找到結果，換個關鍵字試試");
                    return;
                }
                int n = Math.min(list.size(), 20);
                Sheet s = new Sheet(MainActivity.this).title("選擇正確的歌曲", null, null);
                for (int i = 0; i < n; i++) {
                    final Candidate c = list.get(i);
                    StringBuilder sb = new StringBuilder();
                    if (!c.album.isEmpty()) sb.append(c.album).append(" · ");
                    sb.append(TextNorm.formatDuration(c.durationMs)).append(" · ").append(LyricsController.sourceName(c.source));
                    if (c.durationMatch) sb.append(" · 長度相符");
                    if (c.instrumental) sb.append(" · 純音樂");
                    else if (c.synced == null && c.plain != null) sb.append(" · 沒有時間軸");
                    s.item(0, c.artist.isEmpty() ? c.title : c.title + " — " + c.artist, sb.toString(), new Runnable() {
                        @Override
                        public void run() {
                            if (svc != null) svc.lyrics().select(c);
                        }
                    });
                }
                s.show();
            }
        });
    }
}
