package tw.colin.shengjing.ui;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.geom.Rectangle2D;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Text broken into lines that fit a width, which also knows where each character is, for filling it word by word. */
final class TextBlock {
    private static final FontRenderContext FRC = new FontRenderContext(null, true, true);

    private static final class Row {
        int start, end;
        String text;
        float x, width;
        float[] edge;        // x of every character's left side, and the last one's right side
    }

    final int width;
    final float height;
    private final Font font;
    private final List<Row> rows = new ArrayList<>();
    private final float rowHeight, ascent;
    private final int length;

    TextBlock(String s, Font f, int width, double align, float spacing) {
        this.width = width;
        font = f;
        length = s.length();
        java.awt.font.LineMetrics m = f.getLineMetrics("漢gÅ", FRC);
        ascent = m.getAscent();
        rowHeight = (m.getAscent() + m.getDescent()) * spacing;
        BreakIterator it = BreakIterator.getLineInstance(Locale.TRADITIONAL_CHINESE);
        int at = 0;
        for (String para : s.split("\n", -1)) {
            it.setText(para);
            int from = 0;
            do {
                int to = from, last = from;
                for (int b = it.following(Math.min(from, Math.max(0, para.length() - 1))); b != BreakIterator.DONE; b = it.next()) {
                    if (b <= from) continue;
                    if (measure(para.substring(from, b).stripTrailing()) > width) break;
                    last = b;
                    if (b >= para.length()) break;
                }
                to = last;
                if (to == from && from < para.length()) {                    // one word wider than the line
                    to = from + 1;
                    while (to < para.length() && measure(para.substring(from, to + 1)) <= width) to++;
                    if (to < para.length() && Character.isLowSurrogate(para.charAt(to)) && to - 1 > from) to--;
                }
                Row r = new Row();
                r.start = at + from;
                r.end = at + to;
                r.text = para.substring(from, to).stripTrailing();
                r.width = measure(r.text);
                r.x = (float) ((width - r.width) * align);
                rows.add(r);
                from = to;
            } while (from < para.length());
            at += para.length() + 1;
        }
        height = rows.size() * rowHeight;
    }

    private float measure(String s) {
        return s.isEmpty() ? 0 : (float) font.getStringBounds(s, FRC).getWidth();
    }

    void draw(Graphics2D g, float x, float y, int color, float maxHeight) {
        g.setFont(font);
        g.setColor(Ui.c(color));
        float top = y;
        for (Row r : rows) {
            if (top + rowHeight > y + maxHeight + 2) return;
            g.drawString(r.text, x + r.x, top + ascent);
            top += rowHeight;
        }
    }

    /** The first frac of the characters in one colour, the rest in another. */
    void drawFilled(Graphics2D g, float x, float y, int filled, int rest, float frac) {
        float pos = frac * length, top = y;
        g.setFont(font);
        for (Row r : rows) {
            float cut;
            if (pos >= r.end) cut = r.width + 4;
            else if (pos <= r.start) cut = -4;
            else {
                if (r.edge == null) {
                    r.edge = new float[r.text.length() + 1];
                    for (int i = 1; i < r.edge.length; i++) r.edge[i] = measure(r.text.substring(0, i));
                }
                int k = Math.min((int) pos - r.start, r.text.length());
                float a = r.edge[k], b = k + 1 < r.edge.length ? r.edge[k + 1] : r.width;
                cut = a + (b - a) * (pos - (int) pos);
            }
            Shape old = g.getClip();
            float x0 = x + r.x;
            if (cut > -4) {
                g.clip(new Rectangle2D.Float(x0 - 4, top - 2, cut + 4, rowHeight + 4));
                g.setColor(Ui.c(filled));
                g.drawString(r.text, x0, top + ascent);
                g.setClip(old);
            }
            if (cut < r.width + 4) {
                g.clip(new Rectangle2D.Float(x0 + cut, top - 2, r.width - cut + 8, rowHeight + 4));
                g.setColor(Ui.c(rest));
                g.drawString(r.text, x0, top + ascent);
                g.setClip(old);
            }
            top += rowHeight;
        }
    }
}
