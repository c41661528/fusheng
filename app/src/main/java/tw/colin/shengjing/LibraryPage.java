package tw.colin.shengjing;

import android.content.Context;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import tw.colin.shengjing.ui.BarsView;
import tw.colin.shengjing.ui.FastThumb;
import tw.colin.shengjing.ui.Segmented;
import tw.colin.shengjing.ui.Sheet;
import tw.colin.shengjing.ui.Ui;

/** 音樂庫: albums as covers, folders, all songs, search; an album or folder opens in place with its own header. */
final class LibraryPage extends LinearLayout {
    static final int MODE_ALBUM = 0, MODE_FOLDER = 1, MODE_ALL = 2;
    private static final int T_SONG = 0, T_FOLDER = 1, T_GRID = 2, T_HEAD = 3, T_SONGS_HEAD = 4;
    private static final int PAD = 20;

    private final MainActivity host;
    private final LinearLayout homeBar, groupBar;
    private final TextView count, groupBarTitle;
    private final EditText search;
    private final FrameLayout searchBox;
    private final LinearLayout tools;          // search and chips: stacked, or side by side on a short wide screen
    private final ImageButton clear;
    private final Segmented modes;
    private final ListView list;
    private final Rows adapter = new Rows();
    private final LinearLayout empty;
    private final TextView emptyText, grant;

    /** What the list shows: Song, Library.Group (folder row), Library.Group[] (a row of covers), or a HEAD_* mark. */
    private final List<Object> items = new ArrayList<Object>();
    private static final Object HEAD_GROUP = new Object(), HEAD_SONGS = new Object();
    private List<Song> shown = Collections.emptyList();
    private String query = "";
    private List<Library.Group> groups = new ArrayList<Library.Group>();
    private List<Song> library;
    private List<Library.Group> albums, folders;
    private int groupedMode = -1;
    private Library.Group openGroup;
    private String reopenKey;
    private int columns = 3;
    private int savedPos = -1, savedTop;

    LibraryPage(MainActivity host) {
        super(host);
        this.host = host;
        setOrientation(VERTICAL);
        setFocusableInTouchMode(true);          // so the search box doesn't grab focus by itself

        homeBar = Ui.row(host);
        homeBar.setPadding(dp(PAD), dp(10), dp(8), dp(4));
        homeBar.addView(Ui.bold(host, "音樂庫", 26, Ui.TEXT));
        count = Ui.text(host, "", 13, Ui.TEXT2);
        count.setSingleLine(true);
        count.setEllipsize(TextUtils.TruncateAt.END);
        homeBar.addView(count, Ui.margins(Ui.lp(0, -2, 1), dp(12), dp(6), 0, 0));
        homeBar.addView(more(), Ui.lp(dp(44), dp(44)));
        addView(homeBar);

        groupBar = Ui.row(host);
        groupBar.setPadding(dp(8), dp(10), dp(8), dp(4));
        ImageButton back = Ui.iconButton(host, R.drawable.ic_back, "返回", Ui.TEXT);
        back.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                closeGroup();
            }
        });
        groupBar.addView(back, Ui.lp(dp(44), dp(44)));
        groupBarTitle = Ui.bold(host, "", 17, Ui.TEXT);
        groupBarTitle.setSingleLine(true);
        groupBarTitle.setEllipsize(TextUtils.TruncateAt.END);
        groupBar.addView(groupBarTitle, Ui.margins(Ui.lp(0, -2, 1), dp(4), 0, dp(4), 0));
        groupBar.addView(more(), Ui.lp(dp(44), dp(44)));
        groupBar.setVisibility(GONE);
        addView(groupBar);

        searchBox = new FrameLayout(host);
        searchBox.setBackground(Ui.round(Ui.CARD, dp(22)));
        search = new EditText(host);
        search.setHint("搜尋歌名、歌手、專輯");
        search.setHintTextColor(0xFF8A859C);
        search.setTextColor(Ui.TEXT);
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setBackground(null);
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setPadding(dp(44), 0, dp(16), 0);
        search.setMinHeight(dp(44));
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        Dialogs.tint(search);
        searchBox.addView(search, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.START | Gravity.CENTER_VERTICAL);
        ip.leftMargin = dp(15);
        searchBox.addView(Ui.icon(host, R.drawable.ic_search, Ui.TEXT2), ip);
        clear = Ui.iconButton(host, R.drawable.ic_close, "清除搜尋", Ui.TEXT2);
        clear.setVisibility(GONE);
        clear.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                search.setText("");
            }
        });
        searchBox.addView(clear, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END | Gravity.CENTER_VERTICAL));
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                refresh();
                list.setSelection(0);
            }
        });
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                hideKeyboard();
                return true;
            }
        });
        tools = new LinearLayout(host);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(dp(PAD), dp(4), dp(PAD), dp(6));
        tools.addView(searchBox);

        modes = new Segmented(host, Segmented.CHIPS, "專輯", "資料夾", "全部歌曲");
        modes.select(Math.max(0, Math.min(2, host.prefs.getInt(Settings.LIB_MODE, MODE_ALBUM))), false);
        modes.setOnSelect(new Segmented.OnSelect() {
            @Override
            public void onSelect(int i) {
                host.prefs.edit().putInt(Settings.LIB_MODE, i).apply();
                openGroup = null;
                savedPos = -1;
                refresh();
                list.setSelection(0);
                appear();
            }
        });
        tools.addView(modes);
        arrange(false);
        addView(tools, Ui.lp(-1, -2));

        FrameLayout stage = new FrameLayout(host);
        list = new ListView(host);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setClipToPadding(false);
        list.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        list.setAdapter(adapter);
        stage.addView(list, new FrameLayout.LayoutParams(-1, -1));
        FastThumb thumb = new FastThumb(host, list, new FastThumb.Labels() {
            @Override
            public String labelAt(int pos) {
                return letter(pos);
            }
        });
        stage.addView(thumb, new FrameLayout.LayoutParams(dp(130), -1, Gravity.END));
        list.setOnTouchListener(new OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && search.hasFocus()) leaveSearch();
                return false;
            }
        });

        empty = new LinearLayout(host);
        empty.setOrientation(VERTICAL);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(32), 0, dp(32), dp(72));
        empty.addView(Ui.icon(host, R.drawable.ic_note, 0xFF5D5873), Ui.lp(dp(56), dp(56)));
        emptyText = Ui.text(host, "", 15, Ui.TEXT2);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setLineSpacing(0, 1.3f);
        empty.addView(emptyText, Ui.margins(Ui.lp(-2, -2), 0, dp(14), 0, 0));
        grant = Ui.button(host, "允許讀取音樂", true);
        grant.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                host.grantMusic();
            }
        });
        empty.addView(grant, Ui.margins(Ui.lp(-2, -2), 0, dp(18), 0, 0));
        stage.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        addView(stage, Ui.lp(-1, 0, 1));
    }

    private int dp(float v) {
        return Ui.dp(getContext(), v);
    }

    private void arrange(boolean sideBySide) {
        tools.setOrientation(sideBySide ? HORIZONTAL : VERTICAL);
        tools.setGravity(sideBySide ? Gravity.CENTER_VERTICAL : Gravity.START);
        searchBox.setLayoutParams(sideBySide ? Ui.lp(0, -2, 1) : Ui.lp(-1, -2));
        modes.setLayoutParams(sideBySide ? Ui.margins(Ui.lp(-2, -2), dp(12), 0, 0, 0) : Ui.margins(Ui.lp(-2, -2), 0, dp(12), 0, 0));
    }

    private ImageButton more() {
        ImageButton b = Ui.iconButton(host, R.drawable.ic_more, "更多", Ui.TEXT);
        b.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                menu();
            }
        });
        return b;
    }

    // ------------------------------------------------------------------ state

    /** Room for the mini player that floats over the bottom of the list. */
    void setBottomSpace(int px) {
        if (list.getPaddingBottom() != px + dp(12)) list.setPadding(0, dp(4), 0, px + dp(12));
        empty.setPadding(dp(32), 0, dp(32), px + dp(40));
    }

    private boolean searching() {
        return !query.isEmpty();
    }

    /** Back key: leave the search, then the open album; false when there is nothing to go back from. */
    boolean back() {
        if (searching() || search.hasFocus()) {
            search.setText("");
            leaveSearch();
            return true;
        }
        if (openGroup != null) {
            closeGroup();
            return true;
        }
        return false;
    }

    void leaveSearch() {
        hideKeyboard();
        search.clearFocus();
        requestFocus();
    }

    private void hideKeyboard() {
        InputMethodManager im = (InputMethodManager) host.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    String openKey() {
        return openGroup == null ? null : openGroup.key;
    }

    void reopen(String key) {
        reopenKey = key;
    }

    void closeGroup() {
        if (openGroup == null) return;
        openGroup = null;
        refresh();
        if (savedPos >= 0) list.setSelectionFromTop(savedPos, savedTop);
        appear();
    }

    private void open(Library.Group g) {
        savedPos = list.getFirstVisiblePosition();
        View first = list.getChildAt(0);
        savedTop = first == null ? 0 : first.getTop() - list.getPaddingTop();
        openGroup = g;
        refresh();
        list.setSelection(0);
        appear();
    }

    /** Small fade so a change of list reads as a step, not a jump. */
    private void appear() {
        if (!isShown()) return;
        list.animate().cancel();
        list.setAlpha(0f);
        list.setTranslationY(dp(10));
        list.animate().alpha(1f).translationY(0).setDuration(190);
    }

    /** Switch to the album / folder view with the group holding song open. */
    void showGroupOf(Song song, int mode) {
        search.setText("");
        leaveSearch();
        host.prefs.edit().putInt(Settings.LIB_MODE, mode).apply();
        modes.select(mode, false);
        openGroup = null;
        savedPos = -1;
        refresh();
        for (Library.Group g : groups) {
            if (g.contains(song)) {
                openGroup = g;
                break;
            }
        }
        refresh();
        int i = items.indexOf(song);
        list.setSelection(i <= 3 ? 0 : i - 2);
        host.showPage(0);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        final int n = Math.max(2, Math.round((w - dp(2 * PAD - GAP)) / (float) dp(128)));
        final boolean wide = w > dp(560);
        if (n == columns && wide == (tools.getOrientation() == HORIZONTAL)) return;
        post(new Runnable() {
            @Override
            public void run() {
                columns = n;
                arrange(wide);
                refresh();
            }
        });
    }

    void refresh() {
        PlayerService svc = host.svc;
        items.clear();
        boolean canRead = Library.canRead(host);
        List<Song> all = svc == null ? Collections.<Song>emptyList() : svc.library();
        // PlayerService replaces its list on both scan and sort. Reuse the sorted groups
        // across mode changes only while they belong to the same snapshot.
        boolean sameLibrary = library == all;
        if (!sameLibrary) {
            library = all;
            albums = folders = null;
            groups = Collections.emptyList();
            groupedMode = -1;
        }
        String q = search.getText().toString().trim();
        int mode = modes.selected();
        String previous = query;
        query = q.toLowerCase(Locale.ROOT);
        boolean searching = !query.isEmpty();
        if (searching) {
            // Narrowing a query can only remove hits. Use the folded strings for this
            // check too, since some Unicode lower-case mappings depend on context.
            if (!sameLibrary || !query.equals(previous)) {
                List<Song> candidates = sameLibrary && !previous.isEmpty() && query.contains(previous) ? shown : all;
                shown = new ArrayList<Song>();
                for (Song s : candidates) if (s.matchesLower(query)) shown.add(s);
            }
            items.addAll(shown);
        } else if (mode == MODE_ALL) {
            shown = all;
            if (!shown.isEmpty()) items.add(HEAD_SONGS);
            items.addAll(shown);
        } else {
            shown = Collections.emptyList();
            if (groupedMode != mode) {
                String again = openGroup != null ? openGroup.key : reopenKey;
                if (mode == MODE_FOLDER) {
                    if (folders == null) folders = Library.byFolder(all);
                    groups = folders;
                } else {
                    if (albums == null) albums = Library.byAlbum(all);
                    groups = albums;
                }
                groupedMode = mode;
                openGroup = null;                 // rescanned, or back after a colour change: find the same group again
                if (again != null) for (Library.Group g : groups) if (g.key.equals(again)) openGroup = g;
                if (!all.isEmpty()) reopenKey = null;
            }
            if (openGroup != null) {
                shown = openGroup.songs;
                items.add(HEAD_GROUP);
                items.addAll(shown);
            } else if (mode == MODE_FOLDER) {
                items.addAll(groups);
            } else {
                for (int i = 0; i < groups.size(); i += columns)
                    items.add(groups.subList(i, Math.min(groups.size(), i + columns)).toArray(new Library.Group[0]));
            }
        }
        boolean inGroup = inGroup();
        homeBar.setVisibility(inGroup ? GONE : VISIBLE);
        tools.setVisibility(inGroup ? GONE : VISIBLE);
        groupBar.setVisibility(inGroup ? VISIBLE : GONE);
        modes.setVisibility(inGroup || searching ? GONE : VISIBLE);
        clear.setVisibility(searching ? VISIBLE : GONE);
        search.setPadding(dp(44), 0, dp(searching ? 44 : 16), 0);
        if (inGroup) groupBarTitle.setText(mode == MODE_FOLDER ? "資料夾" : "專輯");
        adapter.notifyDataSetChanged();

        if (all.isEmpty()) count.setText("");
        else if (searching) count.setText("找到 " + shown.size() + " 首");
        else if (mode == MODE_ALBUM) count.setText(groups.size() + " 張專輯 · " + all.size() + " 首");
        else if (mode == MODE_FOLDER) count.setText(groups.size() + " 個資料夾 · " + all.size() + " 首");
        else count.setText(all.size() + " 首");

        String msg = null;
        if (!canRead) msg = "要先允許讀取音樂，\n才能列出手機裡的歌";
        else if (svc == null || !svc.libraryLoaded()) msg = "正在掃描音樂…";
        else if (items.isEmpty()) msg = all.isEmpty() ? "手機裡沒有找到音樂檔" : "沒有符合「" + q + "」的歌曲";
        grant.setVisibility(canRead ? GONE : VISIBLE);
        empty.setVisibility(msg == null ? GONE : VISIBLE);
        if (msg != null) emptyText.setText(msg);
    }

    private boolean inGroup() {
        return !searching() && modes.selected() != MODE_ALL && openGroup != null;
    }

    /** The current song or play state changed: only the marks in the rows need an update. */
    void refreshMarks() {
        // Rebinding the adapter would recreate the header and remeasure every visible
        // row even for pause/resume. Off-screen rows get current state in getView().
        Song cur = host.svc == null ? null : host.svc.current();
        boolean playing = host.svc != null && host.svc.wantsPlaying();
        for (int i = 0; i < list.getChildCount(); i++) {
            Object tag = list.getChildAt(i).getTag();
            if (tag instanceof SongRow) mark((SongRow) tag, cur, playing);
            else if (tag instanceof Cell) mark((Cell) tag, cur, playing);
            else if (tag instanceof Cell[]) {
                for (Cell c : (Cell[]) tag) if (c.group != null) mark(c, cur, playing);
            }
        }
    }

    private String letter(int pos) {
        if (pos < 0 || pos >= items.size()) return "";
        Object o = items.get(pos);
        String s = "";
        if (o instanceof Library.Group[]) s = ((Library.Group[]) o)[0].title;
        else if (o instanceof Library.Group) s = ((Library.Group) o).title;
        else if (o instanceof Song && !inGroup()) {
            int sort = host.prefs.getInt(Settings.SORT, Library.SORT_TITLE);
            Song x = (Song) o;
            if (sort == Library.SORT_FILE) return NaturalOrder.mark(x.fileName);
            if (sort == Library.SORT_ALBUM) return NaturalOrder.mark(x.album);
            s = sort == Library.SORT_ARTIST ? x.artist : sort == Library.SORT_TITLE ? x.title : "";
        }
        if (o instanceof Library.Group[]) return NaturalOrder.mark(s);
        s = s.trim();
        return s.isEmpty() ? "" : new String(Character.toChars(s.codePointAt(0))).toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ menus

    private void menu() {
        final PlayerService svc = host.svc;
        if (svc == null) return;
        leaveSearch();
        final boolean in = inGroup();
        boolean folder = modes.selected() == MODE_FOLDER;
        Sheet s = new Sheet(host);
        s.item(R.drawable.ic_shuffle, in ? "隨機播放這" + (folder ? "個資料夾" : "張專輯") : "隨機播放全部", new Runnable() {
            @Override
            public void run() {
                shuffle(in || searching() && !shown.isEmpty() ? shown : svc.library());
            }
        });
        s.item(R.drawable.ic_sort, "全部歌曲的排序", sortName(), new Runnable() {
            @Override
            public void run() {
                sortMenu();
            }
        });
        s.item(R.drawable.ic_refresh, "重新掃描音樂", new Runnable() {
            @Override
            public void run() {
                host.art.forget();
                svc.loadLibrary(true);
                host.toast("重新掃描中…");
            }
        });
        s.item(R.drawable.ic_palette, "顏色設定", new Runnable() {
            @Override
            public void run() {
                ColorSettingsDialog.show(host);
            }
        });
        s.note(host.appLabel());
        s.show();
    }

    private static final int[] SORTS = {Library.SORT_TITLE, Library.SORT_ARTIST, Library.SORT_ALBUM, Library.SORT_FILE, Library.SORT_ADDED};
    private static final String[] SORT_NAMES = {"依歌名", "依歌手", "依專輯順序", "依檔案名稱", "依加入時間"};

    private String sortName() {
        int cur = host.prefs.getInt(Settings.SORT, Library.SORT_TITLE);
        for (int i = 0; i < SORTS.length; i++) if (SORTS[i] == cur) return SORT_NAMES[i];
        return SORT_NAMES[0];
    }

    private void sortMenu() {
        int cur = host.prefs.getInt(Settings.SORT, Library.SORT_TITLE);
        Sheet s = new Sheet(host).title("全部歌曲的排序", null, null);
        for (int i = 0; i < SORTS.length; i++) {
            final int mode = SORTS[i];
            s.choice(SORT_NAMES[i], mode == cur, new Runnable() {
                @Override
                public void run() {
                    if (host.svc != null) host.svc.setSort(mode);
                    list.setSelection(0);
                }
            });
        }
        s.show();
    }

    private ImageView thumb(Song s) {
        ImageView iv = new ImageView(host);
        Ui.roundCorners(iv, dp(8));
        host.art.bind(iv, s, ArtLoader.SMALL);
        return iv;
    }

    private void songMenu(final Song song) {
        leaveSearch();
        Sheet s = new Sheet(host).title(song.title, song.artist.isEmpty() ? song.fileName : song.artist, thumb(song));
        s.item(R.drawable.ic_play, "播放這首", new Runnable() {
            @Override
            public void run() {
                playShown(song);
            }
        });
        s.item(R.drawable.ic_info, "歌曲資訊", new Runnable() {
            @Override
            public void run() {
                TrackInfoDialog.show(host, song);
            }
        });
        if (!song.album.isEmpty()) s.item(R.drawable.ic_album, "前往專輯", song.album, new Runnable() {
            @Override
            public void run() {
                showGroupOf(song, MODE_ALBUM);
            }
        });
        s.item(R.drawable.ic_folder, "前往資料夾", song.folder, new Runnable() {
            @Override
            public void run() {
                showGroupOf(song, MODE_FOLDER);
            }
        });
        s.show();
    }

    private void groupMenu(final Library.Group g) {
        Sheet s = new Sheet(host).title(g.title, g.subtitle, thumb(g.songs.get(0)));
        s.item(R.drawable.ic_play, "播放全部", new Runnable() {
            @Override
            public void run() {
                playAll(g);
            }
        });
        s.item(R.drawable.ic_shuffle, "隨機播放", new Runnable() {
            @Override
            public void run() {
                shuffle(g.songs);
            }
        });
        s.show();
    }

    private void playShown(Song s) {
        if (host.svc == null) return;
        leaveSearch();
        host.svc.playList(shown, Math.max(0, shown.indexOf(s)));
        host.showPage(1);
    }

    private void playAll(Library.Group g) {
        if (host.svc == null) return;
        host.svc.setShuffle(false);
        host.svc.playList(g.songs, 0);
        host.showPage(1);
    }

    private void shuffle(List<Song> l) {
        if (host.svc == null || l.isEmpty()) return;
        host.svc.shuffleAll(l);
        host.showPage(1);
    }

    // ------------------------------------------------------------------ rows

    private static final int GAP = 14;

    private static final class SongRow {
        FrameLayout lead;
        ImageView art;
        View dim;
        BarsView bars;
        TextView number, title, sub;
        Song song;
        boolean numbered;
    }

    private static final class Cell {
        LinearLayout view;
        ImageView art;
        View dim;
        BarsView bars;
        TextView title, sub;
        Library.Group group;
    }

    private final class Rows extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int i) {
            return items.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public int getViewTypeCount() {
            return 5;
        }

        @Override
        public int getItemViewType(int i) {
            Object o = items.get(i);
            if (o instanceof Song) return T_SONG;
            if (o instanceof Library.Group) return T_FOLDER;
            if (o == HEAD_GROUP) return T_HEAD;
            if (o == HEAD_SONGS) return T_SONGS_HEAD;
            return T_GRID;
        }

        @Override
        public boolean isEnabled(int i) {
            return false;       // rows handle their own taps
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            Object o = items.get(i);
            Song cur = host.svc == null ? null : host.svc.current();
            boolean playing = host.svc != null && host.svc.wantsPlaying();
            View r;
            switch (getItemViewType(i)) {
                case T_SONG: r = songRow((Song) o, v, cur, playing); break;
                case T_FOLDER: r = folderRow((Library.Group) o, v, cur, playing); break;
                case T_GRID: r = gridRow((Library.Group[]) o, v, cur, playing); break;
                case T_HEAD: r = groupHead(v); break;
                default: r = songsHead(v); break;
            }
            if (r.getLayoutParams() == null) r.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            return r;
        }
    }

    private FrameLayout artBox(ImageView art, View dim, BarsView bars, float radius) {
        FrameLayout f = new FrameLayout(host);
        Ui.roundCorners(f, dp(radius));
        f.addView(art, new FrameLayout.LayoutParams(-1, -1));
        dim.setBackgroundColor(0xB0100E16);
        f.addView(dim, new FrameLayout.LayoutParams(-1, -1));
        f.addView(bars, new FrameLayout.LayoutParams(-1, -1));
        return f;
    }

    private View songRow(Song s, View v, Song cur, boolean playing) {
        final SongRow h;
        if (v == null) {
            h = new SongRow();
            LinearLayout row = Ui.row(host);
            row.setMinimumHeight(dp(64));
            row.setPadding(dp(PAD), dp(8), dp(4), dp(8));
            row.setBackground(Ui.rowRipple());
            h.art = new ImageView(host);
            h.dim = new View(host);
            h.bars = new BarsView(host);
            h.lead = artBox(h.art, h.dim, h.bars, 8);
            h.number = Ui.text(host, "", 14, Ui.TEXT2);
            h.number.setGravity(Gravity.CENTER);
            h.lead.addView(h.number, new FrameLayout.LayoutParams(-1, -1));
            row.addView(h.lead, Ui.lp(dp(48), dp(48)));
            LinearLayout texts = new LinearLayout(host);
            texts.setOrientation(VERTICAL);
            h.title = Ui.text(host, "", 15.5f, Ui.TEXT);
            h.title.setSingleLine(true);
            h.title.setEllipsize(TextUtils.TruncateAt.END);
            h.sub = Ui.text(host, "", 13, Ui.TEXT2);
            h.sub.setSingleLine(true);
            h.sub.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(h.title);
            texts.addView(h.sub, Ui.margins(Ui.lp(-2, -2), 0, dp(5), 0, 0));
            row.addView(texts, Ui.margins(Ui.lp(0, -2, 1), dp(14), 0, dp(4), 0));
            ImageButton m = Ui.iconButton(host, R.drawable.ic_more, "這首歌的選項", Ui.TEXT3);
            m.setFocusable(false);
            row.addView(m, Ui.lp(dp(44), dp(48)));
            m.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View x) {
                    songMenu(h.song);
                }
            });
            row.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View x) {
                    playShown(h.song);
                }
            });
            row.setOnLongClickListener(new OnLongClickListener() {
                @Override
                public boolean onLongClick(View x) {
                    songMenu(h.song);
                    return true;
                }
            });
            row.setTag(h);
            v = row;
        } else {
            h = (SongRow) v.getTag();
        }
        h.song = s;
        boolean numbered = inGroup() && modes.selected() == MODE_ALBUM && !openGroup.key.equals("none:");
        h.numbered = numbered;
        ViewGroup.LayoutParams lp = h.lead.getLayoutParams();
        int lw = dp(numbered ? 30 : 48);
        if (lp.width != lw) {
            lp.width = lw;
            h.lead.setLayoutParams(lp);
        }
        h.art.setVisibility(numbered ? GONE : VISIBLE);
        if (!numbered) host.art.bind(h.art, s, ArtLoader.SMALL);
        if (numbered) Ui.setText(h.number, s.track % 1000 > 0 ? String.valueOf(s.track % 1000) : "–");
        Ui.setText(h.title, s.title);
        mark(h, cur, playing);
        String time = s.durationMs > 0 ? Ui.time(s.durationMs) : "";
        String sub = s.artist.isEmpty() ? time : time.isEmpty() ? s.artist : s.artist + " · " + time;
        if (!searching() && modes.selected() == MODE_ALL) {           // show what the list is sorted by
            int sort = host.prefs.getInt(Settings.SORT, Library.SORT_TITLE);
            if (sort == Library.SORT_FILE && !s.fileName.isEmpty()) sub = s.fileName;
            else if (sort == Library.SORT_ALBUM && !s.album.isEmpty()) sub = s.artist.isEmpty() ? s.album : s.album + " · " + s.artist;
        }
        Ui.setText(h.sub, sub);
        return v;
    }

    private void mark(SongRow h, Song cur, boolean playing) {
        boolean on = cur != null && cur.id == h.song.id;
        h.number.setVisibility(h.numbered && !on ? VISIBLE : GONE);
        h.dim.setVisibility(on && !h.numbered ? VISIBLE : GONE);
        h.bars.setVisibility(on ? VISIBLE : GONE);
        h.bars.setMoving(on && playing);
        int color = on ? Ui.ACCENT_TEXT : Ui.TEXT;
        if (h.title.getCurrentTextColor() != color) h.title.setTextColor(color);
    }

    private View folderRow(Library.Group g, View v, Song cur, boolean playing) {
        final Cell h;
        if (v == null) {
            h = new Cell();
            LinearLayout row = Ui.row(host);
            row.setMinimumHeight(dp(68));
            row.setPadding(dp(PAD), dp(8), dp(16), dp(8));
            row.setBackground(Ui.rowRipple());
            h.art = new ImageView(host);
            h.dim = new View(host);
            h.bars = new BarsView(host);
            row.addView(artBox(h.art, h.dim, h.bars, 8), Ui.lp(dp(52), dp(52)));
            LinearLayout texts = new LinearLayout(host);
            texts.setOrientation(VERTICAL);
            h.title = Ui.text(host, "", 15.5f, Ui.TEXT);
            h.title.setMaxLines(2);
            h.title.setEllipsize(TextUtils.TruncateAt.END);
            h.sub = Ui.text(host, "", 13, Ui.TEXT2);
            h.sub.setSingleLine(true);
            h.sub.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            texts.addView(h.title);
            texts.addView(h.sub, Ui.margins(Ui.lp(-2, -2), 0, dp(5), 0, 0));
            row.addView(texts, Ui.margins(Ui.lp(0, -2, 1), dp(14), 0, dp(8), 0));
            row.addView(Ui.icon(host, R.drawable.ic_chevron, Ui.TEXT3), Ui.lp(dp(20), dp(20)));
            h.view = row;
            groupClicks(h);
            row.setTag(h);
            v = row;
        } else {
            h = (Cell) v.getTag();
        }
        fill(h, g, cur, playing, ArtLoader.SMALL);
        return v;
    }

    private void groupClicks(final Cell h) {
        h.view.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View x) {
                if (h.group != null) open(h.group);
            }
        });
        h.view.setOnLongClickListener(new OnLongClickListener() {
            @Override
            public boolean onLongClick(View x) {
                if (h.group != null) groupMenu(h.group);
                return true;
            }
        });
    }

    private void fill(Cell h, Library.Group g, Song cur, boolean playing, int size) {
        h.group = g;
        Ui.setText(h.title, g.title);
        Ui.setText(h.sub, g.subtitle);
        host.art.bind(h.art, g.songs.get(0), size);
        mark(h, cur, playing);
    }

    private void mark(Cell h, Song cur, boolean playing) {
        boolean on = h.group.contains(cur);
        h.dim.setVisibility(on ? VISIBLE : GONE);
        h.bars.setVisibility(on ? VISIBLE : GONE);
        h.bars.setMoving(on && playing);
        int color = on ? Ui.ACCENT_TEXT : Ui.TEXT;
        if (h.title.getCurrentTextColor() != color) h.title.setTextColor(color);
    }

    private View gridRow(Library.Group[] gs, View v, Song cur, boolean playing) {
        LinearLayout row = (LinearLayout) v;
        if (row == null || row.getChildCount() != columns) {
            row = new LinearLayout(host);
            row.setPadding(dp(PAD - GAP / 2f), dp(6), dp(PAD - GAP / 2f), dp(8));
            Cell[] cells = new Cell[columns];
            for (int i = 0; i < columns; i++) {
                final Cell h = new Cell();
                h.view = new LinearLayout(host);
                h.view.setOrientation(VERTICAL);
                h.view.setPadding(dp(GAP / 2f), dp(4), dp(GAP / 2f), dp(4));
                h.view.setBackground(Ui.ripple(Ui.round(0, dp(12)), dp(12)));
                h.art = new ImageView(host);
                h.dim = new View(host);
                h.bars = new BarsView(host);
                final FrameLayout box = artBox(h.art, h.dim, h.bars, 10);
                SquareBox sq = new SquareBox(host);
                sq.addView(box, new FrameLayout.LayoutParams(-1, -1));
                h.view.addView(sq, Ui.lp(-1, -2));
                h.title = Ui.text(host, "", 13.5f, Ui.TEXT);
                h.title.setSingleLine(true);
                h.title.setEllipsize(TextUtils.TruncateAt.END);
                h.sub = Ui.text(host, "", 12, Ui.TEXT2);
                h.sub.setSingleLine(true);
                h.sub.setEllipsize(TextUtils.TruncateAt.END);
                h.view.addView(h.title, Ui.margins(Ui.lp(-1, -2), 0, dp(8), 0, 0));
                h.view.addView(h.sub, Ui.margins(Ui.lp(-1, -2), 0, dp(4), 0, 0));
                groupClicks(h);
                cells[i] = h;
                row.addView(h.view, Ui.lp(0, -2, 1));
            }
            row.setTag(cells);
        }
        Cell[] cells = (Cell[]) row.getTag();
        for (int i = 0; i < cells.length; i++) {
            boolean has = i < gs.length;
            cells[i].view.setVisibility(has ? VISIBLE : INVISIBLE);
            if (has) fill(cells[i], gs[i], cur, playing, ArtLoader.LARGE);
            else cells[i].group = null;
        }
        return row;
    }

    private static final class SquareBox extends FrameLayout {
        SquareBox(Context c) {
            super(c);
        }

        @Override
        protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w), MeasureSpec.EXACTLY));
        }
    }

    /** Big cover, name, and the two ways to play it. */
    private View groupHead(View v) {
        final Library.Group g = openGroup;
        LinearLayout col = new LinearLayout(host);         // one per screen; built fresh so it always fits its group
        col.setOrientation(VERTICAL);
        col.setPadding(dp(PAD), dp(6), dp(PAD), dp(10));
        LinearLayout top = Ui.row(host);
        ImageView iv = new ImageView(host);
        Ui.roundCorners(iv, dp(12));
        host.art.bind(iv, g.songs.get(0), ArtLoader.LARGE);
        top.addView(iv, Ui.lp(dp(124), dp(124)));
        LinearLayout t = new LinearLayout(host);
        t.setOrientation(VERTICAL);
        TextView name = Ui.bold(host, g.title, 20, Ui.TEXT);
        name.setMaxLines(3);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setLineSpacing(0, 1.08f);
        t.addView(name);
        if (!g.detail.isEmpty()) {
            TextView d = Ui.text(host, g.detail, 14, Ui.TEXT2);
            d.setMaxLines(2);
            d.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            if (modes.selected() == MODE_FOLDER) d.setTextSize(13);
            t.addView(d, Ui.margins(Ui.lp(-2, -2), 0, dp(7), 0, 0));
        }
        t.addView(Ui.text(host, g.summary(), 13, Ui.TEXT2), Ui.margins(Ui.lp(-2, -2), 0, dp(7), 0, 0));
        top.addView(t, Ui.margins(Ui.lp(0, -2, 1), dp(16), 0, 0, 0));
        col.addView(top, Ui.lp(-1, -2));
        LinearLayout b = Ui.row(host);
        TextView play = Ui.button(host, "播放全部", true), mix = Ui.button(host, "隨機播放", false);
        Ui.leadIcon(play, R.drawable.ic_play, Ui.onColor(Ui.ACCENT));
        Ui.leadIcon(mix, R.drawable.ic_shuffle, Ui.TEXT);
        play.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View x) {
                playAll(g);
            }
        });
        mix.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View x) {
                shuffle(g.songs);
            }
        });
        b.addView(play, Ui.lp(-2, -2));
        b.addView(mix, Ui.margins(Ui.lp(-2, -2), dp(10), 0, 0, 0));
        col.addView(b, Ui.margins(Ui.lp(-1, -2), 0, dp(16), 0, 0));
        return col;
    }

    /** Above all songs: shuffle everything, and how they are sorted. */
    private View songsHead(View v) {
        LinearLayout r = Ui.row(host);
        r.setPadding(dp(PAD), dp(4), dp(12), dp(8));
        TextView mix = Ui.button(host, "隨機播放", false);
        Ui.leadIcon(mix, R.drawable.ic_shuffle, Ui.TEXT);
        mix.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View x) {
                if (host.svc != null) shuffle(host.svc.library());
            }
        });
        r.addView(mix, Ui.lp(-2, -2));
        r.addView(new View(host), Ui.lp(0, 1, 1));
        TextView sort = Ui.text(host, sortName(), 14, Ui.TEXT2);
        Ui.leadIcon(sort, R.drawable.ic_sort, Ui.TEXT2);
        sort.setGravity(Gravity.CENTER_VERTICAL);
        sort.setMinHeight(dp(42));
        sort.setPadding(dp(10), 0, dp(10), 0);
        sort.setBackground(Ui.ripple(Ui.round(0, dp(10)), dp(10)));
        sort.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View x) {
                sortMenu();
            }
        });
        r.addView(sort);
        return r;
    }
}
