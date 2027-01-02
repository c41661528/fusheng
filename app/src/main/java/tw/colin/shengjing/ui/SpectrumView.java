package tw.colin.shengjing.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/** Live spectrum, linear 0..Nyquist across, −100..0 dB up, like the desktop app's 即時頻譜. */
public final class SpectrumView extends View {
    public static final float MIN_DB = -100f;
    private final Paint grid = new Paint(), label = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            fill = new Paint(Paint.ANTI_ALIAS_FLAG), bg = new Paint();
    private float[] shown;
    private int rate = 48000;
    private final Path path = new Path(), area = new Path();

    public SpectrumView(Context c) {
        super(c);
        grid.setColor(Ui.GRID);
        label.setColor(Ui.TEXT2);
        label.setTextSize(Ui.sp(c, 11));
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(Ui.dp(c, 1.2f));
        line.setColor(Ui.GRAPH_LIGHT);
        bg.setColor(Ui.CHART);
    }

    public void setData(float[] db, int rate) {
        if (db == null) return;
        if (shown == null || shown.length != db.length) shown = db.clone();
        else for (int i = 0; i < db.length; i++)                  // fast attack, slow release
            shown[i] = db[i] > shown[i] ? db[i] : shown[i] + (db[i] - shown[i]) * 0.35f;
        this.rate = rate > 0 ? rate : 48000;
        invalidate();
    }

    public void clear() {
        shown = null;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        float top = Ui.dp(getContext(), 22);
        fill.setShader(new LinearGradient(0, top, 0, h - top,
                Ui.alpha(Ui.GRAPH, 0x99), Ui.alpha(Ui.GRAPH, 0x10), Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        c.drawRoundRect(0, 0, w, h, Ui.dp(getContext(), 10), Ui.dp(getContext(), 10), bg);
        float left = Ui.dp(getContext(), 36), right = w - Ui.dp(getContext(), 10);
        float top = Ui.dp(getContext(), 22), bottom = h - Ui.dp(getContext(), 22);
        label.setTextAlign(Paint.Align.LEFT);
        c.drawText("dB", Ui.dp(getContext(), 8), Ui.dp(getContext(), 14), label);
        label.setTextAlign(Paint.Align.RIGHT);
        for (int d = 0; d >= MIN_DB; d -= 20) {
            float y = top + (bottom - top) * (d / MIN_DB);
            c.drawRect(left, y, right, y + 1, grid);
            c.drawText(String.valueOf(d), left - Ui.dp(getContext(), 6), y + label.getTextSize() * 0.35f, label);
        }
        float nyq = rate / 2f;
        float stepK = nyq > 30000 ? 10 : 5;
        label.setTextAlign(Paint.Align.CENTER);
        for (float k = 0; k * 1000 <= nyq + 1; k += stepK) {
            float x = left + (right - left) * (k * 1000 / nyq);
            c.drawRect(x, top, x + 1, bottom, grid);
            c.drawText(k == 0 ? "0" : String.valueOf((int) k), x, bottom + label.getTextSize() * 1.4f, label);
        }
        label.setTextAlign(Paint.Align.RIGHT);
        c.drawText("kHz", right, bottom + label.getTextSize() * 1.4f, label);
        if (shown == null) return;
        int n = shown.length;
        path.reset();
        area.reset();
        area.moveTo(left, bottom);
        for (int i = 0; i < n; i++) {
            float x = left + (right - left) * i / (n - 1f);
            float v = Math.max(MIN_DB, Math.min(0, shown[i]));
            float y = top + (bottom - top) * (v / MIN_DB);
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
            area.lineTo(x, y);
        }
        area.lineTo(right, bottom);
        area.close();
        c.drawPath(area, fill);
        c.drawPath(path, line);
    }
}
