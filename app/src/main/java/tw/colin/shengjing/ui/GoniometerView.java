package tw.colin.shengjing.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import tw.colin.shengjing.analysis.StereoMath;

/**
 * Polar phase distribution: top = mono / in phase, left / right = one side only, bottom = anti-phase.
 * The filled shape's radius in each direction shows how much energy points that way.
 */
public final class GoniometerView extends View {
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
            edge = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG),
            dot = new Paint(Paint.ANTI_ALIAS_FLAG), bg = new Paint();
    private final float[] radii = new float[StereoMath.POLAR_BINS];
    private final float[] shown = new float[StereoMath.POLAR_BINS];
    private final float[] px = new float[StereoMath.POLAR_BINS], py = new float[StereoMath.POLAR_BINS];
    private static final float[] SIN = new float[StereoMath.POLAR_BINS], COS = new float[StereoMath.POLAR_BINS];
    static {
        for (int i = 0; i < SIN.length; i++) {
            double a = 2 * Math.PI * i / SIN.length;
            SIN[i] = (float) Math.sin(a);
            COS[i] = (float) Math.cos(a);
        }
    }
    private double[] bins;
    private boolean normalise = true;
    private float zoom = 2f;
    private final Path path = new Path();
    private String empty = "播放時顯示";

    public GoniometerView(Context c) {
        super(c);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Ui.dp(c, 1));
        ring.setColor(Ui.GRID);
        fill.setColor(Ui.alpha(Ui.GRAPH, 0x55));
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Ui.dp(c, 1.5f));
        edge.setColor(Ui.mix(Ui.GRAPH, 0xFFFFFFFF, 0.65f));
        label.setColor(Ui.TEXT2);
        label.setTextSize(Ui.sp(c, 12));
        label.setTextAlign(Paint.Align.CENTER);
        dot.setColor(Ui.GRAPH);
        bg.setColor(Ui.CHART);
    }

    public void setOptions(boolean normalise, float zoom) {
        this.normalise = normalise;
        this.zoom = zoom;
        invalidate();
    }

    public void setBins(double[] b, String emptyText) {
        bins = b;
        empty = emptyText;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        c.drawRoundRect(0, 0, w, h, Ui.dp(getContext(), 10), Ui.dp(getContext(), 10), bg);
        float pad = Ui.dp(getContext(), 26);
        float cx = w / 2, cy = h / 2;
        float R = Math.min(w, h) / 2 - pad;
        for (int i = 1; i <= 4; i++) c.drawCircle(cx, cy, R * i / 4f, ring);
        c.drawLine(cx - R, cy, cx + R, cy, ring);
        c.drawLine(cx, cy - R, cx, cy + R, ring);
        float tsz = label.getTextSize();
        c.drawText("單聲道 / 同相", cx, cy - R - tsz * 0.6f, label);
        c.drawText("反相", cx, cy + R + tsz * 1.3f, label);
        c.drawText("左", cx - R - tsz * 0.9f, cy + tsz * 0.35f, label);
        c.drawText("右", cx + R + tsz * 0.9f, cy + tsz * 0.35f, label);

        double total = 0;
        if (bins != null) for (double b : bins) total += b;
        if (bins == null || total <= 0) {
            c.drawText(empty, cx, cy + R / 2, label);
            return;
        }
        StereoMath.radii(bins, normalise, zoom, radii);
        // light smoothing across neighbouring directions
        int n = radii.length;
        for (int i = 0; i < n; i++)
            shown[i] = 0.25f * radii[(i + n - 1) % n] + 0.5f * radii[i] + 0.25f * radii[(i + 1) % n];
        path.reset();
        for (int i = 0; i < n; i++) {
            float r = Math.max(R * 0.02f, shown[i] * R);
            px[i] = cx + SIN[i] * r;
            py[i] = cy - COS[i] * r;
        }
        path.moveTo(px[0], py[0]);
        for (int i = 0; i < n; i++) {       // Catmull-Rom through the points
            int i0 = (i + n - 1) % n, i1 = i, i2 = (i + 1) % n, i3 = (i + 2) % n;
            float c1x = px[i1] + (px[i2] - px[i0]) / 6f, c1y = py[i1] + (py[i2] - py[i0]) / 6f;
            float c2x = px[i2] - (px[i3] - px[i1]) / 6f, c2y = py[i2] - (py[i3] - py[i1]) / 6f;
            path.cubicTo(c1x, c1y, c2x, c2y, px[i2], py[i2]);
        }
        path.close();
        c.drawPath(path, fill);
        c.drawPath(path, edge);
        double[] md = StereoMath.meanDirection(bins);
        float dr = (float) (md[1] * R);
        c.drawCircle(cx + (float) Math.sin(md[0]) * dr, cy - (float) Math.cos(md[0]) * dr, Ui.dp(getContext(), 4), dot);
    }
}
