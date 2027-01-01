package tw.colin.shengjing;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.win.AudioOut;
import tw.colin.shengjing.win.MediaControls;

/** Keeps Windows' media controls in step with the player, on a thread of its own. */
final class SystemControls {
    private final Player player;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "media-controls");
        t.setDaemon(true);
        return t;
    });
    private MediaControls mc;                  // worker thread only; null: this Windows has none
    private Song song;
    private BufferedImage cover;
    private boolean playing;
    private long start;
    private int file;
    private final long hwnd;
    private boolean tried;

    SystemControls(long hwnd, Player p) {
        this.hwnd = hwnd;
        player = p;
    }

    /** Only when there is a song: before that, Windows would show an empty entry. */
    private void connect() {
        tried = true;
        AudioOut.enter();
        try {
            mc = new MediaControls(hwnd, new MediaControls.Listener() {
                @Override
                public void onButton(int b) {
                    SwingUtilities.invokeLater(() -> {
                        if (b == MediaControls.PLAY) player.play();
                        else if (b == MediaControls.PAUSE || b == MediaControls.STOP) player.pause();
                        else if (b == MediaControls.NEXT) player.next(true);
                        else if (b == MediaControls.PREVIOUS) player.prev();
                    });
                }

                @Override
                public void onSeek(long ms) {
                    SwingUtilities.invokeLater(() -> player.seekTo(ms));
                }
            });
        } catch (RuntimeException | LinkageError e) {
            Main.log("media controls", e);
        }
    }

    /** UI thread. */
    void update() {
        Song s = player.current();
        if (s == null) return;
        long pos = player.position(), dur = player.duration();
        BufferedImage c = player.coverReady() ? player.cover() : null;
        boolean on = player.wantsPlaying(), info = s != song || c != cover;
        long from = System.nanoTime() / 1_000_000 - pos;
        if (!info && on == playing && (!on || Math.abs(from - start) < 1000)) return;
        song = s;
        cover = c;
        playing = on;
        start = from;
        worker.execute(() -> {
            if (!tried) connect();
            if (mc == null) return;
            try {
                if (info) mc.song(s.title, s.artist, s.album, save(c));
                mc.state(on, pos, dur);
            } catch (RuntimeException e) {
                Main.log("media controls", e);
            }
        });
    }

    /** Two files in turn: Windows may still be reading the one before. */
    private File save(BufferedImage c) {
        if (c == null) return null;
        File f = new File(AppDirs.home(), "now" + (file ^= 1) + ".jpg");
        try {
            return ImageIO.write(Ui.shrink(c, 400), "jpg", f) ? f : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    void close() {
        worker.execute(() -> {
            if (mc != null) mc.close();
        });
        worker.shutdown();
        try {
            worker.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
    }
}
