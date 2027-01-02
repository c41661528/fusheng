package tw.colin.shengjing.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

import java.util.List;

import tw.colin.floatlyrics.core.Lyrics;

/**
 * The line being sung, under the cover: up to two rows, filled word by word when there is word timing, with its
 * translation (or the next line) below. Tap it for the full lyrics.
 */
public final class LyricPeek extends View {
    private final TextPaint main = new TextPaint(Paint.ANTI_ALIAS_FLAG), sub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final float gap;
    private Lyrics lyrics;
    private boolean showTrans = true, words = true;
    private String message = "";
    private int current = -2, laidFor = -3, laidWidth;
    private StaticLayout big, small;
    private long time, changedAt;
    private float fill = -1f;

    public LyricPeek(Context c) {
        super(c);
        main.setTextSize(Ui.sp(c, 17));
        sub.setTextSize(Ui.sp(c, 14));
        gap = Ui.dp(c, 5);
    }

    public void setLyrics(Lyrics l, boolean showTrans, boolean words, String message) {
        if (l != lyrics || showTrans != this.showTrans) {
            laidFor = -3;
            current = -2;
        }
        lyrics = l;
        this.showTrans = showTrans;
        this.words = words;
        fill = words && l != null ? l.wordFraction(current, time) : -1f;
        this.message = message == null ? "" : message;
        invalidate();
    }

    public void setTime(long t) {
        time = t;
        if (lyrics == null || lyrics.lines.isEmpty()) return;
        int i = lyrics.indexAt(t);
        float nextFill = words ? lyrics.wordFraction(i, t) : -1f;
        if (i == current && nextFill == fill) return;
        if (i != current && current != -2) changedAt = SystemClock.uptimeMillis();
        current = i;
        fill = nextFill;
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        float m = main.getFontSpacing() * 2, s = sub.getFontSpacing();
        setMeasuredDimension(MeasureSpec.getSize(w), Math.round(m * 1.02f + gap + s) + Ui.dp(getContext(), 2));
    }

    private static StaticLayout make(String s, TextPaint p, int w, int rows) {
        return StaticLayout.Builder.obtain(s, 0, s.length(), p, w).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false).setMaxLines(rows).setEllipsize(TextUtils.TruncateAt.END).setEllipsizedWidth(w).build();
    }

    private static String textOf(Lyrics.Line l) {
        return l.text == null ? "" : l.text.trim();
    }

    private void build() {
        int w = getWidth();
        if (laidFor == current && laidWidth == w && big != null) return;
        laidFor = current;
        laidWidth = w;
        List<Lyrics.Line> lines = lyrics.lines;
        int i = Math.max(0, Math.min(lines.size() - 1, current));
        Lyrics.Line l = lines.get(i);
        String t = textOf(l);
        big = make(t.isEmpty() ? "♪" : t, main, w, 2);
        String below = showTrans && l.trans != null && !t.isEmpty() ? l.trans.trim() : "";
        for (int k = i + 1; below.isEmpty() && k < lines.size() && k < i + 3; k++) below = textOf(lines.get(k));
        small = below.isEmpty() ? null : make(below, sub, w, big.getLineCount() > 1 ? 1 : 2);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (lyrics == null || lyrics.lines.isEmpty()) {
            if (message.isEmpty()) return;
            sub.setColor(Ui.TEXT2);
            c.drawText(message, 0, -sub.ascent(), sub);
            return;
        }
        build();
        float k = Math.min(1f, (SystemClock.uptimeMillis() - changedAt) / 200f);
        k = 1 - (1 - k) * (1 - k);
        boolean started = current >= 0;
        c.save();
        c.translate(0, (1 - k) * Ui.dp(getContext(), 8));
        int alpha = Math.round(255 * k);
        if (fill >= 0 && k >= 1) {
            LyricsView.drawFilled(c, big, main, fill);
        } else {
            main.setFakeBoldText(true);
            main.setColor(Ui.alpha(!started ? Ui.TEXT2 : fill >= 0 ? Ui.TEXT : Ui.ACCENT_TEXT, alpha));
            big.draw(c);
            main.setFakeBoldText(false);
        }
        if (small != null) {
            c.translate(0, big.getHeight() + gap);
            sub.setColor(Ui.alpha(Ui.TEXT2, Math.round(alpha * 0.85f)));
            small.draw(c);
        }
        c.restore();
        if (k < 1) postInvalidateOnAnimation();
    }
}
