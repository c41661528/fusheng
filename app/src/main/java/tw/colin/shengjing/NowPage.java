package tw.colin.shengjing;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import tw.colin.floatlyrics.core.Lyrics;
import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.ui.CoverView;
import tw.colin.shengjing.ui.LyricPeek;
import tw.colin.shengjing.ui.LyricsView;
import tw.colin.shengjing.ui.Segmented;
import tw.colin.shengjing.ui.Sheet;
import tw.colin.shengjing.ui.Ui;

/**
 * 播放: a large cover with the line being sung under it, or (歌詞) the full lyrics in the same place. The title, the
 * seek bar and the buttons stay where they are. Lays itself out so that everything fits any screen: the cover takes
 * what is left, and on wide screens it moves to the left of the controls.
 */
final class NowPage extends ViewGroup {
    private final MainActivity host;

    private final FrameLayout bar;
    private final Segmented face;
    private final CoverView cover;
    private final LinearLayout titles;
    private final TextView title, artist;
    private final LyricPeek peek;
    private final FrameLayout lyricsBox;
    final LyricsView lyrics;
    private final TextView lyricsHint, findLyrics;
    private final LinearLayout seekBox, buttons;
    final SeekBar seek;
    private final TextView pos, dur, quality;
    private final ImageButton play, loop, shuffle, cast;

    private boolean seeking;
    private float p;                    // 0 = cover, 1 = lyrics
    private ValueAnimator anim;
    private long shownSong = -1;

    NowPage(MainActivity host) {
        super(host);
        this.host = host;

        bar = new FrameLayout(host);
        ImageButton info = Ui.iconButton(host, R.drawable.ic_info, "歌曲資訊", Ui.TEXT);
        final OnClickListener openInfo = new OnClickListener() {
            @Override
            public void onClick(View v) {
                PlayerService s = NowPage.this.host.svc;
                if (s != null && s.current() != null) TrackInfoDialog.show(NowPage.this.host, s.current());
                else NowPage.this.host.showPage(0);
            }
        };
        info.setOnClickListener(openInfo);
        bar.addView(info, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START | Gravity.CENTER_VERTICAL));
        face = new Segmented(host, Segmented.WORDS, "歌曲", "歌詞");
        face.setOnSelect(new Segmented.OnSelect() {
            @Override
            public void onSelect(int i) {
                showLyrics(i == 1, true);
            }
        });
        bar.addView(face, new FrameLayout.LayoutParams(-2, dp(44), Gravity.CENTER));
        ImageButton more = Ui.iconButton(host, R.drawable.ic_more, "歌詞與播放選項", Ui.TEXT);
        more.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                NowPage.this.host.nowMenu();
            }
        });
        bar.addView(more, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END | Gravity.CENTER_VERTICAL));
        cast = Ui.iconButton(host, R.drawable.ic_cast, "投放到裝置", Ui.TEXT);
        cast.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                CastSheet.show(NowPage.this.host);
            }
        });
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END | Gravity.CENTER_VERTICAL);
        cp.rightMargin = dp(44);
        bar.addView(cast, cp);
        addView(bar);

        cover = new CoverView(host, dp(16));
        cover.setElevation(dp(10));
        cover.setContentDescription("封面，點一下看歌詞");
        cover.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                PlayerService s = NowPage.this.host.svc;
                if (s != null && s.current() != null) showLyrics(true, true);
                else NowPage.this.host.showPage(0);
            }
        });
        addView(cover);

        lyricsBox = new FrameLayout(host);
        lyrics = new LyricsView(host);
        lyrics.setPadding(dp(14), 0, dp(14), 0);
        lyrics.setOnLineTap(new LyricsView.OnLineTap() {
            @Override
            public void onLineTap(long t) {
                PlayerService s = NowPage.this.host.svc;
                if (s != null) s.seekTo(Math.max(0, t - s.lyrics().songOffset()));
            }
        });
        lyricsBox.addView(lyrics, new FrameLayout.LayoutParams(-1, -1));
        lyricsHint = Ui.text(host, "", 12, Ui.TEXT2);
        lyricsHint.setGravity(Gravity.CENTER);
        lyricsHint.setPadding(dp(12), dp(5), dp(12), dp(5));
        lyricsBox.addView(lyricsHint, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        findLyrics = Ui.button(host, "手動搜尋歌詞", false);
        Ui.leadIcon(findLyrics, R.drawable.ic_search, Ui.TEXT);
        findLyrics.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                NowPage.this.host.showSearchDialog();
            }
        });
        lyricsBox.addView(findLyrics, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        addView(lyricsBox);

        titles = new LinearLayout(host);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setOnClickListener(openInfo);
        title = Ui.bold(host, "還沒選歌", 22, Ui.TEXT);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLineSpacing(0, 1.05f);
        artist = Ui.text(host, "到音樂庫挑一首開始聽", 15, Ui.TEXT2);
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(title);
        titles.addView(artist, Ui.margins(Ui.lp(-2, -2), 0, dp(6), 0, 0));
        addView(titles);

        peek = new LyricPeek(host);
        peek.setContentDescription("目前歌詞，點一下看全部");
        peek.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                showLyrics(true, true);
            }
        });
        addView(peek);

        seekBox = new LinearLayout(host);
        seekBox.setOrientation(LinearLayout.VERTICAL);
        seek = Sheet.seekBar(host);
        seek.setMax(1000);
        seek.setContentDescription("播放位置");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int v, boolean user) {
                if (user && NowPage.this.host.svc != null) pos.setText(Ui.time(NowPage.this.host.svc.duration() * v / 1000));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                seeking = true;
                pos.setTextColor(Ui.TEXT);
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                pos.setTextColor(Ui.TEXT2);
                PlayerService svc = NowPage.this.host.svc;
                if (svc != null) svc.seekTo(svc.duration() * s.getProgress() / 1000);
            }
        });
        seekBox.addView(seek, Ui.lp(-1, dp(36)));
        LinearLayout times = Ui.row(host);
        times.setPadding(dp(14), 0, dp(14), 0);
        pos = Ui.text(host, "0:00", 12, Ui.TEXT2);
        dur = Ui.text(host, "0:00", 12, Ui.TEXT2);
        dur.setGravity(Gravity.END);
        quality = Ui.text(host, "", 12, Ui.ACCENT_PALE);
        quality.setGravity(Gravity.CENTER);
        quality.setSingleLine(true);
        quality.setEllipsize(TextUtils.TruncateAt.END);
        quality.setOnClickListener(openInfo);
        times.addView(pos, Ui.lp(0, -2, 1));
        times.addView(quality, Ui.lp(0, -2, 4));
        times.addView(dur, Ui.lp(0, -2, 1));
        seekBox.addView(times, Ui.lp(-1, -2));
        addView(seekBox);

        buttons = Ui.row(host);
        shuffle = Ui.iconButton(host, R.drawable.ic_shuffle, "隨機播放", Ui.TEXT2);
        shuffle.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                PlayerService s = NowPage.this.host.svc;
                if (s == null) return;
                s.setShuffle(!s.shuffle());
                NowPage.this.host.toast(s.shuffle() ? "隨機播放" : "照順序播放");
            }
        });
        ImageButton prev = Ui.iconButton(host, R.drawable.ic_prev, "上一首", Ui.TEXT);
        prev.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (NowPage.this.host.svc != null) NowPage.this.host.svc.prev();
            }
        });
        play = Ui.iconButton(host, R.drawable.ic_play, "播放", Ui.onColor(Ui.ACCENT));
        play.setBackground(Ui.ripple(Ui.round(Ui.ACCENT, dp(33)), dp(33)));
        play.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (NowPage.this.host.svc != null) NowPage.this.host.svc.toggle();
            }
        });
        ImageButton next = Ui.iconButton(host, R.drawable.ic_next, "下一首", Ui.TEXT);
        next.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (NowPage.this.host.svc != null) NowPage.this.host.svc.next(true);
            }
        });
        loop = Ui.iconButton(host, R.drawable.ic_repeat, "循環", Ui.TEXT2);
        loop.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                PlayerService s = NowPage.this.host.svc;
                if (s == null) return;
                s.cycleLoop();
                NowPage.this.host.toast(loopName(s.loopMode()));
            }
        });
        View[] order = {shuffle, prev, play, next, loop};
        int[] size = {48, 56, 66, 56, 48};
        for (int i = 0; i < order.length; i++) {
            if (i > 0) buttons.addView(new View(host), Ui.lp(0, 1, 1));
            buttons.addView(order[i], Ui.lp(dp(size[i]), dp(size[i])));
        }
        addView(buttons);

        showLyrics(host.prefs.getBoolean(Settings.NOW_LYRICS, false), false);
        showSong();
    }

    private int dp(float v) {
        return Ui.dp(getContext(), v);
    }

    private static String loopName(int mode) {
        return mode == PlayerService.LOOP_ONE ? "單曲循環" : mode == PlayerService.LOOP_ALL ? "全部循環" : "不循環";
    }

    // ------------------------------------------------------------------ cover <-> lyrics

    boolean showingLyrics() {
        return face.selected() == 1;
    }

    void showLyrics(boolean on, boolean animate) {
        face.select(on ? 1 : 0, false);
        if (animate) host.prefs.edit().putBoolean(Settings.NOW_LYRICS, on).apply();
        if (anim != null) anim.cancel();
        float to = on ? 1 : 0;
        if (!animate || !isShown() || to == p) {
            setP(to);
            return;
        }
        anim = ValueAnimator.ofFloat(p, to);
        anim.setDuration(280);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                setP((Float) a.getAnimatedValue());
            }
        });
        anim.start();
    }

    private void setP(float v) {
        p = v;
        float c = Math.max(0, 1 - v * 1.6f), l = Math.max(0, (v - 0.35f) / 0.65f);
        cover.setAlpha(c);
        cover.setScaleX(1 - 0.08f * v);
        cover.setScaleY(1 - 0.08f * v);
        cover.setVisibility(c == 0 ? INVISIBLE : VISIBLE);
        peek.setAlpha(c);
        peek.setVisibility(c == 0 ? INVISIBLE : VISIBLE);
        lyricsBox.setAlpha(l);
        lyricsBox.setVisibility(l == 0 ? INVISIBLE : VISIBLE);
        place();
    }

    // ------------------------------------------------------------------ layout

    private int coverX, coverY, coverS, titleX, titleY0, titleY1, peekX, peekY, seekX, seekY, btnX, btnY, barX, lyrX, lyrY, lyrW, lyrH;
    private boolean peekFits;

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w, h);
        if (w == 0 || h == 0) return;
        boolean wide = w > h * 1.15f;
        int pad = dp(w < dp(340) ? 20 : 26);
        int left = wide ? Math.round(w * 0.45f) : 0;             // the controls' column starts here
        int cw = w - left;
        int inner = Math.min(cw - 2 * pad, dp(520));
        int colX = left + (cw - inner) / 2;
        title.setMaxLines(h < dp(520) ? 1 : 2);

        at(bar, Math.min(cw - dp(16), dp(560)), dp(44));
        barX = left + (cw - bar.getMeasuredWidth()) / 2;
        titles.measure(exact(inner), MeasureSpec.UNSPECIFIED);
        titles.setMinimumHeight(0);
        peek.measure(exact(inner), MeasureSpec.UNSPECIFIED);
        seekBox.measure(exact(inner + dp(28)), MeasureSpec.UNSPECIFIED);
        buttons.measure(exact(Math.min(inner + dp(12), dp(420))), MeasureSpec.UNSPECIFIED);
        int barH = dp(6) + bar.getMeasuredHeight();
        int tH = titles.getMeasuredHeight(), pH = peek.getMeasuredHeight(), sH = seekBox.getMeasuredHeight(),
                bH = buttons.getMeasuredHeight();
        int gTitle = dp(20), gPeek = dp(15), gSeek = dp(8), gBtn = dp(10), gEnd = dp(14);

        titleX = peekX = colX;
        seekX = colX - dp(14);
        btnX = left + (cw - buttons.getMeasuredWidth()) / 2;

        if (wide) {
            int fixed = barH + tH + gSeek + sH + gBtn + bH + gEnd;
            peekFits = h - fixed >= pH + gPeek + dp(10);
            int free = Math.max(0, h - fixed - (peekFits ? pH + gPeek : 0));
            titleY0 = barH + free / 2;
            peekY = titleY0 + tH + gPeek;
            seekY = titleY0 + tH + (peekFits ? gPeek + pH : 0) + gSeek;
            btnY = seekY + sH + gBtn;
            titleY1 = titleY0;
            coverS = Math.max(0, Math.min(left - pad, h - 2 * dp(16)));
            coverX = pad / 2 + (left - coverS) / 2;
            coverY = (h - coverS) / 2;
            lyrX = dp(8);
            lyrY = 0;
            lyrW = left - dp(8);
            lyrH = h;
        } else {
            int fixed = barH + dp(8) + gTitle + tH + gSeek + sH + gBtn + bH + gEnd;
            int avail = h - fixed;
            peekFits = avail - pH - gPeek >= dp(150);
            if (peekFits) avail -= pH + gPeek;
            coverS = Math.max(0, Math.min(w - 2 * pad, avail));
            if (coverS < dp(72)) coverS = 0;
            int free = Math.max(0, avail - coverS);
            int end = gEnd + Math.min(dp(22), Math.round(free * 0.24f));
            btnY = h - end - bH;
            seekY = btnY - gBtn - sH;
            titleY1 = seekY - gSeek - tH;                                     // lyrics: title right above the seek bar
            int rest = Math.max(0, titleY1 - (peekFits ? pH + gPeek : 0) - (barH + dp(8) + coverS + gTitle));
            coverX = (w - coverS) / 2;
            coverY = barH + dp(8) + Math.round(rest * 0.45f);
            titleY0 = coverY + coverS + gTitle + Math.round(rest * 0.28f);
            peekY = titleY0 + tH + gPeek;
            lyrX = dp(8);
            lyrY = barH;
            lyrW = w - dp(16);
            lyrH = Math.max(0, titleY1 - dp(14) - lyrY);
        }
        at(cover, coverS, coverS);
        at(lyricsBox, lyrW, lyrH);
    }

    private static int exact(int v) {
        return MeasureSpec.makeMeasureSpec(Math.max(0, v), MeasureSpec.EXACTLY);
    }

    private static void at(View v, int w, int h) {
        v.measure(exact(w), exact(h));
    }

    private static void put(View v, int x, int y) {
        v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        put(bar, barX, dp(6));
        put(cover, coverX, coverY);
        put(lyricsBox, lyrX, lyrY);
        put(titles, titleX, titleY0);
        put(peek, peekX, peekY);
        put(seekBox, seekX, seekY);
        put(buttons, btnX, btnY);
        place();
    }

    /** The one thing that moves between cover and lyrics is the title. */
    private void place() {
        titles.setTranslationY((titleY1 - titleY0) * p);
        if (!peekFits) peek.setVisibility(INVISIBLE);
        else if (p * 1.6f < 1) peek.setVisibility(VISIBLE);
    }

    @Override
    public boolean shouldDelayChildPressedState() {
        return false;
    }

    // ------------------------------------------------------------------ content

    void tick(long position, long duration, long lyricTime, boolean visible) {
        if (!seeking) {
            int v = duration > 0 ? (int) (position * 1000 / duration) : 0;
            if (seek.getProgress() != v) seek.setProgress(v);
            Ui.setText(pos, Ui.time(position));
        }
        if (!visible) return;
        if (p > 0) lyrics.setTime(lyricTime);
        if (p < 1) peek.setTime(lyricTime);
    }

    void showSong() {
        PlayerService svc = host.svc;
        Song s = svc == null ? null : svc.current();
        boolean playing = svc != null && svc.wantsPlaying();
        play.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        play.setContentDescription(playing ? "暫停" : "播放");
        seek.setEnabled(s != null);
        if (s != null) {
            Ui.setText(title, s.title);
            Ui.setText(artist, s.artist.isEmpty() ? s.fileName
                    : s.artist + (s.album.isEmpty() || s.album.equals(s.title) ? "" : " · " + s.album));
            AudioFileInfo fi = svc.fileInfo();
            String q = s.formatBadge();
            if (fi != null && fi.sampleRate > 0) {
                q += " · " + AudioFileInfo.rateText(fi.sampleRate);
                if (fi.bits > 0) q += " / " + fi.bits + " bit";
            }
            String to = svc.castName();
            Ui.setText(quality, to == null ? q : "投放到 " + to + (svc.castConverted() ? " · 已轉檔" : ""));
            Ui.setText(dur, Ui.time(svc.duration()));
            // a new song's cover takes a moment to read: keep the old one until it's there, so nothing flashes
            if (svc.coverReady() || shownSong < 0) {
                boolean anim = shownSong >= 0;
                Bitmap b = svc.cover();
                cover.set(b, anim);
                host.backdrop.setCover(b, anim);
                shownSong = s.id;
            }
        } else {
            quality.setText("");
            cover.set(null, false);
        }
        boolean away = svc != null && svc.castName() != null;
        cast.setImageTintList(ColorStateList.valueOf(away ? Ui.ACCENT_TEXT : Ui.TEXT));
        cast.setContentDescription(away ? "正在投放到 " + svc.castName() : "投放到裝置");
        int mode = svc == null ? PlayerService.LOOP_OFF : svc.loopMode();
        loop.setImageResource(mode == PlayerService.LOOP_ONE ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);
        mark(loop, mode != PlayerService.LOOP_OFF, loopName(mode));
        boolean mix = svc != null && svc.shuffle();
        mark(shuffle, mix, mix ? "隨機播放：開" : "隨機播放：關");
    }

    private void mark(ImageButton b, boolean on, String desc) {
        b.setImageTintList(ColorStateList.valueOf(on ? Ui.ACCENT_TEXT : 0xFF8F8AA3));
        b.setContentDescription(desc);
    }

    void showLyricsState() {
        PlayerService svc = host.svc;
        if (svc == null) return;
        LyricsController lc = svc.lyrics();
        int st = lc.status();
        Lyrics l = st == LyricsController.ST_FOUND ? lc.lyrics() : null;
        boolean trans = host.prefs.getBoolean(Settings.SHOW_TRANS, true), words = host.prefs.getBoolean(Settings.WORD_SYNC, true);
        String msg;
        switch (st) {
            case LyricsController.ST_LOADING: msg = "正在找歌詞…"; break;
            case LyricsController.ST_INSTRUMENTAL: msg = "純音樂"; break;
            case LyricsController.ST_NOT_FOUND: msg = "找不到歌詞"; break;
            case LyricsController.ST_ERROR: msg = "歌詞連線失敗，稍後會再試"; break;
            case LyricsController.ST_FOUND: msg = ""; break;
            default: msg = "";
        }
        lyrics.setLyrics(l, trans, host.prefs.getBoolean(Settings.SHOW_ROMA, true), words);
        boolean stuck = st == LyricsController.ST_NOT_FOUND || st == LyricsController.ST_ERROR;
        lyrics.setMessage(svc.current() == null ? "播放歌曲時顯示歌詞" : msg);
        peek.setLyrics(l, trans, words, msg);
        findLyrics.setVisibility(stuck ? VISIBLE : GONE);
        // only what changes how the lyrics read; where they came from is in the menu
        String hint = l == null ? "" : l.estimated ? "沒有時間軸，捲動時間是估計的" : lc.translating() ? "翻譯中…" : "";
        Ui.setText(lyricsHint, hint);
        lyricsHint.setVisibility(hint.isEmpty() ? GONE : VISIBLE);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) lyrics.getLayoutParams();
        int room = hint.isEmpty() ? 0 : dp(32);
        if (lp.bottomMargin != room) {
            lp.bottomMargin = room;
            lyrics.setLayoutParams(lp);
        }
        long t = lc.lyricTime(svc.position());
        lyrics.setTime(t);
        peek.setTime(t);
    }
}
