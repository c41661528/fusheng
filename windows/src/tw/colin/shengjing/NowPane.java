package tw.colin.shengjing;

import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.image.BufferedImage;

import javax.swing.JComponent;

import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.ui.Widgets;

/** The upper half of the middle column: cover, title, artist, format, progress bar and controls. */
final class NowPane extends Widgets.Box {
    private final MainWindow host;
    private final Player player;
    private final Cover cover = new Cover();
    private final Widgets.Label title = new Widgets.Label("還沒選歌", 24, true, Ui.TEXT), artist = new Widgets.Label("從左邊挑一首開始聽", 15, false, Ui.TEXT),
            album = new Widgets.Label("", 13, false, Ui.TEXT2), quality = new Widgets.Label("", 12.5f, false, Ui.ACCENT_PALE),
            at = new Widgets.Label("0:00", 12, false, Ui.TEXT2), end = new Widgets.Label("0:00", 12, false, Ui.TEXT2, 1);
    private final Widgets.Slider seek, volume;
    private final Widgets.IconButton shuffle, prev, play, next, loop, mute;
    private float loud = 1f;

    private static final class Cover extends JComponent {
        private BufferedImage img, small;

        void set(BufferedImage b) {
            if (b == img) return;
            img = b;
            small = null;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            GraphicsConfiguration gc = getGraphicsConfiguration();
            int px = (int) Math.round(getWidth() * (gc == null ? 1 : gc.getDefaultTransform().getScaleX()));
            if (img != null && (small == null || small.getWidth() != Math.min(px, Math.min(img.getWidth(), img.getHeight())))) small = Ui.shrink(img, px);
            Ui.cover(g, img == null ? null : small, 0, 0, getWidth(), getHeight(), 12);
        }
    }

    NowPane(MainWindow host) {
        super(null);
        this.host = host;
        player = host.player;
        seek = new Widgets.Slider(false, f -> player.seekTo((long) (player.duration() * f))).hint(f -> player.current() == null ? null : Ui.time((long) (player.duration() * f)));
        seek.getAccessibleContext();
        volume = new Widgets.Slider(true, f -> player.setVolume((float) f));
        shuffle = new Widgets.IconButton("shuffle", "隨機播放：關", 20, Ui.TEXT2, () -> player.setShuffle(!player.shuffle()));
        prev = new Widgets.IconButton("prev", "上一首", 24, Ui.TEXT, player::prev);
        play = new Widgets.IconButton("play", "播放", 26, Ui.onColor(Ui.ACCENT), player::toggle).fill(Ui.ACCENT);
        next = new Widgets.IconButton("next", "下一首", 24, Ui.TEXT, () -> player.next(true));
        loop = new Widgets.IconButton("repeat", "不循環", 20, Ui.TEXT2, player::cycleLoop);
        mute = new Widgets.IconButton("volume", "靜音", 20, Ui.TEXT2, this::toggleMute);
        for (JComponent c : new JComponent[]{cover, title, artist, album, quality, at, end, seek, volume, shuffle, prev, play, next, loop, mute}) add(c);
        refresh();
    }

    void toggleMute() {
        if (player.volume() > 0) {
            loud = player.volume();
            player.setVolume(0);
        } else player.setVolume(loud);
    }

    static int coverSize(int w, int h) {
        return Math.max(96, Math.min(260, Math.min((int) (w * 0.36), (int) (h * 0.27))));
    }

    /** As high as it wants to be in a middle column of this size. */
    static int heightIn(int w, int h) {
        return coverSize(w, h) + 104;
    }

    private int columnHeight = 700;

    void columnHeight(int h) {
        columnHeight = h;
    }

    @Override
    protected void doPlace(int w, int h) {
        int x = 24, iw = w - 48, c = coverSize(w, columnHeight);
        cover.setBounds(x, 0, c, c);
        int tx = x + c + 20, tw = Math.max(40, w - tx - 20), block = 32 + 26 + 22 + 24, y = Math.max(0, (c - block) / 2);
        title.setBounds(tx, y, tw, 34);
        artist.setBounds(tx, y + 36, tw, 22);
        album.setBounds(tx, y + 59, tw, 20);
        quality.setBounds(tx, y + 82, tw, 20);
        y = c + 10;
        at.setBounds(x, y, 52, 22);
        end.setBounds(w - x - 52, y, 52, 22);
        seek.setBounds(x + 46, y, iw - 92, 22);
        y += 26;
        int ch = 52, vol = iw > 430 ? 110 : 84, row = 40 + 44 + 52 + 44 + 40 + 4 * 6;
        int cx = iw >= row + 2 * (vol + 40) ? (w - row) / 2 : x - 8;
        shuffle.setBounds(cx, y + 6, 40, 40);
        prev.setBounds(cx + 46, y + 4, 44, 44);
        play.setBounds(cx + 96, y, 52, ch);
        next.setBounds(cx + 154, y + 4, 44, 44);
        loop.setBounds(cx + 204, y + 6, 40, 40);
        int vx = w - x - vol;
        boolean slider = vx - 34 > cx + row;
        volume.setVisible(slider);
        volume.setBounds(vx, y + 15, vol, 22);
        mute.setBounds(slider ? vx - 34 : w - x - 34, y + 9, 34, 34);
    }

    void tick(long pos, long dur) {
        double d = seek.dragging();
        seek.set(dur > 0 ? pos / (double) dur : 0);
        at.set(Ui.time(d >= 0 ? (long) (dur * d) : pos));
    }

    void refresh() {
        Song s = player.current();
        boolean on = player.wantsPlaying();
        play.set(on ? "pause" : "play", on ? "暫停" : "播放", Ui.onColor(Ui.ACCENT));
        shuffle.set("shuffle", player.shuffle() ? "隨機播放：開" : "隨機播放：關", player.shuffle() ? Ui.ACCENT_TEXT : Ui.TEXT2);
        int l = player.loopMode();
        loop.set(l == Player.LOOP_ONE ? "repeat_one" : "repeat", l == Player.LOOP_ONE ? "單曲循環" : l == Player.LOOP_ALL ? "全部循環" : "不循環",
                l == Player.LOOP_OFF ? Ui.TEXT2 : Ui.ACCENT_TEXT);
        volume.set(player.volume());
        mute.set("volume", player.volume() > 0 ? "靜音" : "取消靜音", player.volume() > 0 ? Ui.TEXT2 : Ui.NEG);
        seek.setEnabled(s != null);
        if (s == null) return;
        title.set(s.title);
        artist.set(s.artist.isEmpty() ? s.fileName : s.artist);
        album.set(s.album);
        AudioFileInfo fi = player.fileInfo();
        if (fi == null) fi = s.info();
        StringBuilder q = new StringBuilder(s.cast ? "其他裝置投放 · " : "").append(s.formatBadge());
        q.append(" · ").append(fi.rateText());
        if (fi.bits > 0) q.append(" · ").append(fi.bitsText());
        if (s.size > 0 && s.durationMs > 0) q.append(" · ").append(Math.round(s.size * 8.0 / s.durationMs)).append(" kbps");
        quality.set(q.toString());
        end.set(Ui.time(player.duration()));
        if (player.coverReady()) cover.set(player.cover());
    }
}
