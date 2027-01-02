package tw.colin.shengjing;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

import tw.colin.shengjing.analysis.CorrTimeline;
import tw.colin.shengjing.analysis.LiveAnalyzer;
import tw.colin.shengjing.analysis.StereoMath;
import tw.colin.shengjing.analysis.WholeSongAnalyzer;
import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.ui.CorrMeterView;
import tw.colin.shengjing.ui.CorrStripView;
import tw.colin.shengjing.ui.GoniometerView;
import tw.colin.shengjing.ui.Pager;
import tw.colin.shengjing.ui.Segmented;
import tw.colin.shengjing.ui.Sheet;
import tw.colin.shengjing.ui.SpectrogramView;
import tw.colin.shengjing.ui.SpectrumView;
import tw.colin.shengjing.ui.Ui;

/** 分析, in two halves that each fit a screen: 頻譜 (sample rate, spectrum, spectrogram) and 聲場 (phase, correlation). */
final class AnalysisPage extends LinearLayout {
    static final int TAB_SPECTRUM = 0, TAB_FIELD = 1;

    private final MainActivity host;
    private final Segmented tabs;
    private final ScrollView spectrumScroll, fieldScroll;

    private Segmented phaseTabs, rateTabs;
    private GoniometerView gonio;
    private CorrMeterView meter;
    private TextView zoomBtn, normBtn, levels, stripStart, stripEnd, stripNote, wholeBtn, jumpBtn, specRange;
    private Ui.Stat sCorr, sSide, sBal, sMean, sMin, sNeg, rRate, rBits, rCh;
    private TextView rateNote;
    private final TextView castNote;
    private CorrStripView strip;
    private SpectrumView spectrum;
    private SpectrogramView gram;
    private final float[] stripValues = new float[CorrTimeline.CELLS];
    private long lastSlow;
    private long lastSnapSeq = -1;

    AnalysisPage(MainActivity host, Pager pager) {
        super(host);
        this.host = host;
        setOrientation(VERTICAL);
        LinearLayout head = Ui.row(host);
        head.setPadding(dp(20), dp(10), dp(20), dp(8));
        head.addView(Ui.bold(host, "分析", 26, Ui.TEXT), Ui.lp(0, -2, 1));
        head.setMinimumHeight(dp(58));
        tabs = new Segmented(host, Segmented.CHIPS, "頻譜", "聲場");
        tabs.setSelectedColor(Ui.GRAPH_DIM);
        head.addView(tabs);
        addView(head, Ui.lp(-1, -2));

        castNote = Ui.text(host, "投放時不顯示即時頻譜和聲場，整首抽樣分析照常可用", 12.5f, Ui.TEXT2);
        castNote.setPadding(dp(20), 0, dp(20), dp(8));
        castNote.setVisibility(GONE);
        addView(castNote, Ui.lp(-1, -2));

        spectrumScroll = scroll(buildSpectrum());
        fieldScroll = scroll(buildField(pager));
        android.widget.FrameLayout f = new android.widget.FrameLayout(host);
        f.addView(spectrumScroll, new android.widget.FrameLayout.LayoutParams(-1, -1));
        f.addView(fieldScroll, new android.widget.FrameLayout.LayoutParams(-1, -1));
        addView(f, Ui.lp(-1, 0, 1));
        tabs.setOnSelect(new Segmented.OnSelect() {
            @Override
            public void onSelect(int i) {
                AnalysisPage.this.host.prefs.edit().putInt(Settings.ANALYSIS_TAB, i).apply();
                showTab(i);
                View v = i == TAB_FIELD ? fieldScroll : spectrumScroll;
                v.setAlpha(0f);
                v.animate().alpha(1f).setDuration(180);
                lastSnapSeq = -1;            // draw the newest numbers even while paused
                refreshSlow(true);
            }
        });
        int t = host.prefs.getInt(Settings.ANALYSIS_TAB, TAB_SPECTRUM);
        tabs.select(t == TAB_FIELD ? TAB_FIELD : TAB_SPECTRUM, false);
        showTab(tabs.selected());
        applyGonioOptions();
    }

    private int dp(float v) {
        return Ui.dp(getContext(), v);
    }

    private void showTab(int i) {
        spectrumScroll.setVisibility(i == TAB_SPECTRUM ? VISIBLE : GONE);
        fieldScroll.setVisibility(i == TAB_FIELD ? VISIBLE : GONE);
    }

    private ScrollView scroll(LinearLayout col) {
        ScrollView s = new ScrollView(host);
        s.setFillViewport(true);             // charts grow to use a tall screen, and scroll on a short one
        s.setVerticalScrollBarEnabled(false);
        s.setClipToPadding(false);
        s.addView(col);
        return s;
    }

    void setBottomSpace(int px) {
        spectrumScroll.setPadding(0, 0, 0, px);
        fieldScroll.setPadding(0, 0, 0, px);
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(host);
        c.setOrientation(VERTICAL);
        c.setPadding(dp(20), dp(8), dp(20), dp(16));
        return c;
    }

    private static LinearLayout.LayoutParams gap(int px) {
        return Ui.margins(Ui.lp(-1, -2), 0, px, 0, 0);
    }

    // ------------------------------------------------------------------ 頻譜

    private LinearLayout buildSpectrum() {
        LinearLayout c = column();
        rateTabs = new Segmented(host, Segmented.SWITCH, "檔案", "裝置");
        rateTabs.setSelectedColor(Ui.GRAPH_DIM);
        rateTabs.setOnSelect(new Segmented.OnSelect() {
            @Override
            public void onSelect(int i) {
                refreshRate();
            }
        });
        c.addView(Ui.header(host, "採樣率", rateTabs));
        rRate = new Ui.Stat(host, "原始採樣率");
        rBits = new Ui.Stat(host, "原始位元深度");
        rCh = new Ui.Stat(host, "聲道");
        c.addView(Ui.statRow(host, rRate, rBits, rCh), gap(dp(10)));
        rateNote = Ui.text(host, "", 12.5f, Ui.TEXT2);
        rateNote.setLineSpacing(0, 1.25f);
        c.addView(rateNote, gap(dp(6)));

        specRange = Ui.text(host, "0 – 24 kHz", 12.5f, Ui.TEXT2);
        c.addView(Ui.header(host, "即時頻譜", specRange), gap(dp(22)));
        spectrum = new SpectrumView(host);
        c.addView(spectrum, Ui.margins(Ui.lp(-1, dp(180), 1), 0, dp(10), 0, 0));

        c.addView(Ui.header(host, "時間頻譜圖", Ui.text(host, "最近約 30 秒", 12.5f, Ui.TEXT2)), gap(dp(22)));
        gram = new SpectrogramView(host);
        c.addView(gram, Ui.margins(Ui.lp(-1, dp(170), 1), 0, dp(10), 0, 0));
        return c;
    }

    // ------------------------------------------------------------------ 聲場

    private TextView chip(String s) {
        TextView t = Ui.text(host, s, 13, Ui.TEXT);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(36));
        t.setPadding(dp(14), 0, dp(14), 0);
        return t;
    }

    private void chipState(TextView t, boolean on) {
        t.setBackground(Ui.ripple(Ui.round(on ? Ui.GRAPH_DIM : Ui.CARD, dp(18)), dp(18)));
        t.setTextColor(on ? Ui.onColor(Ui.GRAPH_DIM) : Ui.TEXT);
    }

    private LinearLayout buildField(Pager pager) {
        LinearLayout c = column();
        phaseTabs = new Segmented(host, Segmented.SWITCH, "即時", "整首抽樣");
        phaseTabs.setSelectedColor(Ui.GRAPH_DIM);
        phaseTabs.setOnSelect(new Segmented.OnSelect() {
            @Override
            public void onSelect(int i) {
                PlayerService svc = host.svc;
                if (i == 1 && svc != null && svc.wholeResult() == null && !svc.wholeRunning()) svc.startWholeAnalysis();
                lastSnapSeq = -1;
                refreshSlow(true);
                showWhole();
            }
        });
        c.addView(Ui.header(host, "聲場與相位", phaseTabs));
        sCorr = new Ui.Stat(host, "左右相關度");
        sSide = new Ui.Stat(host, "側向能量占比");
        sBal = new Ui.Stat(host, "左右能量平衡");
        android.content.res.Configuration cf = getResources().getConfiguration();
        boolean beside = cf.screenWidthDp >= 360 && cf.fontScale <= 1.16f;        // room for the numbers next to the plot
        LinearLayout plot = Ui.row(host);
        gonio = new GoniometerView(host);
        meter = new CorrMeterView(host);
        plot.addView(gonio, Ui.lp(0, -1, 1));
        plot.addView(meter, Ui.margins(Ui.lp(dp(34), -1), dp(8), 0, 0, 0));
        if (beside) {
            LinearLayout side = new LinearLayout(host);
            side.setOrientation(VERTICAL);
            side.setGravity(Gravity.CENTER_VERTICAL);
            Ui.Stat[] st3 = {sCorr, sSide, sBal};
            for (int i = 0; i < 3; i++) side.addView(st3[i].view, Ui.margins(Ui.lp(-1, -2), 0, i == 0 ? 0 : dp(22), 0, 0));
            plot.addView(side, Ui.margins(Ui.lp(dp(78), -1), dp(14), 0, 0, 0));
        }
        c.addView(plot, Ui.margins(Ui.lp(-1, dp(beside ? 236 : 230), 1), 0, dp(10), 0, 0));

        LinearLayout opts = Ui.row(host);
        normBtn = chip("標準化");
        normBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean on = !host.prefs.getBoolean(Settings.GONIO_NORM, true);
                host.prefs.edit().putBoolean(Settings.GONIO_NORM, on).apply();
                applyGonioOptions();
            }
        });
        opts.addView(normBtn);
        zoomBtn = chip("放大 2×");
        zoomBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                float z = host.prefs.getFloat(Settings.GONIO_ZOOM, 2f);
                z = z >= 4 ? 1 : z * 2;
                host.prefs.edit().putFloat(Settings.GONIO_ZOOM, z).apply();
                applyGonioOptions();
            }
        });
        opts.addView(zoomBtn, Ui.margins(Ui.lp(-2, -2), dp(8), 0, 0, 0));
        levels = Ui.text(host, "", 12.5f, Ui.TEXT2);
        levels.setGravity(Gravity.END);
        levels.setSingleLine(true);
        levels.setEllipsize(TextUtils.TruncateAt.END);
        opts.addView(levels, Ui.margins(Ui.lp(0, -2, 1), dp(10), 0, 0, 0));
        ImageButton help = Ui.iconButton(host, R.drawable.ic_info, "如何讀圖", Ui.TEXT2);
        help.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                howToRead();
            }
        });
        opts.addView(help, Ui.margins(Ui.lp(dp(40), dp(40)), dp(4), 0, -dp(8), 0));
        c.addView(opts, gap(dp(8)));

        if (!beside) c.addView(Ui.statRow(host, sCorr, sSide, sBal), gap(dp(10)));

        c.addView(Ui.header(host, "相關度隨時間", Ui.text(host, "點一下跳到那裡", 12.5f, Ui.TEXT2)), gap(dp(20)));
        strip = new CorrStripView(host);
        strip.setOnSeek(new CorrStripView.OnSeek() {
            @Override
            public void onSeek(float f) {
                if (host.svc != null) host.svc.seekTo((long) (host.svc.duration() * f));
            }
        });
        pager.addNoSwipe(strip);
        c.addView(strip, Ui.margins(Ui.lp(-1, dp(60)), 0, dp(10), 0, 0));
        LinearLayout st = Ui.row(host);
        stripStart = Ui.text(host, "0:00", 12, Ui.TEXT2);
        stripEnd = Ui.text(host, "0:00", 12, Ui.TEXT2);
        stripNote = Ui.text(host, "", 12, Ui.TEXT2);
        stripNote.setGravity(Gravity.CENTER);
        st.addView(stripStart);
        st.addView(stripNote, Ui.margins(Ui.lp(0, -2, 1), dp(8), 0, dp(8), 0));
        st.addView(stripEnd);
        c.addView(st, gap(dp(6)));
        sMean = new Ui.Stat(host, "平均相關度");
        sMin = new Ui.Stat(host, "最低 / 時間");
        sNeg = new Ui.Stat(host, "負相關占比");
        c.addView(Ui.statRow(host, sMean, sMin, sNeg), gap(dp(12)));

        LinearLayout b = Ui.row(host);
        jumpBtn = Ui.button(host, "跳到最低相關處", false);
        jumpBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                CorrTimeline tl = activeTimeline();
                if (tl == null || host.svc == null) return;
                CorrTimeline.Summary s = tl.summary();
                if (s.minCell >= 0) host.svc.seekTo(tl.cellStart(s.minCell));
            }
        });
        wholeBtn = Ui.button(host, "整首抽樣分析", false);
        wholeBtn.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (host.svc != null && !host.svc.wholeRunning()) {
                    host.svc.startWholeAnalysis();
                    phaseTabs.select(1, false);
                    refreshSlow(true);
                }
            }
        });
        for (TextView t : new TextView[]{jumpBtn, wholeBtn}) {
            t.setPadding(dp(8), dp(8), dp(8), dp(8));
            Ui.fit(t, 9, 14);
        }
        b.addView(jumpBtn, Ui.lp(0, dp(42), 1));
        b.addView(wholeBtn, Ui.margins(Ui.lp(0, dp(42), 1), dp(10), 0, 0, 0));
        c.addView(b, gap(dp(14)));
        return c;
    }

    private void howToRead() {
        new Sheet(host).title("如何讀圖", null, null)
                .section("聲場與相位")
                .text("圖的方向代表聲音偏向哪裡：上方是左右一樣（單聲道、同相），左右兩側是只有單邊有聲音，下方是左右相反（反相）。"
                        + "形狀越往上集中，聲音越集中在中間；越往兩側張開，立體聲越寬。往下延伸代表有反相成分，轉成單聲道播放時會互相抵消、變小聲。")
                .text("「標準化」會把圖撐到最滿，方便看形狀；關掉後可以自己選放大倍率，看得出大小聲。")
                .section("數值")
                .text("左右相關度：+1 完全一樣，0 互不相關，負數代表反相。一般音樂大多在 +0.3 到 +0.9。\n"
                        + "側向能量占比：左右差異（Side）占全部能量的比例，越高聲場越寬。")
                .section("相關度隨時間")
                .text("每一格是歌曲的一小段，往上是正相關、往下是負相關，空白是還沒分析或是靜音。"
                        + "「即時」只記錄實際播放過的地方；「整首抽樣」會在背景把整首每一格各取一小段來算，不影響播放。")
                .show();
    }

    private void applyGonioOptions() {
        float z = host.prefs.getFloat(Settings.GONIO_ZOOM, 2f);
        boolean norm = host.prefs.getBoolean(Settings.GONIO_NORM, true);
        zoomBtn.setText(String.format(Locale.US, "放大 %d×", (int) z));
        zoomBtn.setVisibility(norm ? GONE : VISIBLE);       // only does something when the shape isn't normalised
        chipState(normBtn, norm);
        chipState(zoomBtn, false);
        gonio.setOptions(norm, z);
    }

    private CorrTimeline activeTimeline() {
        PlayerService svc = host.svc;
        if (svc == null) return null;
        if (phaseTabs.selected() == 1) {
            WholeSongAnalyzer.Result r = svc.wholeResult();
            return r == null ? null : r.timeline;
        }
        return svc.analyzer().timeline();
    }

    // ------------------------------------------------------------------ refresh

    void clearSpectrum() {
        spectrum.clear();
    }

    /** ~30 times a second while the page is on screen. */
    void tick() {
        PlayerService svc = host.svc;
        LiveAnalyzer.Snapshot s = svc.analyzer().snapshot();
        boolean field = tabs.selected() == TAB_FIELD;
        if (s.seq != lastSnapSeq) {
            lastSnapSeq = s.seq;
            if (s.spectrum != null) {
                spectrum.setData(s.spectrum, s.rate);
                Ui.setText(specRange, "0 – " + AudioFileInfo.rateText(s.rate / 2).replace(" kHz", "") + " kHz");
            }
            if (field && phaseTabs.selected() == 0) {
                gonio.setBins(s.polar, svc.castName() != null ? "投放時不顯示" : svc.isPlaying() ? "等待聲音…" : "播放時顯示");
                showStereo(s.corr, s.side, s.balance);
                showLevels(s.dbL, s.dbR);
            }
        }
        if (!field) gram.update(svc.analyzer().gram());
        if (System.currentTimeMillis() - lastSlow > 400) refreshSlow(false);
    }

    private static String dbText(double v) {
        if (Double.isInfinite(v) || Double.isNaN(v)) return "−∞";
        return String.format(Locale.US, "%.1f", v).replace('-', '−');
    }

    private void showLevels(double l, double r) {
        Ui.setText(levels, "L " + dbText(l) + "　R " + dbText(r) + " dBFS");
    }

    private void showStereo(double corr, double side, double bal) {
        Ui.setText(sCorr.value, StereoMath.corrLabel(corr).replace('-', '−'));
        Ui.setText(sSide.value, Double.isNaN(side) ? "—" : String.format(Locale.US, "%d %%", Math.round(side * 100)));
        Ui.setText(sBal.value, StereoMath.balanceLabel(bal));
        meter.setValue(corr);
    }

    /** Timeline, summary numbers, whole-song view: a few times a second is plenty. */
    void refreshSlow(boolean force) {
        lastSlow = System.currentTimeMillis();
        PlayerService svc = host.svc;
        if (svc == null) return;
        boolean away = svc.castName() != null;
        if (away != (castNote.getVisibility() == VISIBLE)) {
            castNote.setVisibility(away ? VISIBLE : GONE);
            if (away) clearSpectrum();
            lastSnapSeq = -1;
        }
        long dur = svc.duration();
        Ui.setText(stripEnd, Ui.time(dur));
        CorrTimeline tl = activeTimeline();
        boolean whole = phaseTabs.selected() == 1;
        float play = dur > 0 ? Math.min(1f, svc.position() / (float) dur) : -1;
        int minCell = -1;
        if (tl == null) {
            strip.setValues(null, play, -1);
            Ui.setText(sMean.value, "—");
            Ui.setText(sMin.value, "—");
            Ui.setText(sNeg.value, "—");
        } else {
            tl.values(stripValues);
            CorrTimeline.Summary s = tl.summary();
            minCell = s.minCell;
            strip.setValues(stripValues, play, s.minCell);
            Ui.setText(sMean.value, Double.isNaN(s.mean) ? "—" : String.format(Locale.US, "%.2f", s.mean).replace('-', '−'));
            Ui.setText(sMin.value, s.minCell < 0 ? "—" : String.format(Locale.US, "%.2f · %s", s.min, Ui.time(s.minMs)).replace('-', '−'));
            Ui.setText(sNeg.value, Double.isNaN(s.negShare) ? "—" : String.format(Locale.US, "%.1f %%", s.negShare * 100));
            if (!whole) Ui.setText(stripNote, "已分析 " + tl.touched() * 100 / CorrTimeline.CELLS + "%");
        }
        jumpBtn.setEnabled(minCell >= 0);
        jumpBtn.setAlpha(minCell >= 0 ? 1f : 0.45f);
        if (tl == null && !whole) Ui.setText(stripNote, "");
        if (whole) {
            WholeSongAnalyzer.Result r = svc.wholeResult();
            if (r != null) {
                gonio.setBins(r.polar, "");
                showStereo(r.total.corr(), r.total.sideShare(), r.total.balanceDb());
                Ui.setText(levels, "平均 L " + dbText(r.total.dbfsL()) + "　R " + dbText(r.total.dbfsR()) + " dBFS");
            } else if (force) {
                gonio.setBins(null, svc.wholeRunning() ? "分析中…" : svc.current() == null ? "播放一首歌後可以分析" : "按下方按鈕開始");
                showStereo(Double.NaN, Double.NaN, Double.NaN);
                Ui.setText(levels, "");
            }
        }
        refreshRate();
    }

    private void refreshRate() {
        PlayerService svc = host.svc;
        if (svc == null) return;
        if (rateTabs.selected() == 0) {
            Ui.setText(rRate.label, "原始採樣率");
            Ui.setText(rBits.label, "原始位元深度");
            AudioFileInfo fi = svc.fileInfo();
            Song s = svc.current();
            if (fi == null) {
                Ui.setText(rRate.value, "—");
                Ui.setText(rBits.value, "—");
                Ui.setText(rCh.value, "—");
                Ui.setText(rateNote, s == null ? "播放一首歌後顯示檔案的格式" : "讀取中…");
            } else {
                Ui.setText(rRate.value, fi.rateText());
                Ui.setText(rBits.value, fi.bitsText());
                Ui.setText(rCh.value, AudioFileInfo.channelText(fi.channels));
                StringBuilder n = new StringBuilder(fi.format.isEmpty() && s != null ? s.formatBadge() : fi.format);
                n.append(fi.lossless ? " 無損" : "");
                if (fi.totalFrames > 0 && fi.sampleRate > 0)
                    n.append(" · 長度 ").append(Ui.time(fi.totalFrames * 1000 / fi.sampleRate));
                if (fi.format.equals("Opus")) n.append(" · Opus 一律以 48 kHz 解碼，這裡是編碼前的原始採樣率");
                n.append(" · 從檔頭讀取");
                Ui.setText(rateNote, n.toString());
            }
        } else {
            Ui.setText(rRate.label, "輸出採樣率");
            Ui.setText(rBits.label, "送出格式");
            String[] d = svc.deviceInfo();
            Ui.setText(rRate.value, d[0]);
            Ui.setText(rBits.value, d[1]);
            Ui.setText(rCh.value, d[2]);
            Ui.setText(rateNote, d[3]);
        }
    }

    void showWhole() {
        PlayerService svc = host.svc;
        if (svc == null) return;
        boolean whole = phaseTabs.selected() == 1;
        boolean can = false;
        String err = svc.wholeError();
        if (svc.wholeRunning()) {
            wholeBtn.setText("分析中 " + svc.wholeDone() * 100 / CorrTimeline.CELLS + "%");
        } else if (svc.wholeResult() != null) {
            wholeBtn.setText("整首分析完成");
        } else {
            wholeBtn.setText(err != null ? "再試一次" : "整首抽樣分析");
            can = svc.current() != null;
        }
        wholeBtn.setEnabled(can);
        wholeBtn.setAlpha(can || svc.wholeRunning() ? 1f : 0.45f);
        if (whole) {
            WholeSongAnalyzer.Result r = svc.wholeResult();
            stripNote.setText(r != null ? "每格取中間一小段" : svc.wholeRunning() ? "背景分析，不影響播放"
                    : err != null ? "分析失敗：" + err : "");
        }
        if (host.pageVisible(2)) refreshSlow(true);
    }
}
