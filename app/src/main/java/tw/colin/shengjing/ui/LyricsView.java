package tw.colin.shengjing.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.OverScroller;

import java.util.HashMap;
import java.util.List;

import tw.colin.floatlyrics.core.Lyrics;

/**
 * Scrolling synced lyrics: the current line in the main colour near the upper middle, with romaji and translation
 * under each line. With word timing (逐字) the current line fills word by word. Tap a line to jump there;
 * drag to look around (it returns to the current line after a few seconds).
 */
public final class LyricsView extends View {
    public interface OnLineTap {
        void onLineTap(long timeMs);
    }

    private static final long MANUAL_MS = 3500;

    private final TextPaint main = new TextPaint(Paint.ANTI_ALIAS_FLAG), sub = new TextPaint(Paint.ANTI_ALIAS_FLAG),
            roma = new TextPaint(Paint.ANTI_ALIAS_FLAG), msg = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fadeTop = new Paint(), fadeBottom = new Paint();
    private final float fadeHeight;
    private final GestureDetector gestures;
    private final OverScroller fling;

    private Lyrics lyrics;
    private boolean showTrans = true, showRoma = true, words = true;
    private String message = "";
    private StaticLayout[] lay, layTrans, layRoma;
    private float[] top, height;
    private float total;
    private int layoutWidth = -1;
    private int current = -1;
    private long time;
    private float fill = -1f;
    private float scrollY;
    private boolean manual, snap = true;
    private long lastFrame;
    private float downX, downY;
    private int claim;                 // this touch: 0 undecided, 1 ours (vertical), -1 the pager's (sideways)
    private final int slop;
    private long lastTouch;
    private boolean resumePending;
    private final Runnable resumeCheck = new Runnable() {
        @Override public void run() {
            resumePending = false;
            if (manual) invalidate();
        }
    };
    private OnLineTap tapListener;
    private final float gap, subGap;

    public LyricsView(Context c) {
        super(c);
        main.setTextSize(Ui.sp(c, 21));
        main.setColor(Ui.TEXT2);
        sub.setTextSize(Ui.sp(c, 15));
        sub.setColor(Ui.TEXT3);
        roma.setTextSize(Ui.sp(c, 12));
        roma.setColor(Ui.TEXT3);
        slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
        msg.setTextSize(Ui.sp(c, 15));
        msg.setColor(Ui.TEXT2);
        msg.setTextAlign(Paint.Align.CENTER);
        gap = Ui.dp(c, 22);
        subGap = Ui.dp(c, 4);
        fadeHeight = Ui.dp(c, 36);
        PorterDuffXfermode mask = new PorterDuffXfermode(PorterDuff.Mode.DST_IN);
        fadeTop.setXfermode(mask);
        fadeBottom.setXfermode(mask);
        fadeTop.setShader(new LinearGradient(0, 0, 0, fadeHeight, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
        fling = new OverScroller(c);
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                fling.forceFinished(true);
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (claim != 1) return true;
                manual = true;
                lastTouch = SystemClock.uptimeMillis();
                scrollY = clampScroll(scrollY + dy);
                invalidate();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (claim != 1) return true;
                manual = true;
                lastTouch = SystemClock.uptimeMillis();
                fling.fling(0, (int) scrollY, 0, (int) -vy, 0, 0, (int) minScroll(), (int) maxScroll());
                postInvalidateOnAnimation();
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                int i = lineAt(e.getY() + scrollY);
                if (i >= 0 && tapListener != null && lyrics != null) {
                    manual = false;
                    tapListener.onLineTap(lyrics.lines.get(i).time);
                    performClick();
                }
                return true;
            }
        });
    }

    public void setOnLineTap(OnLineTap l) {
        tapListener = l;
    }

    public void setLyrics(Lyrics l, boolean showTrans, boolean showRoma, boolean words) {
        boolean same = l == lyrics && showTrans == this.showTrans && showRoma == this.showRoma;
        lyrics = l;
        this.showTrans = showTrans;
        this.showRoma = showRoma;
        this.words = words;
        if (!same) {
            layoutWidth = -1;
            lay = layTrans = layRoma = null;
            top = height = null;
            current = -2;
            snap = true;
            manual = false;
            if (l == null) scrollY = 0;
        }
        fill = words && l != null ? l.wordFraction(current, time) : -1f;
        invalidate();
    }

    public void setMessage(String m) {
        message = m == null ? "" : m;
        invalidate();
    }

    /** Lyric-clock time in ms (position + offset). */
    public void setTime(long t) {
        time = t;
        if (lyrics == null) return;
        int i = lyrics.indexAt(t);
        float nextFill = words ? lyrics.wordFraction(i, t) : -1f;
        if (i != current || nextFill != fill || !settled()) {
            current = i;
            fill = nextFill;
            invalidate();
        }
    }

    private boolean settled() {
        return manual || Math.abs(targetScroll() - scrollY) < 0.5f;
    }

    private void build() {
        int w = getWidth() - getPaddingLeft() - getPaddingRight();
        if (w <= 0 || lyrics == null) return;
        if (w == layoutWidth && lay != null && lay.length == lyrics.lines.size()) return;
        layoutWidth = w;
        List<Lyrics.Line> lines = lyrics.lines;
        int n = lines.size();
        lay = new StaticLayout[n];
        layTrans = new StaticLayout[n];
        layRoma = new StaticLayout[n];
        top = new float[n];
        height = new float[n];
        // Repeated choruses share layout work. Each cache belongs to one paint and one width.
        HashMap<String, StaticLayout> texts = new HashMap<>(), translations = new HashMap<>(), romaji = new HashMap<>();
        float y = 0;
        for (int i = 0; i < n; i++) {
            Lyrics.Line l = lines.get(i);
            String text = l.text == null ? "" : l.text.trim();
            lay[i] = make(texts, text.isEmpty() ? "♪" : text, main, w);
            float h = lay[i].getHeight();
            if (text.isEmpty()) h *= 0.9f;
            if (showRoma && l.roma != null && !l.roma.trim().isEmpty() && !lyrics.repeatsRomaji(i) && !text.isEmpty()) {
                layRoma[i] = make(romaji, l.roma.trim(), roma, w);
                h += subGap + layRoma[i].getHeight();
            }
            if (showTrans && l.trans != null && !l.trans.trim().isEmpty() && !text.isEmpty()) {
                layTrans[i] = make(translations, l.trans.trim(), sub, w);
                h += subGap + layTrans[i].getHeight();
            }
            top[i] = y;
            height[i] = h;
            y += h + gap;
        }
        total = y;
    }

    private static StaticLayout make(HashMap<String, StaticLayout> cache, String s, TextPaint p, int w) {
        StaticLayout layout = cache.get(s);
        if (layout != null) return layout;
        layout = StaticLayout.Builder.obtain(s, 0, s.length(), p, w)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0, 1.08f)
                .setIncludePad(false)
                .build();
        cache.put(s, layout);
        return layout;
    }

    private float anchor() {
        return getHeight() * 0.38f;
    }

    private float targetScroll() {
        if (lay == null || lay.length == 0) return 0;
        int i = Math.max(0, current);
        if (i >= top.length) i = top.length - 1;
        return top[i] + height[i] / 2 - anchor();
    }

    private float minScroll() {
        return -anchor();
    }

    private float maxScroll() {
        return Math.max(minScroll(), total - anchor());
    }

    private float clampScroll(float s) {
        return Math.max(minScroll(), Math.min(maxScroll(), s));
    }

    private int lineAt(float y) {
        if (lay == null) return -1;
        for (int i = 0; i < top.length; i++)
            if (y >= top[i] - gap / 2 && y < top[i] + height[i] + gap / 2) return i;
        return -1;
    }

    /** First line whose bottom reaches the viewport, including a partially visible tall line. */
    private int firstVisible(float y) {
        int lo = 0, hi = top.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (top[mid] + height[mid] < y) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w != ow) layoutWidth = -1;
        if (h != oh) fadeBottom.setShader(new LinearGradient(0, h - fadeHeight, 0, h,
                0xFF000000, 0x00000000, Shader.TileMode.CLAMP));
        snap = true;
        if (lyrics != null) {
            current = lyrics.indexAt(time);
            fill = words ? lyrics.wordFraction(current, time) : -1f;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(resumeCheck);
        resumePending = false;
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (lyrics == null || lyrics.lines.isEmpty()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                claim = 0;
                break;
            case MotionEvent.ACTION_MOVE:
                // Up / down scrolls the lyrics; sideways is left to the pager even when it isn't perfectly level.
                if (claim == 0) {
                    float dx = Math.abs(e.getX() - downX), dy = Math.abs(e.getY() - downY);
                    if (dy > slop && dy > dx) {
                        claim = 1;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    } else if (dx > slop) claim = -1;
                }
                break;
        }
        return gestures.onTouchEvent(e) || super.onTouchEvent(e);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (lyrics == null || lyrics.lines.isEmpty()) {
            if (!message.isEmpty()) c.drawText(message, w / 2f, h * 0.42f, msg);
            lastFrame = 0;
            return;
        }
        build();
        if (lay == null) return;
        long now = SystemClock.uptimeMillis();
        boolean animating = false;
        if (fling.computeScrollOffset()) {
            scrollY = clampScroll(fling.getCurrY());
            animating = true;
        } else if (manual && now - lastTouch > MANUAL_MS) {
            manual = false;
        }
        if (!manual) {
            float t = targetScroll();
            float d = t - scrollY;
            if (snap || Math.abs(d) <= 0.5f) {
                scrollY = t;
                snap = false;
            } else {
                // same speed on 60 and 120 Hz screens
                long dt = lastFrame == 0 ? 16 : Math.max(1, Math.min(48, now - lastFrame));
                scrollY += Math.abs(d) > h * 2 ? d : d * (1 - (float) Math.exp(-dt / 95.0));
                animating = true;
            }
        } else if (!animating && !resumePending) {
            // Only one wake-up, even when word timing keeps changing while the user reads.
            resumePending = postDelayed(resumeCheck, MANUAL_MS + 1 - (now - lastTouch));
        }

        lastFrame = animating ? now : 0;

        int px = getPaddingLeft();
        int layer = c.saveLayer(0, 0, w, h, null);
        c.save();
        c.translate(px, -scrollY);
        for (int i = firstVisible(scrollY - 10); i < lay.length; i++) {
            float y = top[i];
            if (y > scrollY + h + 10) break;
            boolean cur = i == current;
            // lines further from the current one step back, unless someone is reading through them
            float a = cur || manual || current < 0 ? 1f : Math.max(0.42f, 1.02f - 0.17f * Math.abs(i - current));
            int alpha = Math.round(255 * a);
            c.save();
            c.translate(0, y);
            c.save();
            if (cur) c.scale(1.06f, 1.06f, layoutWidth / 2f, lay[i].getHeight() / 2f);
            if (cur && fill >= 0) {
                drawFilled(c, lay[i], main, fill);
            } else {
                main.setColor(cur ? Ui.ACCENT_TEXT : Ui.alpha(Ui.TEXT2, alpha));
                main.setFakeBoldText(cur);
                lay[i].draw(c);
                main.setFakeBoldText(false);
            }
            c.restore();
            float yy = lay[i].getHeight();
            if (layRoma[i] != null) {
                c.save();
                c.translate(0, yy + subGap);
                roma.setColor(cur ? Ui.ACCENT_PALE : Ui.alpha(Ui.TEXT3, alpha));
                layRoma[i].draw(c);
                c.restore();
                yy += subGap + layRoma[i].getHeight();
            }
            if (layTrans[i] != null) {
                c.save();
                c.translate(0, yy + subGap);
                sub.setColor(cur ? Ui.mix(Ui.ACCENT, 0xFFFFFFFF, 0.6f) : Ui.alpha(Ui.TEXT3, alpha));
                layTrans[i].draw(c);
                c.restore();
            }
            c.restore();
        }
        c.restore();

        // soft fade at the top and bottom edges, whatever is behind
        c.drawRect(0, 0, w, fadeHeight, fadeTop);
        c.drawRect(0, h - fadeHeight, w, h, fadeBottom);
        c.restoreToCount(layer);

        // Word filling advances only in setTime(). Only scrolling needs another display frame.
        if (animating) postInvalidateOnAnimation();
    }

    /** Draws a layout with the first frac of its characters in the main colour and the rest in white. */
    static void drawFilled(Canvas c, StaticLayout l, TextPaint main, float frac) {
        main.setFakeBoldText(true);
        main.setColor(Ui.TEXT);
        l.draw(c);
        CharSequence text = l.getText();
        float pos = frac * text.length();
        main.setColor(Ui.ACCENT_TEXT);
        for (int ln = 0; ln < l.getLineCount(); ln++) {
            int s = l.getLineStart(ln), e = l.getLineEnd(ln);
            if (pos <= s) break;
            float lt = l.getLineTop(ln), lb = l.getLineBottom(ln);
            float x;
            if (pos >= e) {
                x = l.getLineRight(ln) + 4;
            } else {
                int k = (int) Math.floor(pos);
                float x0 = l.getPrimaryHorizontal(k);
                float x1 = k + 1 < e ? l.getPrimaryHorizontal(k + 1) : l.getLineRight(ln);
                x = x0 + (x1 - x0) * (pos - k);
            }
            c.save();
            c.clipRect(l.getLineLeft(ln) - 4, lt, x, lb);
            l.draw(c);
            c.restore();
        }
        main.setFakeBoldText(false);
    }
}
