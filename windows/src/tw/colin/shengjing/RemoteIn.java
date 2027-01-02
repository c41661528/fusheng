package tw.colin.shengjing;

import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.swing.SwingUtilities;

import tw.colin.shengjing.cast.Fetch;
import tw.colin.shengjing.cast.Receiver;
import tw.colin.shengjing.cast.Route;

/** Lets phones (and other DLNA apps) on the home network play their songs on this PC, for as long as the program is open. */
final class RemoteIn implements Receiver.Host {
    /** Formats FFmpeg reads here; the sender turns everything else into WAV. */
    private static final String[] MIMES = {"audio/flac", "audio/x-flac", "audio/mpeg", "audio/mp3", "audio/wav", "audio/x-wav", "audio/wave", "audio/aiff", "audio/x-aiff",
            "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/x-aac", "audio/vnd.dlna.adts", "audio/ogg", "audio/x-ogg", "application/ogg", "audio/opus", "audio/x-ms-wma"};
    private static final int LOOK_MS = 5000;
    private static final long MAX_SIZE = 4L << 30, KEEP_FREE = 1L << 30;

    private final Player player;
    private final File dir = AppDirs.sub("cast");
    private final ExecutorService loader = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "cast-open");
        t.setDaemon(true);
        return t;
    });
    private final Object lock = new Object();
    private boolean closed, enabled;
    private Receiver receiver;              // the watching thread's own
    private volatile Route route;
    private volatile String problem = "";
    private volatile Receiver running;
    private volatile Guest now;
    private volatile int count;

    RemoteIn(Player p) {
        player = p;
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();                 // left behind if the program was killed
        enabled = Settings.get().get(Settings.RECEIVE, true);
        Thread t = new Thread(this::watch, "cast-network");
        t.setDaemon(true);
        t.start();
    }

    static String name() {
        String n = System.getenv("COMPUTERNAME");
        return "Florics（" + (n == null || n.isEmpty() ? "電腦" : n) + "）";
    }

    private static String id() {
        Prefs p = Settings.get();
        String s = p.get(Settings.RECEIVE_ID, "");
        if (!s.matches("[0-9a-f-]{36}")) p.put(Settings.RECEIVE_ID, s = UUID.randomUUID().toString());
        return "uuid:" + s;
    }

    void enable(boolean on) {
        synchronized (lock) {
            enabled = on;
            lock.notifyAll();
        }
        if (on) return;
        Guest g = now;
        now = null;
        if (g != null && !g.shown) g.close();
        SwingUtilities.invokeLater(player::leaveGuest);
    }

    /** For the menu. */
    String about() {
        return running != null ? "在手機的投放清單選「" + name() + "」" : problem.isEmpty() ? "準備中…" : problem;
    }

    /** For the tests. */
    Receiver receiver() {
        return running;
    }

    /** Follows the network: another address, or none, after changing the Wi-Fi or waking up. */
    private void watch() {
        long last = System.currentTimeMillis();
        while (true) {
            boolean on;
            synchronized (lock) {
                if (closed) break;
                on = enabled;
            }
            Lan lan = on ? Lan.find() : null;
            long t = System.currentTimeMillis();
            boolean slept = t - last > LOOK_MS * 4;
            last = t;
            if (receiver != null && (lan == null || slept || !lan.address().equals(route.address()))) shut();
            if (receiver == null && lan != null) try {
                route = lan;
                receiver = new Receiver(lan, id(), name(), MIMES, this, true, false);
                running = receiver;
            } catch (IOException | RuntimeException e) {
                problem = "這個網路不能接收投放";
            }
            else if (lan == null) problem = on ? "這台電腦沒有連上家用網路" : "";
            synchronized (lock) {
                try {
                    if (!closed && enabled == on) lock.wait(LOOK_MS);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        shut();
    }

    private void shut() {
        running = null;
        if (receiver != null) receiver.close();
        receiver = null;
    }

    void close() {
        synchronized (lock) {
            closed = true;
            lock.notifyAll();
        }
        Receiver r = running;
        if (r != null) r.close();                                       // says goodbye
        Guest g = now;
        if (g != null) g.close();
    }

    // ------------------------------------------------------------------ what the sender wants

    @Override
    public void start(Receiver.Item i) {
        begin(i, 0);
    }

    private void begin(Receiver.Item i, long fromMs) {
        Guest old = now;
        Route r = route;
        long room = Math.min(MAX_SIZE, dir.getUsableSpace() - KEEP_FREE);
        Guest g = new Guest(i, new Fetch(r, i.url, new File(dir, ++count + ".tmp"), Math.max(1, room)), r);
        g.restMs = fromMs;
        now = g;
        if (old != null && !old.shown) old.close();                     // else the player does, once it has let go of it
        SwingUtilities.invokeLater(player::holdForGuest);
        loader.execute(() -> {
            try {
                g.read();
            } catch (IOException | RuntimeException e) {
                g.failed = true;
                g.close();
                return;
            }
            SwingUtilities.invokeLater(() -> {
                if (now == g) player.startGuest(g);
                else g.close();
            });
        });
    }

    @Override
    public void play() {
        Guest g = now;
        if (g != null && g.replaced) {
            begin(g.item, g.restMs);
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (mine()) player.play();
        });
    }

    @Override
    public void pause() {
        SwingUtilities.invokeLater(() -> {
            if (mine()) player.pause();
        });
    }

    @Override
    public void stop() {
        Guest g = now;
        now = null;
        if (g != null && !g.shown) g.close();
        SwingUtilities.invokeLater(() -> player.stopGuest(g));
    }

    @Override
    public void seek(long ms) {
        Guest g = now;
        if (g != null && g.replaced) g.restMs = ms;
        SwingUtilities.invokeLater(() -> {
            if (mine()) player.seekTo(ms);
        });
    }

    @Override
    public int volume() {
        return Math.round(player.volume() * 100);
    }

    @Override
    public void setVolume(int v) {
        player.setVolumeNow(v / 100f);
    }

    private boolean mine() {
        return now != null && player.guest() == now;
    }

    @Override
    public Receiver.Status status() {
        Guest g = now;
        if (g == null) return new Receiver.Status(Receiver.Status.STOPPED, false, 0, 0);
        long dur = g.song == null ? 0 : g.song.durationMs;
        if (g.failed) return new Receiver.Status(Receiver.Status.STOPPED, true, 0, dur);
        if (!g.shown) return new Receiver.Status(Receiver.Status.LOADING, false, 0, dur);
        // "stopped" so soon after the start would mean to the sender that it can't be played here, and it would send the next one
        if (g.replaced) return new Receiver.Status(Receiver.Status.PAUSED, false, g.restMs, dur);
        if (player.guest() != g || g.stopped) return new Receiver.Status(Receiver.Status.STOPPED, false, 0, dur);
        return new Receiver.Status(!player.wantsPlaying() ? Receiver.Status.PAUSED : player.sounding() ? Receiver.Status.PLAYING : Receiver.Status.LOADING,
                false, player.position(), dur);
    }
}
