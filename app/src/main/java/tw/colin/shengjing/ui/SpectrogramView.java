package tw.colin.shengjing.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;

import tw.colin.shengjing.analysis.LiveAnalyzer;

/** Scrolling spectrogram of the last ~30 s: time across (now at the right), frequency up. */
public final class SpectrogramView extends View {
    private static final float LO = -100f, HI = -20f;
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG), grid = new Paint(), bg = new Paint(),
            bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final int[] palette = new int[256];
    private Bitmap bmp;             // GRAM_COLS x GRAM_ROWS, column (count % COLS) is the newest written
    private long drawnCount = -1;
    private int rate = 48000;
    private static final int BATCH = 32;
    private static final String[] TIMES = {"-30 s", "-20 s", "-10 s", "現在"};
    private final int[] pixels = new int[BATCH * LiveAnalyzer.GRAM_ROWS];
    private final float[][] pending = new float[LiveAnalyzer.GRAM_COLS][];
    private final Rect src = new Rect();
    private final RectF dst = new RectF();

    public SpectrogramView(Context c) {
        super(c);
        label.setColor(Ui.TEXT2);
        label.setTextSize(Ui.sp(c, 11));
        grid.setColor(0x40FFFFFF);
        bg.setColor(Ui.CHART);
        for (int i = 0; i < 256; i++) palette[i] = colour(i / 255f);
    }

    /** Dark background → deep shade → the analysis colour → its pale tint → near white. */
    private static int colour(float t) {
        int g = Ui.GRAPH;
        int[] c = {Ui.CHART, Ui.mix(g, Ui.CHART, 0.72f), Ui.mix(g, 0xFF000000, 0.1f), Ui.mix(g, 0xFFFFFFFF, 0.35f), 0xFFF4F2FF};
        float[] at = {0, 0.35f, 0.65f, 0.85f, 1};
        for (int i = 1; i < at.length; i++) {
            if (t <= at[i]) return Ui.mix(c[i - 1], c[i], (t - at[i - 1]) / (at[i] - at[i - 1]));
        }
        return c[c.length - 1];
    }

    /** Pull any new columns from the analyzer's history. */
    public void update(LiveAnalyzer.Gram g) {
        if (bmp == null) {
            bmp = Bitmap.createBitmap(LiveAnalyzer.GRAM_COLS, LiveAnalyzer.GRAM_ROWS, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(palette[0]);
        }
        // The analyzer publishes immutable columns. Snapshot just the references under
        // its lock, then colour and upload contiguous tiles outside the critical section.
        int cols = LiveAnalyzer.GRAM_COLS, rows = LiveAnalyzer.GRAM_ROWS;
        long from, end;
        synchronized (g) {
            rate = g.rate > 0 ? g.rate : rate;
            end = g.count;
            from = Math.max(drawnCount + 1, end - cols);
            for (long k = from; k < end; k++) {
                int x = (int) (k % cols);
                pending[x] = g.cols[x];
            }
        }
        boolean changed = false;
        while (from < end) {
            int x = (int) (from % cols);
            if (pending[x] == null) {
                from++;
                continue;
            }
            int limit = (int) Math.min(end - from, Math.min(BATCH, cols - x));
            int width = 1;
            while (width < limit && pending[x + width] != null) width++;
            for (int i = 0; i < width; i++) {
                float[] col = pending[x + i];
                pending[x + i] = null;
                for (int r = 0; r < rows; r++) {
                    float t = (col[r] - LO) / (HI - LO);
                    int idx = (int) (Math.max(0, Math.min(1, t)) * 255);
                    pixels[(rows - 1 - r) * width + i] = palette[idx];
                }
            }
            bmp.setPixels(pixels, 0, width, x, 0, width, rows);
            from += width;
            changed = true;
        }
        drawnCount = end - 1;
        if (changed) invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        c.drawRoundRect(0, 0, w, h, Ui.dp(getContext(), 10), Ui.dp(getContext(), 10), bg);
        float left = Ui.dp(getContext(), 30), right = w - Ui.dp(getContext(), 10);
        float top = Ui.dp(getContext(), 22), bottom = h - Ui.dp(getContext(), 22);
        label.setTextAlign(Paint.Align.LEFT);
        c.drawText("kHz", Ui.dp(getContext(), 8), Ui.dp(getContext(), 14), label);
        if (bmp != null) {
            int cols = LiveAnalyzer.GRAM_COLS;
            int newest = (int) ((drawnCount + 1) % cols);     // oldest column sits right after the newest
            float split = (cols - newest) / (float) cols;
            float xs = left + (right - left) * split;
            src.set(newest, 0, cols, bmp.getHeight());
            dst.set(left, top, xs, bottom);
            c.drawBitmap(bmp, src, dst, bmpPaint);
            if (newest > 0) {
                src.set(0, 0, newest, bmp.getHeight());
                dst.set(xs, top, right, bottom);
                c.drawBitmap(bmp, src, dst, bmpPaint);
            }
        }
        float nyq = rate / 2f;
        float step = nyq > 30000 ? 10 : 5;
        label.setTextAlign(Paint.Align.RIGHT);
        for (float k = 0; k * 1000 <= nyq; k += step) {
            float y = bottom - (bottom - top) * (k * 1000 / nyq);
            c.drawText(String.valueOf((int) k), left - Ui.dp(getContext(), 5), y + label.getTextSize() * 0.35f, label);
        }
        label.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < 4; i++) {
            float x = left + (right - left) * i / 3f;
            if (i == 0) label.setTextAlign(Paint.Align.LEFT);
            else if (i == 3) label.setTextAlign(Paint.Align.RIGHT);
            else label.setTextAlign(Paint.Align.CENTER);
            c.drawText(TIMES[i], x, bottom + label.getTextSize() * 1.4f, label);
        }
    }
}
