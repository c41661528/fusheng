package tw.colin.shengjing;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Locale;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextField;

import tw.colin.shengjing.ui.Dialogs;
import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.ui.Widgets;

/** 顏色設定: the main colour and the analysis colour, from presets or a colour of one's own, with a preview. */
final class ColorDialog {
    private static final int[] PRESETS = {
            0xFF8B7CF6, 0xFF6C8CF5, 0xFF38BDF8, 0xFF2DD4BF, 0xFF4ADE80, 0xFFA3E635,
            0xFFFACC15, 0xFFFB923C, 0xFFF87171, 0xFFF472B6, 0xFFC084FC, 0xFFE5E7EB,
    };
    private static final String[] NAMES = {"紫", "藍", "天藍", "青綠", "綠", "黃綠", "黃", "橘", "紅", "粉紅", "淡紫", "白"};
    private static final int W = 470;

    private final MainWindow host;
    private int accent, graph;
    private final JComponent preview = new JComponent() {
        @Override
        protected void paintComponent(Graphics g0) {
            paintPreview(Ui.g(g0), getWidth(), getHeight());
        }
    };
    private final Grid accents = new Grid(false), graphs = new Grid(true);

    private ColorDialog(MainWindow w) {
        host = w;
        accent = Settings.get().get(Settings.THEME_ACCENT, 0);
        graph = Settings.get().get(Settings.THEME_GRAPH, 0);
    }

    static void show(MainWindow w) {
        ColorDialog c = new ColorDialog(w);
        c.preview.setPreferredSize(new Dimension(W, 96));
        JPanel col = Dialogs.column(W, c.preview, label("主題色"),
                new Widgets.Note("播放按鈕、目前這句歌詞、選取的分頁和歌曲", 12, Ui.TEXT2, 0), c.accents,
                label("分析圖表色"), new Widgets.Note("採樣率數值、頻譜、時間頻譜圖、相位圖和相關度", 12, Ui.TEXT2, 0), c.graphs);
        new Dialogs(w, "顏色設定", col).leftButton("恢復預設", () -> c.save(0, 0)).button("取消", false, () -> true)
                .button("套用", true, () -> c.save(c.accent, c.graph)).show();
    }

    private static JComponent label(String s) {
        Widgets.Label l = new Widgets.Label(s, 14.5f, true, Ui.TEXT);
        l.setPreferredSize(new Dimension(W, 22));
        return l;
    }

    private boolean save(int a, int g) {
        Settings.get().put(Settings.THEME_ACCENT, a);
        Settings.get().put(Settings.THEME_GRAPH, g);
        host.applyTheme();
        return true;
    }

    private int accentColor() {
        return accent == 0 ? Ui.DEFAULT_ACCENT : accent;
    }

    private void paintPreview(Graphics2D g, int w, int h) {
        int a = accentColor(), c = graph == 0 ? a : graph;
        Ui.round(g, Ui.BG, 0, 0, w, h, 10);
        Ui.round(g, a, 18, 18, 76, 28, 14);
        Ui.text(g, "播放", Ui.font(13, false), Ui.onColor(a), 56, 32, 0.5);
        Ui.text(g, "目前這句歌詞", Ui.font(16, true), Ui.readable(a), 18, 70, 0);
        for (int i = 0; i < 34; i++) {
            double v = (0.35 + 0.65 * Math.abs(Math.sin(i * 0.53))) * (1 - i / 46.0) * 44;
            Ui.round(g, Ui.readable(c), w / 2.0 + i * 6.2, 58 - v, 4, v, 1);
        }
        Ui.text(g, "96 kHz · 24 bit", Ui.font(14, true), Ui.mix(Ui.readable(c), 0xFFFFFFFF, 0.4f), w / 2.0, 76, 0);
    }

    /** Round samples: for the analysis colour first "the same as the main colour"; the last one is a colour of one's own. */
    private final class Grid extends JComponent {
        private final boolean follow;
        private final int n;

        Grid(boolean follow) {
            this.follow = follow;
            n = PRESETS.length + 1 + (follow ? 1 : 0);
            setPreferredSize(new Dimension(W, 116));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    int i = e.getX() * 7 / Math.max(1, getWidth()) + e.getY() / 58 * 7;
                    if (i < 0 || i >= n) return;
                    int k = i - (follow ? 1 : 0);
                    if (k < 0) set(0);
                    else if (k < PRESETS.length) set(k == 0 && !follow ? 0 : PRESETS[k]);
                    else custom();
                }
            });
        }

        private int value() {
            return follow ? graph : accent;
        }

        private void set(int v) {
            if (follow) graph = v;
            else accent = v;
            accents.repaint();
            graphs.repaint();
            preview.repaint();
        }

        private void custom() {
            int start = value() == 0 ? accentColor() : value();
            float[] hsv = Color.RGBtoHSB(start >> 16 & 0xFF, start >> 8 & 0xFF, start & 0xFF, null);
            JTextField hex = Dialogs.field("");
            JComponent sample = new JComponent() {
                @Override
                protected void paintComponent(Graphics g) {
                    Ui.round(Ui.g(g), Color.HSBtoRGB(hsv[0], hsv[1], hsv[2]), 0, 0, getWidth(), getHeight(), 8);
                }
            };
            sample.setPreferredSize(new Dimension(300, 44));
            Widgets.Slider[] s = new Widgets.Slider[3];
            Runnable show = () -> {
                for (int i = 0; i < 3; i++) s[i].set(hsv[i]);
                if (!hex.isFocusOwner()) hex.setText(String.format(Locale.US, "#%06X", Color.HSBtoRGB(hsv[0], hsv[1], hsv[2]) & 0xFFFFFF));
                sample.repaint();
            };
            JComponent[] parts = new JComponent[8];
            String[] names = {"色相", "飽和度", "亮度"};
            parts[0] = sample;
            for (int i = 0; i < 3; i++) {
                int k = i;
                s[i] = new Widgets.Slider(true, v -> {
                    hsv[k] = (float) v;
                    hex.transferFocus();
                    show.run();
                });
                s[i].setPreferredSize(new Dimension(300, 22));
                parts[1 + 2 * i] = new Widgets.Note(names[i], 12, Ui.TEXT2, 0);
                parts[2 + 2 * i] = s[i];
            }
            parts[7] = hex;
            hex.addKeyListener(new java.awt.event.KeyAdapter() {
                @Override
                public void keyReleased(java.awt.event.KeyEvent e) {
                    String t = hex.getText().trim().replaceFirst("^#", "");
                    if (!t.matches("[0-9a-fA-F]{6}")) return;
                    int c = Integer.parseInt(t, 16);
                    Color.RGBtoHSB(c >> 16 & 0xFF, c >> 8 & 0xFF, c & 0xFF, hsv);
                    show.run();
                }
            });
            show.run();
            new Dialogs(javax.swing.SwingUtilities.getWindowAncestor(this), "自訂顏色", Dialogs.column(300, parts))
                    .button("取消", false, () -> true).button("確定", true, () -> {
                        set(Color.HSBtoRGB(hsv[0], hsv[1], hsv[2]) | 0xFF000000);
                        return true;
                    }).show();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            Font f = Ui.font(11.5f, false);
            boolean found = false;
            double cw = getWidth() / 7.0;
            for (int i = 0; i < n; i++) {
                int k = i - (follow ? 1 : 0), v = k < 0 ? 0 : k < PRESETS.length ? PRESETS[k] : value();
                boolean on = k < 0 ? value() == 0 : k < PRESETS.length ? value() == v || !follow && k == 0 && value() == 0 : !found;
                found |= on;
                double x = (i % 7 + 0.5) * cw, y = i / 7 * 58 + 18;
                boolean own = k == PRESETS.length;
                int c = k < 0 ? accentColor() : own && !on ? Ui.CARD_HI : v;
                if (on) Ui.round(g, Ui.TEXT, x - 18, y - 18, 36, 36, 18);
                if (on) Ui.round(g, Ui.PANEL, x - 16, y - 16, 32, 32, 16);
                Ui.round(g, c, x - 14, y - 14, 28, 28, 14);
                if (own && !on) Ui.text(g, "+", Ui.font(16, false), Ui.TEXT, x, y, 0.5);
                if (k < 0) Ui.text(g, "＝", Ui.font(13, false), Ui.onColor(c), x, y, 0.5);
                Ui.text(g, k < 0 ? "同主題" : own ? "自訂" : NAMES[k], f, on ? Ui.TEXT : Ui.TEXT2, x, y + 28, 0.5);
            }
        }
    }
}
