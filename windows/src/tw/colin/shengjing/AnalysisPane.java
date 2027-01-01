package tw.colin.shengjing;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.Locale;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;

import tw.colin.shengjing.analysis.CorrTimeline;
import tw.colin.shengjing.analysis.LiveAnalyzer;
import tw.colin.shengjing.analysis.StereoMath;
import tw.colin.shengjing.analysis.WholeSongAnalyzer;
import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.ui.Charts;
import tw.colin.shengjing.ui.Dialogs;
import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.ui.Widgets;

/** The lower half of the middle column: stereo field and correlation beside sample rate, spectrum and spectrogram. */
final class AnalysisPane extends Widgets.Box implements Scrollable {
    private static final int SIDE_BY_SIDE = 600, MIN_H = 372;

    private final MainWindow host;
    private final Player player;
    private final JScrollPane scroll;
    private final Widgets.Segmented tabs = new Widgets.Segmented(true, 12.5f, "聲場", "頻譜"), phase = new Widgets.Segmented(true, 12, "即時", "整首抽樣"),
            rate = new Widgets.Segmented(true, 12, "檔案", "裝置");
    private final Charts.Goniometer gonio = new Charts.Goniometer();
    private final Charts.Meter meter = new Charts.Meter();
    private final Charts.CorrStrip strip;
    private final Charts.Spectrum spectrum = new Charts.Spectrum();
    private final Charts.Spectrogram gram = new Charts.Spectrogram();
    private final Widgets.Stat sCorr = new Widgets.Stat("左右相關度"), sSide = new Widgets.Stat("側向能量占比"), sBal = new Widgets.Stat("左右能量平衡"),
            sMean = new Widgets.Stat("平均相關度"), sMin = new Widgets.Stat("最低 / 時間"), sNeg = new Widgets.Stat("負相關占比"),
            rRate = new Widgets.Stat("原始採樣率"), rBits = new Widgets.Stat("原始位元深度"), rCh = new Widgets.Stat("聲道");
    private final Widgets.Label fieldHead = head("聲場與相位"), rateHead = head("採樣率"), specHead = head("即時頻譜"), gramHead = head("時間頻譜圖"), stripHead = head("相關度隨時間"),
            levels = small(1), specRange = small(1), gramNote = small(1), stripStart = small(0), stripNote = small(0.5), stripEnd = small(1);
    private final Widgets.Note rateNote = new Widgets.Note("", 12, Ui.TEXT2, 0);
    private final Widgets.TextButton norm, zoom, whole, jump;
    private final Widgets.IconButton help;
    private final JPanel field = new Widgets.Box(this::placeField), spec = new Widgets.Box(this::placeSpectrum);
    private final float[] stripValues = new float[CorrTimeline.CELLS];
    private long lastSlow, lastSeq = -1;

    private static Widgets.Label head(String s) {
        return new Widgets.Label(s, 14.5f, true, Ui.TEXT);
    }

    private static Widgets.Label small(double align) {
        return new Widgets.Label("", 12, false, Ui.TEXT2, align);
    }

    AnalysisPane(MainWindow host) {
        super(null);
        this.host = host;
        player = host.player;
        strip = new Charts.CorrStrip(f -> player.seekTo((long) (player.duration() * f)));
        Prefs p = Settings.get();
        norm = new Widgets.TextButton("標準化", false, () -> {
            p.put(Settings.GONIO_NORM, !p.get(Settings.GONIO_NORM, true));
            options();
        });
        zoom = new Widgets.TextButton("放大 2×", false, () -> {
            float z = p.get(Settings.GONIO_ZOOM, 2f);
            p.put(Settings.GONIO_ZOOM, z >= 4 ? 1f : z * 2);
            options();
        });
        jump = new Widgets.TextButton("跳到最低相關處", false, () -> {
            CorrTimeline tl = active();
            CorrTimeline.Summary s = tl == null ? null : tl.summary();
            if (s != null && s.minCell >= 0) player.seekTo(tl.cellStart(s.minCell));
        });
        whole = new Widgets.TextButton("整首抽樣分析", false, () -> {
            player.startWholeAnalysis();
            phase.select(1);
            slow(true);
        });
        help = new Widgets.IconButton("info", "如何讀圖", 18, Ui.TEXT2, this::howToRead);
        gramNote.set("最近約 30 秒");
        stripStart.set("0:00");
        tabs.select(p.get(Settings.ANALYSIS_TAB, 0));
        tabs.on(i -> {
            p.put(Settings.ANALYSIS_TAB, i);
            doPlace(getWidth(), getHeight());
            revalidate();
        });
        phase.on(i -> {
            if (i == 1 && player.wholeResult() == null && !player.wholeRunning()) player.startWholeAnalysis();
            lastSeq = -1;
            slow(true);
            showWhole();
        });
        rate.on(i -> showRate());
        for (JComponent c : new JComponent[]{fieldHead, phase, help, gonio, meter, sCorr, sSide, sBal, norm, zoom, levels, stripHead, strip, stripStart, stripNote, stripEnd,
                sMean, sMin, sNeg, jump, whole}) field.add(c);
        for (JComponent c : new JComponent[]{rateHead, rate, rRate, rBits, rCh, rateNote, specHead, specRange, spectrum, gramHead, gramNote, gram}) spec.add(c);
        add(tabs);
        add(field);
        add(spec);
        options();
        scroll = Widgets.scroll(this);
        slow(true);
        showWhole();
    }

    JScrollPane view() {
        return scroll;
    }

    // ------------------------------------------------------------------ layout

    private boolean beside(int w) {
        return w >= SIDE_BY_SIDE;
    }

    @Override
    protected void doPlace(int w, int h) {
        boolean two = beside(w);
        tabs.setVisible(!two);
        int x = 24, iw = w - 48, y = 4;
        if (two) {
            int gap = 26, cw = (iw - gap) / 2;
            field.setVisible(true);
            spec.setVisible(true);
            field.setBounds(x, y, cw, h - y - 14);
            spec.setBounds(x + cw + gap, y, iw - gap - cw, h - y - 14);
        } else {
            tabs.setBounds(x, y, Math.min(iw, 200), 28);
            y += 38;
            field.setVisible(tabs.selected() == 0);
            spec.setVisible(tabs.selected() == 1);
            field.setBounds(x, y, iw, h - y - 12);
            spec.setBounds(x, y, iw, h - y - 12);
        }
    }

    private void placeField(int w, int h) {
        int pw = Math.min(w / 2, phase.wide());
        fieldHead.setBounds(0, 0, w - pw - 36, 26);
        help.setBounds(w - pw - 34, -1, 28, 28);
        phase.setBounds(w - pw, 0, pw, 26);
        int fixed = 34 + 36 + 26 + 46 + 20 + 44 + 34, plot = Math.max(120, h - fixed), y = 34;
        int side = w >= 270 ? Math.min(110, w / 3) : 0;
        gonio.setBounds(0, y, w - 38 - (side > 0 ? side + 12 : 0), plot);
        meter.setBounds(gonio.getWidth() + 8, y, 30, plot);
        sCorr.setVisible(side > 0);
        sSide.setVisible(side > 0);
        sBal.setVisible(side > 0);
        int gap = Math.max(42, Math.min(64, plot / 3)), sy = y + Math.max(0, (plot - gap * 2 - 40) / 2);
        sCorr.setBounds(w - side, sy, side, 40);
        sSide.setBounds(w - side, sy + gap, side, 40);
        sBal.setBounds(w - side, sy + gap * 2, side, 40);
        y += plot + 7;
        norm.setBounds(0, y, 68, 24);
        zoom.setBounds(74, y, 74, 24);
        int lx = zoom.isVisible() ? 156 : 76;
        levels.setBounds(lx, y, w - lx, 24);
        y += 29;
        stripHead.setBounds(0, y, w, 22);
        y += 25;
        strip.setBounds(0, y, w, 44);
        y += 47;
        stripStart.setBounds(0, y, 50, 16);
        stripEnd.setBounds(w - 50, y, 50, 16);
        stripNote.setBounds(50, y, w - 100, 16);
        y += 20;
        int c = (w - 16) / 3;
        sMean.setBounds(0, y, c, 40);
        sMin.setBounds(c + 8, y, c, 40);
        sNeg.setBounds(2 * (c + 8), y, c, 40);
        y += 44;
        int bw = (w - 10) / 2;
        jump.setBounds(0, y, bw, 30);
        whole.setBounds(bw + 10, y, bw, 30);
    }

    private void placeSpectrum(int w, int h) {
        int rw = rate.wide();
        rateHead.setBounds(0, 0, w - rw - 8, 26);
        rate.setBounds(w - rw, 0, rw, 26);
        int c = (w - 16) / 3, y = 34;
        rRate.setBounds(0, y, c, 40);
        rBits.setBounds(c + 8, y, c, 40);
        rCh.setBounds(2 * (c + 8), y, c, 40);
        y += 42;
        int nh = Math.min(50, rateNote.heightFor(w));
        rateNote.setBounds(0, y, w, nh);
        y += 38;
        if (nh > 36) y += nh - 36;
        int plots = Math.max(140, h - y - 2 * 27 - 8), a = plots / 2;
        specHead.setBounds(0, y, w / 2, 22);
        specRange.setBounds(w / 2, y, w - w / 2, 22);
        y += 27;
        spectrum.setBounds(0, y, w, a);
        y += a + 8;
        gramHead.setBounds(0, y, w / 2, 22);
        gramNote.setBounds(w / 2, y, w - w / 2, 22);
        y += 27;
        gram.setBounds(0, y, w, plots - a);
    }

    @Override
    public Dimension getPreferredSize() {
        int w = scroll == null ? 0 : scroll.getViewport().getWidth();
        return new Dimension(100, MIN_H + (beside(w) ? 0 : 38));
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle r, int o, int d) {
        return 24;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle r, int o, int d) {
        return 200;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return getParent().getHeight() > getPreferredSize().height;
    }

    // ------------------------------------------------------------------ numbers

    private void options() {
        float z = Settings.get().get(Settings.GONIO_ZOOM, 2f);
        boolean on = Settings.get().get(Settings.GONIO_NORM, true);
        zoom.set(String.format(Locale.US, "放大 %d×", (int) z));
        zoom.setVisible(!on);
        norm.set(on ? "✓ 標準化" : "標準化");
        gonio.setOptions(on, z);
        field.revalidate();
    }

    private CorrTimeline active() {
        if (phase.selected() == 0) return player.analyzer().timeline();
        WholeSongAnalyzer.Result r = player.wholeResult();
        return r == null ? null : r.timeline;
    }

    void songChanged() {
        spectrum.clear();
        gonio.setBins(null, "播放時顯示");
        lastSeq = -1;
        if (phase.selected() == 1) phase.select(0);
        showStereo(Double.NaN, Double.NaN, Double.NaN);
        levels.set("");
        slow(true);
        showWhole();
    }

    /** About 30 times a second while the window is on screen. */
    void tick() {
        LiveAnalyzer.Snapshot s = player.analyzer().snapshot();
        if (s.seq != lastSeq) {
            lastSeq = s.seq;
            if (s.spectrum != null) {
                if (spec.isVisible()) spectrum.setData(s.spectrum, s.rate);
                specRange.set("0 – " + AudioFileInfo.rateText(s.rate / 2));
                if (phase.selected() == 0) {
                    gonio.setBins(s.polar, player.isPlaying() ? "等待聲音…" : "播放時顯示");
                    showStereo(s.corr, s.side, s.balance);
                    levels.set("L " + db(s.dbL) + "　R " + db(s.dbR) + " dBFS");
                }
            }
        }
        if (spec.isVisible()) gram.update(player.analyzer().gram());
        long dur = player.duration();
        if (dur > 0) strip.setPlay(Math.min(1f, player.position() / (float) dur));
        if (System.currentTimeMillis() - lastSlow > 400) slow(false);
    }

    private static String db(double v) {
        return Double.isInfinite(v) || Double.isNaN(v) ? "−∞" : String.format(Locale.US, "%.1f", v).replace('-', '−');
    }

    private void showStereo(double corr, double side, double bal) {
        sCorr.set(StereoMath.corrLabel(corr).replace('-', '−'));
        sSide.set(Double.isNaN(side) ? "—" : Math.round(side * 100) + " %");
        sBal.set(StereoMath.balanceLabel(bal));
        meter.set(corr);
    }

    /** Timeline, summary numbers and the whole song: a few times a second is plenty. */
    void slow(boolean force) {
        lastSlow = System.currentTimeMillis();
        long dur = player.duration();
        stripEnd.set(Ui.time(dur));
        CorrTimeline tl = player.current() == null ? null : active();
        boolean all = phase.selected() == 1;
        float play = dur > 0 ? Math.min(1f, player.position() / (float) dur) : -1;
        int minCell = -1;
        if (tl == null) {
            strip.setValues(null, play, -1);
            sMean.set("—");
            sMin.set("—");
            sNeg.set("—");
            if (!all) stripNote.set("");
        } else {
            tl.values(stripValues);
            CorrTimeline.Summary s = tl.summary();
            minCell = s.minCell;
            strip.setValues(stripValues, play, s.minCell);
            sMean.set(Double.isNaN(s.mean) ? "—" : String.format(Locale.US, "%.2f", s.mean).replace('-', '−'));
            sMin.set(s.minCell < 0 ? "—" : String.format(Locale.US, "%.2f · %s", s.min, Ui.time(s.minMs)).replace('-', '−'));
            sNeg.set(Double.isNaN(s.negShare) ? "—" : String.format(Locale.US, "%.1f %%", s.negShare * 100));
            if (!all) stripNote.set("已分析 " + tl.touched() * 100 / CorrTimeline.CELLS + "%");
        }
        jump.setEnabled(minCell >= 0);
        if (all) {
            WholeSongAnalyzer.Result r = player.wholeResult();
            if (r != null) {
                gonio.setBins(r.polar, "");
                showStereo(r.total.corr(), r.total.sideShare(), r.total.balanceDb());
                levels.set("平均 L " + db(r.total.dbfsL()) + "　R " + db(r.total.dbfsR()) + " dBFS");
            } else if (force) {
                gonio.setBins(null, player.wholeRunning() ? "分析中…" : player.current() == null ? "播放一首歌後可以分析" : "按下方按鈕開始");
                showStereo(Double.NaN, Double.NaN, Double.NaN);
                levels.set("");
            }
        }
        showRate();
    }

    private void showRate() {
        String note;
        if (rate.selected() == 0) {
            AudioFileInfo fi = player.fileInfo();
            Song s = player.current();
            rRate.set("原始採樣率", fi == null ? "—" : fi.rateText());
            rBits.set("原始位元深度", fi == null ? "—" : fi.bitsText());
            rCh.set("聲道", fi == null ? "—" : AudioFileInfo.channelText(fi.channels));
            if (fi == null) note = s == null ? "播放一首歌後顯示檔案的格式" : "讀取中…";
            else {
                StringBuilder n = new StringBuilder(fi.format.isEmpty() ? s.formatBadge() : fi.format).append(fi.lossless ? " 無損" : "");
                if (fi.totalFrames > 0 && fi.sampleRate > 0) n.append(" · 長度 ").append(Ui.time(fi.totalFrames * 1000 / fi.sampleRate));
                if (fi.format.equals("Opus")) n.append(" · Opus 一律以 48 kHz 解碼，這裡是編碼前的原始採樣率");
                n.append(" · 從檔頭讀取");
                note = n.toString();
            }
        } else {
            String[] d = player.deviceInfo();
            rRate.set("輸出採樣率", d[0]);
            rBits.set("送出格式", d[1]);
            rCh.set("聲道", d[2]);
            note = d[3];
        }
        int w = spec.getWidth(), old = rateNote.heightFor(Math.max(50, w));
        rateNote.set(note);
        if (w > 0 && rateNote.heightFor(w) != old) spec.revalidate();
    }

    void showWhole() {
        String err = player.wholeError();
        boolean running = player.wholeRunning(), can = false;
        if (running) whole.set("分析中 " + player.wholeDone() * 100 / CorrTimeline.CELLS + "%");
        else if (player.wholeResult() != null) whole.set("整首分析完成");
        else {
            whole.set(err != null ? "再試一次" : "整首抽樣分析");
            can = player.current() != null;
        }
        whole.setEnabled(can);
        if (phase.selected() == 1) {
            stripNote.set(player.wholeResult() != null ? "每格取中間一小段" : running ? "背景分析，不影響播放" : err != null ? "分析失敗：" + err : "");
            slow(true);
        }
    }

    private static JComponent line(String s) {
        Widgets.Label l = head(s);
        l.setPreferredSize(new Dimension(460, 22));
        return l;
    }

    private void howToRead() {
        JPanel c = Dialogs.column(460, line("聲場與相位"),
                new Widgets.Note("圖的方向代表聲音偏向哪裡：上方是左右一樣（單聲道、同相），左右兩側是只有單邊有聲音，下方是左右相反（反相）。"
                        + "形狀越往上集中，聲音越集中在中間；越往兩側張開，立體聲越寬。往下延伸代表有反相成分，轉成單聲道播放時會互相抵消、變小聲。", 13, Ui.TEXT2, 0),
                new Widgets.Note("「標準化」會把圖撐到最滿，方便看形狀；關掉後可以自己選放大倍率，看得出大小聲。", 13, Ui.TEXT2, 0),
                line("數值"),
                new Widgets.Note("左右相關度：+1 完全一樣，0 互不相關，負數代表反相。一般音樂大多在 +0.3 到 +0.9。\n"
                        + "側向能量占比：左右差異（Side）占全部能量的比例，越高聲場越寬。", 13, Ui.TEXT2, 0),
                line("相關度隨時間"),
                new Widgets.Note("每一格是歌曲的一小段，往上是正相關、往下是負相關，空白是還沒分析或是靜音。點一下或拖動可以跳到那裡。"
                        + "「即時」只記錄實際播放過的地方；「整首抽樣」會在背景把整首每一格各取一小段來算，不影響播放。", 13, Ui.TEXT2, 0));
        new Dialogs(host, "如何讀圖", c).button("完成", true, () -> true).show();
    }
}
