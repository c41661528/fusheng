package tw.colin.shengjing.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import tw.colin.shengjing.R;

/** Menu that slides up from the bottom: rows with icons, switches, choices, a stepper, a slider. Drag down to close. */
public final class Sheet {
    public interface OnToggle {
        void onToggle(boolean on);
    }

    public interface OnValue {
        void onValue(int v);
    }

    /** Changes a stepper by dir (-1, 0 = reset, +1) and returns the text to show. */
    public interface Stepper {
        String step(int dir);
    }

    private final Activity a;
    private final Dialog dialog;
    private LinearLayout col;
    private final Frame frame;
    private boolean closing;

    public Sheet(Activity a) {
        this.a = a;
        dialog = new Dialog(a, R.style.Sheet) {
            @Override
            public void onBackPressed() {
                close(null);
            }
        };
        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, dp(12));
        frame = new Frame(a, col);
        dialog.setContentView(frame, new FrameLayout.LayoutParams(-1, -1));
        Window w = dialog.getWindow();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false);
            else w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    private int dp(float v) {
        return Ui.dp(a, v);
    }

    // ------------------------------------------------------------------ rows

    /** Title at the top, with an optional small picture (a cover) and second line. */
    public Sheet title(String title, String sub, View picture) {
        LinearLayout r = Ui.row(a);
        r.setPadding(dp(22), dp(4), dp(22), dp(12));
        if (picture != null) r.addView(picture, Ui.margins(Ui.lp(dp(48), dp(48)), 0, 0, dp(14), 0));
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = Ui.bold(a, title, 17, Ui.TEXT);
        t1.setMaxLines(2);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(t1);
        if (sub != null && !sub.isEmpty()) {
            TextView t2 = Ui.text(a, sub, 13, Ui.TEXT2);
            t2.setMaxLines(2);
            t2.setEllipsize(TextUtils.TruncateAt.END);
            t.addView(t2, Ui.margins(Ui.lp(-2, -2), 0, dp(4), 0, 0));
        }
        r.addView(t, Ui.lp(0, -2, 1));
        col.addView(r, Ui.lp(-1, -2));
        return this;
    }

    /** A place for rows that change while the sheet is open; {@link #fill} puts them there. */
    public LinearLayout part() {
        LinearLayout p = new LinearLayout(a);
        p.setOrientation(LinearLayout.VERTICAL);
        col.addView(p, Ui.lp(-1, -2));
        return p;
    }

    /** rows: adds them to this sheet as usual. */
    public void fill(LinearLayout part, Runnable rows) {
        LinearLayout all = col;
        part.removeAllViews();
        col = part;
        rows.run();
        col = all;
    }

    /** Called once, however the sheet is closed. */
    public Sheet onClose(final Runnable r) {
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface d) {
                r.run();
            }
        });
        return this;
    }

    public Sheet section(String s) {
        TextView t = Ui.text(a, s, 12.5f, Ui.TEXT2);
        t.setPadding(dp(22), dp(14), dp(22), dp(4));
        col.addView(t, Ui.lp(-1, -2));
        return this;
    }

    private LinearLayout row(int icon, String label, String value) {
        LinearLayout r = Ui.row(a);
        r.setMinimumHeight(dp(50));
        r.setPadding(dp(22), dp(6), dp(22), dp(6));
        if (icon != 0) r.addView(Ui.icon(a, icon, Ui.TEXT2), Ui.margins(Ui.lp(dp(22), dp(22)), 0, 0, dp(16), 0));
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(Ui.text(a, label, 15.5f, Ui.TEXT));
        if (value != null && !value.isEmpty()) {
            TextView v = Ui.text(a, value, 12.5f, Ui.TEXT2);
            v.setMaxLines(3);
            v.setLineSpacing(0, 1.15f);
            v.setEllipsize(TextUtils.TruncateAt.END);
            t.addView(v, Ui.margins(Ui.lp(-2, -2), 0, dp(3), 0, 0));
        }
        r.addView(t, Ui.lp(0, -2, 1));
        col.addView(r, Ui.lp(-1, -2));
        return r;
    }

    public Sheet item(int icon, String label, Runnable run) {
        return item(icon, label, null, run);
    }

    /** A row that closes the sheet and then does something. */
    public Sheet item(int icon, String label, String value, final Runnable run) {
        LinearLayout r = row(icon, label, value);
        r.setBackground(Ui.rowRipple());
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                close(run);
            }
        });
        return this;
    }

    /** A row that does something and leaves the sheet open. */
    public Sheet stay(int icon, String label, final Runnable run) {
        LinearLayout r = row(icon, label, null);
        r.setBackground(Ui.rowRipple());
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                run.run();
            }
        });
        return this;
    }

    /** One of several: a tick marks the chosen one. */
    public Sheet choice(String label, boolean on, final Runnable run) {
        return choice(0, label, null, on, run);
    }

    public Sheet choice(int icon, String label, String value, boolean on, final Runnable run) {
        LinearLayout r = row(icon, label, value);
        ((TextView) ((LinearLayout) r.getChildAt(icon == 0 ? 0 : 1)).getChildAt(0)).setTextColor(on ? Ui.ACCENT_TEXT : Ui.TEXT);
        if (on && icon != 0) ((ImageView) r.getChildAt(0)).setImageTintList(ColorStateList.valueOf(Ui.ACCENT_TEXT));
        if (on) {
            ImageView i = Ui.icon(a, R.drawable.ic_check, Ui.ACCENT_TEXT);
            i.setContentDescription("已選");
            r.addView(i, Ui.lp(dp(22), dp(22)));
        }
        r.setBackground(Ui.rowRipple());
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                close(run);
            }
        });
        return this;
    }

    /** A switch; the sheet stays open so several can be set. */
    public Sheet toggle(int icon, String label, String value, boolean on, final OnToggle cb) {
        LinearLayout r = row(icon, label, value);
        final Switch s = new Switch(a);
        s.setChecked(on);
        s.setClickable(false);
        s.setFocusable(false);
        int[][] st = {{android.R.attr.state_checked}, {}};
        s.setThumbTintList(new ColorStateList(st, new int[]{Ui.ACCENT, 0xFFB9B5C8}));
        s.setTrackTintList(new ColorStateList(st, new int[]{Ui.alpha(Ui.ACCENT, 0xFF), 0xFF5A566B}));
        r.addView(s, Ui.margins(Ui.lp(-2, -2), dp(10), 0, 0, 0));
        r.setBackground(Ui.rowRipple());
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                s.toggle();
                cb.onToggle(s.isChecked());
            }
        });
        return this;
    }

    /** label   −  value  ＋ ; tapping the value puts it back to zero. */
    public Sheet stepper(int icon, String label, String minus, String plus, final Stepper cb, String now) {
        LinearLayout r = row(icon, label, null);
        final TextView v = Ui.text(a, now, 14, Ui.TEXT);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        v.setMinWidth(dp(72));
        v.setMinHeight(dp(40));
        v.setBackground(Ui.ripple(Ui.round(0, dp(10)), dp(10)));
        v.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                v.setText(cb.step(0));
            }
        });
        ImageButton m = Ui.iconButton(a, R.drawable.ic_minus, minus, Ui.TEXT), p = Ui.iconButton(a, R.drawable.ic_plus, plus, Ui.TEXT);
        m.setBackground(Ui.ripple(Ui.round(Ui.CARD_HI, dp(20)), dp(20)));
        p.setBackground(Ui.ripple(Ui.round(Ui.CARD_HI, dp(20)), dp(20)));
        m.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                v.setText(cb.step(-1));
            }
        });
        p.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View x) {
                v.setText(cb.step(1));
            }
        });
        r.addView(m, Ui.lp(dp(40), dp(40)));
        r.addView(v, Ui.lp(-2, -2));
        r.addView(p, Ui.lp(dp(40), dp(40)));
        return this;
    }

    public Sheet slider(int icon, String label, int max, int value, final OnValue cb) {
        LinearLayout r = Ui.row(a);
        r.setMinimumHeight(dp(50));
        r.setPadding(dp(22), dp(4), dp(10), dp(4));
        r.addView(Ui.icon(a, icon, Ui.TEXT2), Ui.margins(Ui.lp(dp(22), dp(22)), 0, 0, dp(16), 0));
        r.addView(Ui.text(a, label, 15.5f, Ui.TEXT));
        SeekBar s = seekBar(a);
        s.setContentDescription(label);
        s.setMax(max);
        s.setProgress(value);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int v, boolean user) {
                if (user) cb.onValue(v);
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
            }
        });
        r.addView(s, Ui.margins(Ui.lp(0, dp(44), 1), dp(6), 0, 0, 0));
        col.addView(r, Ui.lp(-1, -2));
        return this;
    }

    /** Longer text to read. */
    public Sheet text(String s) {
        TextView t = Ui.text(a, s, 14, Ui.TEXT2);
        t.setLineSpacing(0, 1.4f);
        t.setPadding(dp(22), dp(6), dp(22), dp(6));
        col.addView(t, Ui.lp(-1, -2));
        return this;
    }

    public Sheet note(String s) {
        TextView t = Ui.text(a, s, 12, Ui.TEXT3);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(22), dp(12), dp(22), dp(2));
        col.addView(t, Ui.lp(-1, -2));
        return this;
    }

    public Sheet divider() {
        View v = new View(a);
        v.setBackgroundColor(0xFF332F42);
        col.addView(v, Ui.margins(Ui.lp(-1, 1), dp(22), dp(6), dp(22), dp(6)));
        return this;
    }

    // ------------------------------------------------------------------ show / close

    public void show() {
        if (a.isFinishing() || a.isDestroyed()) return;
        dialog.show();
        frame.enter();
    }

    public Dialog dialog() {
        return dialog;
    }

    private void close(final Runnable then) {
        if (closing) return;
        closing = true;
        frame.leave(new Runnable() {
            @Override
            public void run() {
                try {
                    dialog.dismiss();
                } catch (RuntimeException ignored) {
                }
            }
        });
        if (then != null) then.run();
    }

    /** The app's slider: thin rounded track, round thumb. */
    public static SeekBar seekBar(Context c) {
        SeekBar s = new SeekBar(c);
        android.graphics.drawable.GradientDrawable track = Ui.round(0x33FFFFFF, Ui.dp(c, 2)),
                done = Ui.round(Ui.ACCENT_TEXT, Ui.dp(c, 2));
        android.graphics.drawable.LayerDrawable d = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{track,
                        new android.graphics.drawable.ScaleDrawable(done, Gravity.START, 1f, -1f)});
        d.setId(0, android.R.id.background);
        d.setId(1, android.R.id.progress);
        for (int i = 0; i < 2; i++) {
            d.setLayerHeight(i, Ui.dp(c, 4));
            d.setLayerGravity(i, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL);
        }
        s.setProgressDrawable(d);
        android.graphics.drawable.GradientDrawable thumb = new android.graphics.drawable.GradientDrawable();
        thumb.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        thumb.setColor(Ui.ACCENT_TEXT);
        thumb.setSize(Ui.dp(c, 14), Ui.dp(c, 14));
        s.setThumb(thumb);
        s.setThumbOffset(Ui.dp(c, 7));
        s.setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 14), 0);
        s.setSplitTrack(false);
        s.setBackground(null);
        return s;
    }

    /** Full-screen see-through frame with the panel at the bottom. */
    private final class Frame extends FrameLayout {
        final FrameLayout panel;
        final ScrollView scroll;
        private final int slop;
        private float downY, startY;
        private boolean dragging;
        private VelocityTracker vt;
        private int insetTop, insetBottom;

        Frame(Context c, View content) {
            super(c);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
            panel = new FrameLayout(c);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            float r = Ui.dp(c, 22);
            bg.setColor(0xFF211E2C);
            bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            panel.setBackground(bg);
            panel.setClickable(true);
            View grip = new View(c);
            grip.setBackground(Ui.round(0xFF4A4660, Ui.dp(c, 2)));
            panel.addView(grip, gripParams());
            scroll = new ScrollView(c);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(OVER_SCROLL_NEVER);
            scroll.addView(content);
            LayoutParams sp = new LayoutParams(-1, -2);
            sp.topMargin = Ui.dp(c, 24);
            panel.addView(scroll, sp);
            addView(panel, new LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    close(null);
                }
            });
            panel.setVisibility(INVISIBLE);
        }

        private LayoutParams gripParams() {
            LayoutParams p = new LayoutParams(Ui.dp(getContext(), 36), Ui.dp(getContext(), 4), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            p.topMargin = Ui.dp(getContext(), 10);
            return p;
        }

        @Override
        public WindowInsets onApplyWindowInsets(WindowInsets in) {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                insetTop = s.top;
                insetBottom = s.bottom;
            } else {
                insetTop = in.getSystemWindowInsetTop();
                insetBottom = in.getSystemWindowInsetBottom();
            }
            panel.setPadding(0, 0, 0, insetBottom);
            requestLayout();
            return in;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
            LayoutParams p = (LayoutParams) panel.getLayoutParams();
            p.width = Math.min(w, Ui.dp(getContext(), 560));
            // never taller than the screen below the status bar, with a little of the page still showing
            p.height = LayoutParams.WRAP_CONTENT;
            int max = h - insetTop - Ui.dp(getContext(), 40);
            panel.measure(MeasureSpec.makeMeasureSpec(p.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
            p.height = Math.min(max, panel.getMeasuredHeight());
            super.onMeasure(wSpec, hSpec);
        }

        void enter() {
            post(new Runnable() {
                @Override
                public void run() {
                    panel.setTranslationY(panel.getHeight());
                    panel.setVisibility(VISIBLE);
                    panel.animate().translationY(0).setDuration(260).setInterpolator(new DecelerateInterpolator(1.8f));
                }
            });
        }

        void leave(final Runnable done) {
            panel.animate().translationY(panel.getHeight()).setDuration(170).setListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator an) {
                    done.run();
                }
            });
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = e.getY();
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (e.getY() - downY > slop && scroll.getScrollY() == 0 && downY > panel.getTop()) {
                        dragging = true;
                        startY = e.getY();
                        vt = VelocityTracker.obtain();
                        return true;
                    }
                    break;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!dragging) return super.onTouchEvent(e);
            if (vt != null) vt.addMovement(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    panel.setTranslationY(Math.max(0, e.getY() - startY));
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    float v = 0;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        v = vt.getYVelocity();
                        vt.recycle();
                        vt = null;
                    }
                    dragging = false;
                    if (v > Ui.dp(getContext(), 700) || panel.getTranslationY() > panel.getHeight() * 0.3f) close(null);
                    else panel.animate().translationY(0).setDuration(180);
                    break;
            }
            return true;
        }
    }
}
