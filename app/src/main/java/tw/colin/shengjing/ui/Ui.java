package tw.colin.shengjing.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colours of the dark theme (after the desktop player), and small view-building helpers. */
public final class Ui {
    public static final int BG = 0xFF14121B;
    public static final int PANEL = 0xFF1C1A26;
    public static final int CARD = 0xFF242130;
    public static final int CARD_HI = 0xFF2B2740;
    public static final int BORDER = 0xFF2E2A3C;
    /** Bottom navigation, and the one raised surface that charts sit on. */
    public static final int NAV = 0xFF191721;
    public static final int CHART = 0xFF1A1823;
    /** Default main colour (the desktop app's purple). */
    public static final int DEFAULT_ACCENT = 0xFF8B7CF6;
    // Main colour and its shades: set by applyTheme from the user's choice.
    public static int ACCENT = DEFAULT_ACCENT;
    public static int ACCENT_DIM = 0xFF5B4DC4;      // selected tab / filled pill
    public static int ACCENT_SOFT = 0x338B7CF6;
    public static int ACCENT_LIGHT = 0xFFD9D3FF;    // highlighted text on dark
    public static int ACCENT_PALE = 0xFFB9B0F0;     // badge / current romaji
    /** The main colour for text and thin icons: lightened when the chosen colour is too dark to read on the background. */
    public static int ACCENT_TEXT = DEFAULT_ACCENT;
    // Analysis colour (spectrum, spectrogram, phase graph, correlation, sample-rate values)
    public static int GRAPH = DEFAULT_ACCENT;
    public static int GRAPH_LIGHT = 0xFFB3A8FF;
    public static int GRAPH_DIM = 0xFF5B4DC4;
    public static final int TEXT = 0xFFECEAF4;
    public static final int TEXT2 = 0xFFA6A2B8;
    public static final int TEXT3 = 0xFF6F6A82;
    public static final int GRID = 0xFF2A2638;
    public static final int NEG = 0xFFE8708A;
    public static int SEL_BG = 0xFF2A2445;
    public static int SEL_BORDER = 0xFF4B3F86;

    private Ui() {}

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
        ACCENT_SOFT = alpha(accent, 0x33);
        ACCENT_LIGHT = mix(accent, 0xFFFFFFFF, 0.7f);
        ACCENT_PALE = mix(accent, 0xFFFFFFFF, 0.45f);
        ACCENT_TEXT = readable(accent);
        SEL_BG = mix(accent, PANEL, 0.82f);
        SEL_BORDER = mix(accent, PANEL, 0.5f);
        GRAPH = readable(graph);
        GRAPH_LIGHT = mix(GRAPH, 0xFFFFFFFF, 0.4f);
        GRAPH_DIM = mix(graph, 0xFF000000, 0.32f);
    }

    /** Relative luminance, 0..1 (WCAG). */
    public static double luminance(int c) {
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

    /** Text that reads on top of a filled colour: dark on light colours, white otherwise. */
    public static int onColor(int c) {
        double l = 0.2126 * ((c >> 16) & 0xFF) + 0.7152 * ((c >> 8) & 0xFF) + 0.0722 * (c & 0xFF);
        return l > 170 ? 0xFF14121B : 0xFFFFFFFF;
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    public static float sp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, c.getResources().getDisplayMetrics());
    }

    public static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable round(int color, float radiusPx, int strokeColor, int strokePx) {
        GradientDrawable d = round(color, radiusPx);
        d.setStroke(strokePx, strokeColor);
        return d;
    }

    public static Drawable ripple(Drawable content, float radiusPx) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, round(0xFFFFFFFF, radiusPx));
    }

    public static TextView text(Context c, String s, float sizeSp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    public static TextView bold(Context c, String s, float sizeSp, int color) {
        TextView t = text(c, s, sizeSp, color);
        t.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        return t;
    }

    /** Icon-only button with a round ripple; desc is what screen readers say. */
    public static ImageButton iconButton(Context c, int res, String desc, int color) {
        ImageButton b = new ImageButton(c);
        b.setImageResource(res);
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setImageTintList(ColorStateList.valueOf(color));
        b.setContentDescription(desc);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        return b;
    }

    public static ImageView icon(Context c, int res, int color) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setImageTintList(ColorStateList.valueOf(color));
        return v;
    }

    /** Rounded text button. Filled = the main action (main colour); otherwise a quiet dark one. */
    public static TextView button(Context c, String s, boolean filled) {
        TextView t = text(c, s, 14, filled ? onColor(ACCENT) : TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setMinHeight(dp(c, 42));
        t.setPadding(dp(c, 18), dp(c, 8), dp(c, 18), dp(c, 8));
        t.setBackground(ripple(round(filled ? ACCENT : CARD_HI, dp(c, 21)), dp(c, 21)));
        return t;
    }

    /** Shrinks the text a little rather than cutting it off when the space is tight. */
    public static void fit(TextView t, int minSp, int maxSp) {
        t.setSingleLine(false);
        t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, TypedValue.COMPLEX_UNIT_SP);
    }

    /** Puts an icon before a button's text. */
    public static void leadIcon(TextView t, int res, int color) {
        Drawable d = t.getContext().getDrawable(res).mutate();
        int s = dp(t.getContext(), 19);
        d.setBounds(0, 0, s, s);
        d.setTint(color);
        t.setCompoundDrawables(d, null, null, null);
        t.setCompoundDrawablePadding(dp(t.getContext(), 7));
    }

    /** Full-width touch feedback for list rows. */
    public static Drawable rowRipple() {
        return new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, new android.graphics.drawable.ColorDrawable(0xFFFFFFFF));
    }

    public static void roundCorners(View v, final float radiusPx) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        v.setClipToOutline(true);
    }

    /** Sets text only when it changed, so 30-times-a-second updates don't re-layout the page. */
    public static void setText(TextView t, CharSequence s) {
        if (!TextUtils.equals(t.getText(), s)) t.setText(s);
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams p, int l, int t, int r, int b) {
        p.setMargins(l, t, r, b);
        return p;
    }

    public static View space(Context c, int wPx, int hPx) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(wPx, hPx));
        return v;
    }

    /** Section heading with something small (a hint or a switch) at the right end. */
    public static LinearLayout header(Context c, String title, View right) {
        LinearLayout r = row(c);
        TextView t = bold(c, title, 16, TEXT);
        r.addView(t, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (right != null) r.addView(right);
        return r;
    }

    /** A number under its label, no box around it: 採樣率 / 96 kHz. */
    public static final class Stat {
        public final LinearLayout view;
        public final TextView label, value;

        public Stat(Context c, String label) {
            view = new LinearLayout(c);
            view.setOrientation(LinearLayout.VERTICAL);
            this.label = text(c, label, 12, TEXT2);
            this.label.setSingleLine(true);
            this.label.setEllipsize(TextUtils.TruncateAt.END);
            this.value = bold(c, "—", 19, GRAPH_LIGHT);
            this.value.setMaxLines(1);
            this.value.setAutoSizeTextTypeUniformWithConfiguration(11, 19, 1, TypedValue.COMPLEX_UNIT_SP);
            view.addView(this.label);
            view.addView(this.value, margins(lp(-1, Math.round(sp(c, 26))), 0, dp(c, 3), 0, 0));
        }
    }

    /** Row of equally wide numbers. */
    public static LinearLayout statRow(Context c, Stat... cells) {
        LinearLayout r = row(c);
        r.setGravity(Gravity.TOP);
        for (int i = 0; i < cells.length; i++) {
            LinearLayout.LayoutParams p = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) p.leftMargin = dp(c, 12);
            r.addView(cells[i].view, p);
        }
        return r;
    }

    public static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        long m = s / 60;
        StringBuilder out = new StringBuilder(8);
        if (m >= 60) {
            out.append(m / 60).append(':');
            m %= 60;
            if (m < 10) out.append('0');
        }
        out.append(m).append(':');
        if (s % 60 < 10) out.append('0');
        return out.append(s % 60).toString();
    }
}
