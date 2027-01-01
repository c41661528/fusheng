package tw.colin.shengjing.ui;

import java.awt.BasicStroke;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.function.DoubleConsumer;

import javax.swing.JComponent;

import tw.colin.shengjing.analysis.LiveAnalyzer;
import tw.colin.shengjing.analysis.StereoMath;

/** The analysis drawings, after the Android app's views of the same names. */
public final class Charts {
    private static final Font SMALL = Ui.font(11, false), LABEL = Ui.font(12, false);

    private Charts() {}

    // ------------------------------------------------------------------ 即時頻譜

    /** Linear 0..Nyquist across, −100..0 dB up. */
    public static final class Spectrum extends JComponent {
        private static final float MIN_DB = -100f;
        private float[] shown;
        private int rate = 48000;

        public void setData(float[] db, int rate) {
            if (db == null) return;
            if (shown == null || shown.length != db.length) shown = db.clone();
            else for (int i = 0; i < db.length; i++)                  // fast attack, slow release
                shown[i] = db[i] > shown[i] ? db[i] : shown[i] + (db[i] - shown[i]) * 0.35f;
            this.rate = rate > 0 ? rate : 48000;
            repaint();
        }

        public void clear() {
            shown = null;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            double w = getWidth(), h = getHeight(), left = 34, right = w - 10, top = 14, bottom = h - 20;
            Ui.round(g, Ui.CHART, 0, 0, w, h, 10);
            int step = bottom - top < 90 ? 40 : 20;
            for (int d = 0; d >= MIN_DB; d -= step) {
                double y = top + (bottom - top) * (d / MIN_DB);
                g.setColor(Ui.c(Ui.GRID));
                g.fill(new Rectangle2D.Double(left, y, right - left, 1));
                Ui.text(g, String.valueOf(d), SMALL, Ui.TEXT2, left - 6, y, 1);
            }
            double nyq = rate / 2.0, stepK = (nyq > 30000 ? 10 : 5) * (right - left < 230 ? 2 : 1);
            for (double k = 0; k * 1000 <= nyq + 1; k += stepK) {
                double x = left + (right - left) * (k * 1000 / nyq);
                g.setColor(Ui.c(Ui.GRID));
                g.fill(new Rectangle2D.Double(x, top, 1, bottom - top));
                if (x < right - 26) Ui.text(g, String.valueOf((int) k), SMALL, Ui.TEXT2, x, bottom + 10, 0.5);
            }
            Ui.text(g, "kHz", SMALL, Ui.TEXT2, right, bottom + 10, 1);
            if (shown == null) return;
            int n = shown.length;
            Path2D.Double line = new Path2D.Double();
            for (int i = 0; i < n; i++) {
                double x = left + (right - left) * i / (n - 1.0), v = Math.max(MIN_DB, Math.min(0, shown[i])), y = top + (bottom - top) * (v / MIN_DB);
                if (i == 0) line.moveTo(x, y);
                else line.lineTo(x, y);
            }
            Path2D.Double area = new Path2D.Double(line);
            area.lineTo(right, bottom);
            area.lineTo(left, bottom);
            area.closePath();
            g.setPaint(new GradientPaint(0, (float) top, Ui.c(Ui.alpha(Ui.GRAPH, 0x99)), 0, (float) bottom, Ui.c(Ui.alpha(Ui.GRAPH, 0x10))));
            g.fill(area);
            g.setColor(Ui.c(Ui.GRAPH_LIGHT));
            g.setStroke(new BasicStroke(1.1f));
            g.draw(line);
        }
    }

    // ------------------------------------------------------------------ 時間頻譜圖

    /** The last ~30 s: time across (now at the right), frequency up. */
    public static final class Spectrogram extends JComponent {
        private static final float LO = -100f, HI = -20f;
        private final int[] palette = new int[256], column = new int[LiveAnalyzer.GRAM_ROWS];
        private final BufferedImage img = new BufferedImage(LiveAnalyzer.GRAM_COLS, LiveAnalyzer.GRAM_ROWS, BufferedImage.TYPE_INT_RGB);
        private long drawn = -1;
        private int rate = 48000;

        public Spectrogram() {
            theme();
        }

        /** The analysis colour changed: paint the history again. */
        public void theme() {
            for (int i = 0; i < 256; i++) palette[i] = colour(i / 255f);
            Graphics2D g = img.createGraphics();
            g.setColor(Ui.c(palette[0]));
            g.fillRect(0, 0, img.getWidth(), img.getHeight());
            g.dispose();
            drawn = -1;
        }

        /** Dark background → deep shade → the analysis colour → its pale tint → near white. */
        private static int colour(float t) {
            int g = Ui.GRAPH;
            int[] c = {Ui.CHART, Ui.mix(g, Ui.CHART, 0.72f), Ui.mix(g, 0xFF000000, 0.1f), Ui.mix(g, 0xFFFFFFFF, 0.35f), 0xFFF4F2FF};
            float[] at = {0, 0.35f, 0.65f, 0.85f, 1};
            for (int i = 1; i < at.length; i++) if (t <= at[i]) return Ui.mix(c[i - 1], c[i], (t - at[i - 1]) / (at[i] - at[i - 1]));
            return c[c.length - 1];
        }

        public void update(LiveAnalyzer.Gram g) {
            boolean changed = false;
            synchronized (g) {
                rate = g.rate > 0 ? g.rate : rate;
                int cols = LiveAnalyzer.GRAM_COLS, rows = LiveAnalyzer.GRAM_ROWS;
                for (long k = Math.max(drawn + 1, Math.max(0, g.count - cols)); k < g.count; k++) {
                    float[] c = g.cols[(int) (k % cols)];
                    if (c == null) continue;
                    for (int r = 0; r < rows; r++) column[rows - 1 - r] = palette[(int) (Math.max(0, Math.min(1, (c[r] - LO) / (HI - LO))) * 255)];
                    img.setRGB((int) (k % cols), 0, 1, rows, column, 0, 1);
                    changed = true;
                }
                drawn = g.count - 1;
            }
            if (changed) repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            int w = getWidth(), h = getHeight(), left = 30, right = w - 10, top = 12, bottom = h - 20;
            Ui.round(g, Ui.CHART, 0, 0, w, h, 10);
            if (bottom - top < 10) return;
            int cols = LiveAnalyzer.GRAM_COLS, rows = LiveAnalyzer.GRAM_ROWS, oldest = (int) ((drawn + 1) % cols);
            int split = left + (int) Math.round((right - left) * (cols - oldest) / (double) cols);
            g.drawImage(img, left, top, split, bottom, oldest, 0, cols, rows, null);
            if (oldest > 0) g.drawImage(img, split, top, right, bottom, 0, 0, oldest, rows, null);
            double nyq = rate / 2.0, step = (nyq > 30000 ? 10 : 5) * (bottom - top < 70 ? 2 : 1);
            for (double k = 0; k * 1000 <= nyq; k += step) {
                double y = bottom - (bottom - top) * (k * 1000 / nyq);
                Ui.text(g, String.valueOf((int) k), SMALL, Ui.TEXT2, left - 5, Math.max(y, 8), 1);
            }
            String[] t = {"-30 s", "-20 s", "-10 s", "現在"};
            for (int i = 0; i < 4; i++) Ui.text(g, t[i], SMALL, Ui.TEXT2, left + (right - left) * i / 3.0, bottom + 10, i == 0 ? 0 : i == 3 ? 1 : 0.5);
        }
    }

    // ------------------------------------------------------------------ 聲場與相位

    /** Top = mono / in phase, left / right = one side only, bottom = anti-phase. */
    public static final class Goniometer extends JComponent {
        private final float[] radii = new float[StereoMath.POLAR_BINS], shown = new float[StereoMath.POLAR_BINS];
        private double[] bins;
        private boolean normalise = true;
        private float zoom = 2f;
        private String empty = "播放時顯示";

        public void setOptions(boolean normalise, float zoom) {
            this.normalise = normalise;
            this.zoom = zoom;
            repaint();
        }

        public void setBins(double[] b, String emptyText) {
            bins = b;
            empty = emptyText;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            double w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2, r = Math.min(w, h) / 2 - 22;
            Ui.round(g, Ui.CHART, 0, 0, w, h, 10);
            if (r < 10) return;
            g.setColor(Ui.c(Ui.GRID));
            g.setStroke(new BasicStroke(1));
            for (int i = 1; i <= 4; i++) g.draw(new Ellipse2D.Double(cx - r * i / 4, cy - r * i / 4, r * i / 2, r * i / 2));
            g.draw(new Line2D.Double(cx - r, cy, cx + r, cy));
            g.draw(new Line2D.Double(cx, cy - r, cx, cy + r));
            Ui.text(g, "單聲道 / 同相", LABEL, Ui.TEXT2, cx, cy - r - 11, 0.5);
            Ui.text(g, "反相", LABEL, Ui.TEXT2, cx, cy + r + 11, 0.5);
            Ui.text(g, "左", LABEL, Ui.TEXT2, cx - r - 11, cy, 0.5);
            Ui.text(g, "右", LABEL, Ui.TEXT2, cx + r + 11, cy, 0.5);
            double total = 0;
            if (bins != null) for (double b : bins) total += b;
            if (total <= 0) {
                Ui.text(g, empty, LABEL, Ui.TEXT2, cx, cy + r / 2, 0.5);
                return;
            }
            StereoMath.radii(bins, normalise, zoom, radii);
            int n = radii.length;
            for (int i = 0; i < n; i++) shown[i] = 0.25f * radii[(i + n - 1) % n] + 0.5f * radii[i] + 0.25f * radii[(i + 1) % n];
            double[] px = new double[n], py = new double[n];
            for (int i = 0; i < n; i++) {
                double a = 2 * Math.PI * i / n, d = Math.max(r * 0.02, shown[i] * r);
                px[i] = cx + Math.sin(a) * d;
                py[i] = cy - Math.cos(a) * d;
            }
            Path2D.Double p = new Path2D.Double();
            p.moveTo(px[0], py[0]);
            for (int i = 0; i < n; i++) {       // Catmull-Rom through the points
                int a = (i + n - 1) % n, c = (i + 1) % n, d = (i + 2) % n;
                p.curveTo(px[i] + (px[c] - px[a]) / 6, py[i] + (py[c] - py[a]) / 6, px[c] - (px[d] - px[i]) / 6, py[c] - (py[d] - py[i]) / 6, px[c], py[c]);
            }
            p.closePath();
            g.setColor(Ui.c(Ui.alpha(Ui.GRAPH, 0x55)));
            g.fill(p);
            g.setColor(Ui.c(Ui.mix(Ui.GRAPH, 0xFFFFFFFF, 0.65f)));
            g.setStroke(new BasicStroke(1.4f));
            g.draw(p);
            double[] md = StereoMath.meanDirection(bins);
            g.setColor(Ui.c(Ui.GRAPH));
            g.fill(new Ellipse2D.Double(cx + Math.sin(md[0]) * md[1] * r - 4, cy - Math.cos(md[0]) * md[1] * r - 4, 8, 8));
        }
    }

    /** +1 top, 0 middle, −1 bottom; the bar grows from 0 toward the value. */
    public static final class Meter extends JComponent {
        private double value = Double.NaN;

        public void set(double v) {
            value = v;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            double h = getHeight(), top = 10, bot = h - 10, mid = h / 2, w = getWidth();
            Ui.round(g, Ui.CARD, 2, top, 8, bot - top, 4);
            g.setColor(Ui.c(Ui.TEXT3));
            g.fill(new Rectangle2D.Double(0, mid - 1, 12, 2));
            Ui.text(g, "+1", SMALL, Ui.TEXT2, w, top + 4, 1);
            Ui.text(g, "0", SMALL, Ui.TEXT2, w, mid, 1);
            Ui.text(g, "−1", SMALL, Ui.TEXT2, w, bot - 4, 1);
            if (Double.isNaN(value)) return;
            double y = mid - value * (bot - top) / 2;
            g.setColor(Ui.c(value < 0 ? Ui.NEG : Ui.GRAPH));
            g.fill(new Rectangle2D.Double(2, Math.min(mid, y), 8, Math.abs(mid - y)));
        }
    }

    // ------------------------------------------------------------------ 相關度隨時間

    /** One thin bar per timeline cell, up = in phase, down = anti-phase, with the play position. Click or drag to jump. */
    public static final class CorrStrip extends JComponent {
        private float[] values;
        private float play = -1, scrub = -1;
        private int mark = -1;

        public CorrStrip(DoubleConsumer onSeek) {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter m = new MouseAdapter() {
                private void to(MouseEvent e) {
                    scrub = Math.max(0, Math.min(1, e.getX() / (float) Math.max(1, getWidth())));
                    repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    if (e.getButton() == MouseEvent.BUTTON1) to(e);
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (scrub >= 0) to(e);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (scrub < 0) return;
                    play = scrub;
                    scrub = -1;
                    onSeek.accept(play);
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        public void setValues(float[] v, float playFraction, int markCell) {
            values = v;
            play = playFraction;
            mark = markCell;
            repaint();
        }

        public void setPlay(float f) {
            if (Math.abs(f - play) * getWidth() < 0.5) return;
            play = f;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            double w = getWidth(), h = getHeight(), mid = h * 0.62;
            Ui.round(g, Ui.CHART, 0, 0, w, h, 6);
            g.setColor(Ui.c(Ui.GRID));
            g.fill(new Rectangle2D.Double(0, mid, w, 1));
            if (values != null) {
                double cw = w / values.length;
                for (int i = 0; i < values.length; i++) {
                    float v = values[i];
                    if (Float.isNaN(v)) continue;
                    g.setColor(Ui.c(v >= 0 ? Ui.GRAPH : Ui.NEG));
                    double bar = Math.max(1, cw);
                    if (v >= 0) g.fill(new Rectangle2D.Double(i * cw, mid - v * (mid - 3), bar, v * (mid - 3)));
                    else g.fill(new Rectangle2D.Double(i * cw, mid, bar, -v * (h - mid - 3)));
                }
                if (mark >= 0) {
                    g.setColor(Ui.c(Ui.alpha(Ui.NEG, 120)));
                    g.fill(new Rectangle2D.Double((mark + 0.5) * cw - 2, 0, 4, h));
                }
            }
            double at = scrub >= 0 ? scrub : play;
            if (at >= 0) {
                g.setColor(Ui.c(0xFFE6E2FF));
                g.fill(new Rectangle2D.Double(at * w - 0.75, 0, 1.5, h));
            }
        }
    }
}
