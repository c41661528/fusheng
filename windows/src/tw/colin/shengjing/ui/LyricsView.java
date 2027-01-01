package tw.colin.shengjing.ui;

import java.awt.Cursor;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.util.List;
import java.util.function.LongConsumer;

import javax.swing.JComponent;

import tw.colin.floatlyrics.core.Lyrics;
import tw.colin.floatlyrics.core.WordLyrics;

/**
 * Scrolling synced lyrics: the current line in the main colour above the middle, with romaji and translation under each
 * line; with word timing the current line fills word by word. Click a line to jump there; the wheel looks around, and a few
 * seconds later it returns to the current line.
 */
public final class LyricsView extends JComponent {
    private static final long MANUAL_MS = 3500;
    private static final float GAP = 20, SUB_GAP = 3;

    private Lyrics lyrics;
    private boolean showTrans = true, showRoma = true, words = true;
    private String message = "";
    private TextBlock[] lay, layTrans, layRoma;
    private float[] top, height;
    private float total;
    private int builtFor = -1, current = -1, over = -1;
    private long time;
    private float scroll, wheel;
    private boolean manual, snap = true;
    private long lastFrame, lastTouch;
    private final int background;

    public LyricsView(int background, LongConsumer onLine) {
        this.background = background;
        MouseAdapter m = new MouseAdapter() {
            private int line(MouseEvent e) {
                return lineAt(e.getY() + scroll);
            }

            @Override
            public void mousePressed(MouseEvent e) {
                int i = line(e);
                if (i < 0 || e.getButton() != MouseEvent.BUTTON1) return;
                manual = false;
                onLine.accept(lyrics.lines.get(i).time);
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                hover(line(e));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hover(-1);
            }

            private void hover(int i) {
                if (i == over) return;
                over = i;
                setCursor(Cursor.getPredefinedCursor(i >= 0 ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                repaint();
            }
        };
        addMouseListener(m);
        addMouseMotionListener(m);
        addMouseWheelListener(e -> {
            if (lay == null) return;
            if (!manual) wheel = scroll;
            manual = true;
            lastTouch = now();
            wheel = clamp(wheel + (float) e.getPreciseWheelRotation() * 90);
            repaint();
        });
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    public void setLyrics(Lyrics l, boolean showTrans, boolean showRoma, boolean words) {
        boolean same = l == lyrics && showTrans == this.showTrans && showRoma == this.showRoma;
        if (l != lyrics) manual = false;
        lyrics = l;
        this.showTrans = showTrans;
        this.showRoma = showRoma;
        this.words = words;
        if (!same) {
            builtFor = -1;
            current = -2;
            snap = true;
            over = -1;
            lay = null;
        }
        repaint();
    }

    public void setMessage(String m) {
        if (m.equals(message)) return;
        message = m;
        repaint();
    }

    /** Lyric-clock time in ms (position + offset); call for every frame. */
    public void setTime(long t) {
        boolean moved = t != time;
        time = t;
        if (lyrics == null) return;
        int i = lyrics.indexAt(t);
        boolean filling = moved && words && i >= 0 && lyrics.lines.get(i).wt != null;
        if (manual && now() - lastTouch > MANUAL_MS) manual = false;
        if (i != current || filling || Math.abs((manual ? wheel : target()) - scroll) >= 0.5f) {
            current = i;
            repaint();
        }
    }

    private void build() {
        int w = getWidth() - 36;
        if (w <= 20 || lyrics == null || w == builtFor && lay != null) return;
        builtFor = w;
        float size = Math.max(16, Math.min(25, w / 17f));
        Font main = Ui.font(Math.round(size), true), sub = Ui.font(Math.round(size * 0.72f), false), roma = Ui.font(Math.round(size * 0.62f), false);
        List<Lyrics.Line> lines = lyrics.lines;
        int n = lines.size();
        lay = new TextBlock[n];
        layTrans = new TextBlock[n];
        layRoma = new TextBlock[n];
        top = new float[n];
        height = new float[n];
        float y = 0;
        for (int i = 0; i < n; i++) {
            Lyrics.Line l = lines.get(i);
            String text = l.text == null ? "" : l.text.trim();
            lay[i] = new TextBlock(text.isEmpty() ? "♪" : text, main, w, 0.5, 1.04f);
            float h = lay[i].height;
            if (showRoma && l.roma != null && !l.roma.trim().isEmpty() && !lyrics.repeatsRomaji(i) && !text.isEmpty()) {
                layRoma[i] = new TextBlock(l.roma.trim(), roma, w, 0.5, 1.04f);
                h += SUB_GAP + layRoma[i].height;
            }
            if (showTrans && l.trans != null && !l.trans.trim().isEmpty() && !text.isEmpty()) {
                layTrans[i] = new TextBlock(l.trans.trim(), sub, w, 0.5, 1.04f);
                h += SUB_GAP + layTrans[i].height;
            }
            top[i] = y;
            height[i] = h;
            y += h + GAP;
        }
        total = y;
        snap = true;
    }

    private float anchor() {
        return getHeight() * 0.38f;
    }

    private float target() {
        if (lay == null || lay.length == 0) return 0;
        int i = Math.max(0, Math.min(lay.length - 1, current));
        return top[i] + height[i] / 2 - anchor();
    }

    private float clamp(float s) {
        return Math.max(-anchor(), Math.min(Math.max(-anchor(), total - anchor()), s));
    }

    private int lineAt(float y) {
        if (lay == null) return -1;
        for (int i = 0; i < top.length; i++) if (y >= top[i] - GAP / 2 && y < top[i] + height[i] + GAP / 2) return i;
        return -1;
    }

    @Override
    public void setBounds(int x, int y, int w, int h) {
        if (h != getHeight()) snap = true;
        super.setBounds(x, y, w, h);
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = Ui.g(g0);
        int w = getWidth(), h = getHeight();
        if (lyrics == null || lyrics.lines.isEmpty()) {
            Font f = Ui.font(14, false);
            TextBlock b = new TextBlock(message, f, Math.max(40, w - 40), 0.5, 1.2f);
            b.draw(g, 20, h * 0.4f - b.height / 2, Ui.TEXT2, h);
            return;
        }
        build();
        if (lay == null) return;
        if (current == -2) current = lyrics.indexAt(time);
        long now = now();
        float to = manual ? wheel : target(), d = to - scroll;
        if (snap || Math.abs(d) <= 0.5f) {
            scroll = to;
            snap = false;
            lastFrame = 0;
        } else {
            long dt = lastFrame == 0 ? 16 : Math.max(1, Math.min(48, now - lastFrame));
            scroll += Math.abs(d) > h * 2 && !manual ? d : d * (1 - (float) Math.exp(-dt / (manual ? 60 : 95.0)));
            lastFrame = now;
        }
        for (int i = 0; i < lay.length; i++) {
            float y = top[i] - scroll;
            if (y + height[i] < -10 || y > h + 10) continue;
            boolean cur = i == current;
            float a = cur || manual || current < 0 || i == over ? 1f : Math.max(0.42f, 1.02f - 0.17f * Math.abs(i - current));
            Lyrics.Line line = lyrics.lines.get(i);
            float frac = cur && words ? WordLyrics.fraction(line, time) : -1f;
            AffineTransform old = g.getTransform();
            if (cur) {
                double cx = 18 + builtFor / 2.0, cy = y + lay[i].height / 2;
                g.translate(cx, cy);
                g.scale(1.05, 1.05);
                g.translate(-cx, -cy);
            }
            if (frac >= 0) lay[i].drawFilled(g, 18, y, Ui.ACCENT_TEXT, Ui.TEXT, frac);
            else lay[i].draw(g, 18, y, cur ? Ui.ACCENT_TEXT : Ui.mix(background, i == over ? Ui.TEXT : Ui.TEXT2, a), lay[i].height);
            g.setTransform(old);
            float yy = y + lay[i].height;
            if (layRoma[i] != null) {
                layRoma[i].draw(g, 18, yy + SUB_GAP, cur ? Ui.ACCENT_PALE : Ui.mix(background, Ui.TEXT3, a), layRoma[i].height);
                yy += SUB_GAP + layRoma[i].height;
            }
            if (layTrans[i] != null)
                layTrans[i].draw(g, 18, yy + SUB_GAP, cur ? Ui.mix(Ui.ACCENT, 0xFFFFFFFF, 0.6f) : Ui.mix(background, Ui.TEXT2, a * 0.8f), layTrans[i].height);
        }
        int f = 36;
        g.setPaint(new GradientPaint(0, 0, Ui.c(background), 0, f, Ui.c(Ui.alpha(background, 0))));
        g.fillRect(0, 0, w, f);
        g.setPaint(new GradientPaint(0, h - f, Ui.c(Ui.alpha(background, 0)), 0, h, Ui.c(background)));
        g.fillRect(0, h - f, w, f);
    }
}
