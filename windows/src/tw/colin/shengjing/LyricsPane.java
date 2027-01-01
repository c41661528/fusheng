package tw.colin.shengjing;

import java.awt.Dimension;

import javax.swing.JComponent;
import javax.swing.JTextField;

import tw.colin.floatlyrics.core.Candidate;
import tw.colin.floatlyrics.core.Lyrics;
import tw.colin.floatlyrics.core.TextNorm;
import tw.colin.floatlyrics.core.TrackInfo;
import tw.colin.shengjing.ui.Dialogs;
import tw.colin.shengjing.ui.LyricsView;
import tw.colin.shengjing.ui.Menu;
import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.ui.Widgets;

/** The right column: the synced lyrics, where they are from, and their time offset. */
final class LyricsPane extends Widgets.Box {
    private final MainWindow host;
    private final Player player;
    private final LyricsView view;
    private final Widgets.Label title = new Widgets.Label("歌詞", 20, true, Ui.TEXT), mode = new Widgets.Label("", 12, false, Ui.ACCENT_PALE),
            source = new Widgets.Label("", 12, false, Ui.TEXT2), extra = new Widgets.Label("", 12, false, Ui.TEXT3), offset = new Widgets.Label("準時", 12.5f, false, Ui.TEXT, 0.5);
    private final Widgets.IconButton more, search, later, sooner;

    LyricsPane(MainWindow host) {
        super(null);
        this.host = host;
        player = host.player;
        view = new LyricsView(Ui.SIDE, t -> player.seekTo(Math.max(0, t - player.lyrics().songOffset())));
        more = new Widgets.IconButton("more", "歌詞選項", 20, Ui.TEXT, this::menu);
        search = new Widgets.IconButton("search", "手動搜尋歌詞", 18, Ui.TEXT, this::searchDialog);
        later = new Widgets.IconButton("minus", "歌詞延後 0.5 秒", 16, Ui.TEXT2, () -> player.lyrics().adjustOffset(-500));
        sooner = new Widgets.IconButton("plus", "歌詞提前 0.5 秒", 16, Ui.TEXT2, () -> player.lyrics().adjustOffset(500));
        for (JComponent c : new JComponent[]{title, mode, search, more, source, extra, view, later, offset, sooner}) add(c);
        refresh();
    }

    @Override
    protected void doPlace(int w, int h) {
        int x = 18;
        title.setBounds(x, 10, 46, 36);
        mode.setBounds(x + 52, 13, Math.max(0, w - 158), 34);
        search.setBounds(w - 82, 11, 34, 34);
        more.setBounds(w - 46, 11, 34, 34);
        source.setBounds(x, 48, w - 2 * x, 18);
        extra.setBounds(x, 67, w - 2 * x, 18);
        view.setBounds(0, 90, w, Math.max(0, h - 90 - 44));
        int cx = w / 2;
        later.setBounds(cx - 88, h - 39, 32, 32);
        offset.setBounds(cx - 54, h - 39, 108, 32);
        sooner.setBounds(cx + 56, h - 39, 32, 32);
    }

    void tick(long pos) {
        view.setTime(player.lyrics().lyricTime(pos));
    }

    void refresh() {
        LyricsController lc = player.lyrics();
        Prefs p = Settings.get();
        Lyrics l = lc.status() == LyricsController.ST_FOUND ? lc.lyrics() : null;
        view.setLyrics(l, p.get(Settings.SHOW_TRANS, true), p.get(Settings.SHOW_ROMA, true), p.get(Settings.WORD_SYNC, true));
        String msg;
        switch (lc.status()) {
            case LyricsController.ST_LOADING: msg = "正在找歌詞…"; break;
            case LyricsController.ST_INSTRUMENTAL: msg = "純音樂"; break;
            case LyricsController.ST_NOT_FOUND: msg = "找不到歌詞"; break;
            case LyricsController.ST_ERROR: msg = "歌詞連線失敗，稍後會再試"; break;
            default: msg = "";
        }
        view.setMessage(player.current() == null ? "播放歌曲時顯示歌詞" : msg);
        mode.set(lc.modeLabel());
        source.set(lc.status() == LyricsController.ST_FOUND || lc.status() == LyricsController.ST_LOADING ? lc.sourceLine() : "");
        extra.set(lc.extraLine());
        offset.set(lc.songOffset() == 0 ? "歌詞時間：準時" : LyricsController.formatOffset(lc.songOffset()));
        boolean has = l != null;
        later.setVisible(has);
        offset.setVisible(has);
        sooner.setVisible(has);
    }

    // ------------------------------------------------------------------ menus

    private void menu() {
        LyricsController lc = player.lyrics();
        Menu m = new Menu(310);
        if (lc.songOffset() != 0) m.item("close", "重設歌詞時間", LyricsController.formatOffset(lc.songOffset()), () -> lc.adjustOffset(0));
        if (lc.track() != null) {
            m.item("search", "手動搜尋歌詞", lc.sourceLine().isEmpty() ? null : "目前：" + lc.sourceLine(), this::searchDialog);
            m.item("refresh", "重新自動搜尋歌詞", lc::research);
            if (lc.sourceLine().contains("本機")) m.item("globe", "這次改用網路歌詞", lc::searchOnlineInstead);
            if (lc.lyrics() != null && lc.lyrics().foreign) m.item("refresh", "重新翻譯", lc::retranslate);
            m.line();
        }
        m.title("顯示");
        toggle(m, "翻譯", null, Settings.SHOW_TRANS, false);
        toggle(m, "羅馬音", null, Settings.SHOW_ROMA, false);
        toggle(m, "逐字填色", null, Settings.WORD_SYNC, true);
        m.line().title("來源");
        toggle(m, "優先用檔案內的歌詞", "檔案內嵌，或同資料夾同名的 .lrc", Settings.LOCAL_FIRST, true);
        toggle(m, "簡體轉繁體", null, Settings.S2T, true);
        Prefs p = Settings.get();
        boolean mt = !"off".equals(p.get(Settings.MT_MODE, "google"));
        m.check("外語歌自動翻譯", "用 Google 翻譯", mt, () -> {
            p.put(Settings.MT_MODE, mt ? "off" : "google");
            lc.settingsChanged();
        });
        m.item(null, "優先的歌詞來源", LyricsController.sourceName(p.get(Settings.SOURCE_FIRST, "netease")), this::sourceMenu);
        m.below(more, true);
    }

    private void toggle(Menu m, String name, String detail, String key, boolean reload) {
        boolean on = Settings.get().get(key, true);
        m.check(name, detail, on, () -> {
            Settings.get().put(key, !on);
            if (reload) player.lyrics().settingsChanged();
            else refresh();
        });
    }

    private void sourceMenu() {
        Prefs p = Settings.get();
        Menu m = new Menu(240).title("先找哪個來源，找不到會換下一個");
        for (String id : new String[]{"netease", "qq", "kugou", "lrclib"})
            m.check(LyricsController.sourceName(id), null, id.equals(p.get(Settings.SOURCE_FIRST, "netease")), () -> p.put(Settings.SOURCE_FIRST, id));
        m.below(more, true);
    }

    void searchDialog() {
        TrackInfo t = player.lyrics().track();
        if (t == null) {
            host.toast("先播放一首歌");
            return;
        }
        JTextField f = Dialogs.field(t.artist.isEmpty() ? t.title : t.title + " " + t.artist);
        f.setPreferredSize(new Dimension(440, 38));
        f.selectAll();
        SearchResults r = new SearchResults();
        Dialogs d = new Dialogs(host, "搜尋歌詞", Dialogs.column(440, f, r.view()));
        r.onPick = c -> {
            d.close();
            player.lyrics().select(c);
        };
        Runnable go = () -> {
            String q = f.getText().trim();
            if (q.isEmpty()) return;
            r.message("搜尋中…");
            player.lyrics().search(q, (list, error) -> {
                if (list.isEmpty()) r.message(error != null ? error : "沒有找到結果，換個關鍵字試試");
                else r.show(list);
            });
        };
        f.addActionListener(e -> go.run());
        d.button("取消", false, () -> true).button("搜尋", true, () -> {
            go.run();
            return false;
        }).show();
    }

    static String describe(Candidate c) {
        StringBuilder sb = new StringBuilder();
        if (!c.album.isEmpty()) sb.append(c.album).append(" · ");
        sb.append(TextNorm.formatDuration(c.durationMs)).append(" · ").append(LyricsController.sourceName(c.source));
        if (c.durationMatch) sb.append(" · 長度相符");
        if (c.instrumental) sb.append(" · 純音樂");
        else if (c.synced == null && c.plain != null) sb.append(" · 沒有時間軸");
        return sb.toString();
    }
}
