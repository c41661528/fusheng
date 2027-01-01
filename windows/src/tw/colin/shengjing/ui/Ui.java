package tw.colin.shengjing.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;

/** Colours of the dark theme, the same as on the phone, and small drawing helpers. */
public final class Ui {
    public static final int BG = 0xFF14121B, PANEL = 0xFF1C1A26, CARD = 0xFF242130, CARD_HI = 0xFF2B2740, BORDER = 0xFF2E2A3C;
    public static final int SIDE = 0xFF191721, CHART = 0xFF1A1823;
    public static final int DEFAULT_ACCENT = 0xFF8B7CF6;
    public static int ACCENT, ACCENT_DIM, ACCENT_PALE, ACCENT_TEXT, GRAPH, GRAPH_LIGHT, GRAPH_DIM, SEL_BG;
    public static final int TEXT = 0xFFECEAF4, TEXT2 = 0xFFA6A2B8, TEXT3 = 0xFF6F6A82, GRID = 0xFF2A2638, NEG = 0xFFE8708A;

    static {
        applyTheme(0, 0);
    }

    private Ui() {}

    // ------------------------------------------------------------------ colours (from the Android app)

    /** Mixes a toward b by t (0 = a, 1 = b), opaque result. */
    public static int mix(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    public static int alpha(int c, int a) {
        return (c & 0x00FFFFFF) | (a << 24);
    }

    /** Sets the main and analysis colours and every shade derived from them. graph 0 = same as the main colour. */
    public static void applyTheme(int accent, int graph) {
        if (accent == 0) accent = DEFAULT_ACCENT;
        accent |= 0xFF000000;
        if (graph == 0) graph = accent;
        graph |= 0xFF000000;
        ACCENT = accent;
        ACCENT_DIM = mix(accent, 0xFF000000, 0.32f);
        ACCENT_PALE = mix(accent, 0xFFFFFFFF, 0.45f);
        ACCENT_TEXT = readable(accent);
        SEL_BG = mix(accent, PANEL, 0.82f);
        GRAPH = readable(graph);
        GRAPH_LIGHT = mix(GRAPH, 0xFFFFFFFF, 0.4f);
        GRAPH_DIM = mix(graph, 0xFF000000, 0.32f);
    }

    private static double luminance(int c) {
        double[] v = {((c >> 16) & 0xFF) / 255.0, ((c >> 8) & 0xFF) / 255.0, (c & 0xFF) / 255.0};
        for (int i = 0; i < 3; i++) v[i] = v[i] <= 0.03928 ? v[i] / 12.92 : Math.pow((v[i] + 0.055) / 1.055, 2.4);
        return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
    }

    /** c, mixed toward white only as far as it takes to stand out (4 : 1) from the dark background. */
    public static int readable(int c) {
        double bg = luminance(BG) + 0.05;
        for (int i = 0; i <= 20; i++) {
            int m = mix(c, 0xFFFFFFFF, i / 20f);
            if ((luminance(m) + 0.05) / bg >= 4) return m;
        }
        return 0xFFFFFFFF;
    }

    public static int onColor(int c) {
        double l = 0.2126 * ((c >> 16) & 0xFF) + 0.7152 * ((c >> 8) & 0xFF) + 0.0722 * (c & 0xFF);
        return l > 170 ? 0xFF14121B : 0xFFFFFFFF;
    }

    /** The cover's average colour, colourful pixels counting more, as a dark shade that white text reads on. */
    public static int backdrop(BufferedImage b) {
        int avg = ACCENT;
        if (b != null) {
            double r = 0, g = 0, bl = 0, w = 0;
            for (int y = 0; y < 24; y++) for (int x = 0; x < 24; x++) {
                int c = b.getRGB((int) ((x + 0.5) * b.getWidth() / 24), (int) ((y + 0.5) * b.getHeight() / 24));
                int cr = c >> 16 & 0xFF, cg = c >> 8 & 0xFF, cb = c & 0xFF;
                int max = Math.max(cr, Math.max(cg, cb)), min = Math.min(cr, Math.min(cg, cb));
                double k = 0.08 + (max == 0 ? 0 : (max - min) / (double) max) * max / 255.0;
                r += cr * k;
                g += cg * k;
                bl += cb * k;
                w += k;
            }
            avg = 0xFF000000 | (int) (r / w) << 16 | (int) (g / w) << 8 | (int) (bl / w);
        }
        float[] h = Color.RGBtoHSB(avg >> 16 & 0xFF, avg >> 8 & 0xFF, avg & 0xFF, null);
        return mix(Color.HSBtoRGB(h[0], Math.min(0.62f, h[1]), 0.30f), BG, 0.12f);
    }

    private static final Map<Integer, Color> colors = new HashMap<>();

    public static Color c(int argb) {
        if (colors.size() > 4000) colors.clear();
        return colors.computeIfAbsent(argb, k -> new Color(k, true));
    }

    // ------------------------------------------------------------------ fonts

    private static final Map<String, Font> fonts = new HashMap<>();

    /** Windows' Traditional Chinese interface font; characters it lacks (Hangul, rare kanji) come from the system's others. */
    public static Font font(float size, boolean bold) {
        return fonts.computeIfAbsent(size + "/" + bold, k -> {
            Font f = new Font("Microsoft JhengHei UI", bold ? Font.BOLD : Font.PLAIN, Math.max(1, (int) size));
            try {
                f = sun.font.FontUtilities.getCompositeFontUIResource(f);
            } catch (RuntimeException | LinkageError ignored) {
            }
            return f.deriveFont(size);
        });
    }

    // ------------------------------------------------------------------ drawing

    public static Graphics2D g(Graphics g) {
        Graphics2D d = (Graphics2D) g;
        d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        d.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        d.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        d.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return d;
    }

    public static void round(Graphics2D g, int color, double x, double y, double w, double h, double r) {
        g.setColor(c(color));
        g.fill(new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2));
    }

    /** Draws s with its left end, middle or right end (align 0, 0.5, 1) at x, and the letters centred on y. */
    public static void text(Graphics2D g, String s, Font f, int color, double x, double y, double align) {
        g.setFont(f);
        FontMetrics m = g.getFontMetrics();
        g.setColor(c(color));
        g.drawString(s, (float) (x - m.stringWidth(s) * align), (float) (y + (m.getAscent() - m.getDescent()) / 2.0));
    }

    /** s, cut off with … where it gets wider than w. */
    public static String clip(FontMetrics m, String s, double w) {
        if (s.length() > 400) s = s.substring(0, 400);
        if (m.stringWidth(s) <= w) return s;
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (m.stringWidth(s.substring(0, mid) + "…") <= w) lo = mid;
            else hi = mid - 1;
        }
        if (lo > 0 && Character.isHighSurrogate(s.charAt(lo - 1))) lo--;
        return s.substring(0, lo).trim() + "…";
    }

    /** Fills a w × h box with the picture (cut to fit), with round corners; without one, a note on a dark square. */
    public static void cover(Graphics2D g, BufferedImage b, double x, double y, double w, double h, double r) {
        Shape box = new RoundRectangle2D.Double(x, y, w, h, r * 2, r * 2);
        if (b == null) {
            g.setColor(c(CARD_HI));
            g.fill(box);
            double s = Math.min(w, h) * 0.42;
            Icons.draw(g, "note", TEXT3, x + (w - s) / 2, y + (h - s) / 2, s);
            return;
        }
        double k = Math.max(w / b.getWidth(), h / b.getHeight()), iw = b.getWidth() * k, ih = b.getHeight() * k;
        java.awt.Paint old = g.getPaint();
        g.setPaint(new java.awt.TexturePaint(b, new java.awt.geom.Rectangle2D.Double(x + (w - iw) / 2, y + (h - ih) / 2, iw, ih)));
        g.fill(box);
        g.setPaint(old);
    }

    /** A good small version for the screen's pixels: plain scaling from a big picture looks rough. */
    public static BufferedImage shrink(BufferedImage b, int side) {
        if (b == null) return null;
        int cut = Math.min(b.getWidth(), b.getHeight()), x0 = (b.getWidth() - cut) / 2, y0 = (b.getHeight() - cut) / 2;
        BufferedImage cur = b.getSubimage(x0, y0, cut, cut);
        int s = cut;
        while (s > side) {
            int n = Math.max(side, s / 2);
            BufferedImage t = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = g(t.createGraphics());
            g.drawImage(cur, 0, 0, n, n, null);
            g.dispose();
            cur = t;
            s = n;
        }
        return cur;
    }

    public static BasicStroke stroke(float w) {
        return new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    }

    public static String time(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        if (s >= 3600) return String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        return String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }
}
