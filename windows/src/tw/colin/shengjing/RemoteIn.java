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

/**
 * Lets phones (and other DLNA apps) on the home network, and on the user's own Tailscale, play their songs on this PC, for as
 * long as the program is open.
 */
final class RemoteIn {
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
    private volatile Door home, tailnet;    // changed by the watching thread only
    private volatile String problem = "";
    /** What plays here, or is about to, whichever way it came. */
    private volatile Guest now;
    private final java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();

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
        Door h = home, t = tailnet;
        if (h == null && t == null) return problem.isEmpty() ? "準備中…" : problem;
        return (h == null ? "" : "在手機的投放清單選「" + name() + "」") + (t == null ? "" : (h == null ? "" : "。") + "Tailscale 位址：" + t.typed());
    }

    /** For the tests. */
    Receiver receiver() {
        Door h = home;
        return h == null ? null : h.receiver;
    }

    Receiver tailnetReceiver() {
        Door t = tailnet;
        return t == null ? null : t.receiver;
    }

    /** Follows the networks: another address, or none, after changing the Wi-Fi or waking up. */
    private void watch() {
        long last = System.currentTimeMillis();
        while (true) {
            boolean on;
            synchronized (lock) {
                if (closed) break;
                on = enabled;
            }
            long t = System.currentTimeMillis();
            boolean slept = t - last > LOOK_MS * 4;
            last = t;
            Lan lan = on ? Lan.find() : null;
            problem = on && lan == null ? "這台電腦沒有連上家用網路" : "";
            home = follow(home, lan, slept, true);
            tailnet = follow(tailnet, on ? Lan.tailnet() : null, false, false);
            synchronized (lock) {
                try {
                    if (!closed && enabled == on) lock.wait(LOOK_MS);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        follow(home, null, false, true);
        follow(tailnet, null, false, false);
        home = tailnet = null;
    }

    private Door follow(Door d, Lan lan, boolean anew, boolean announce) {
        if (d != null && (lan == null || anew || !lan.address().equals(d.route.address()))) {
            d.receiver.close();
            d = null;
        }
        if (d == null && lan != null) try {
            d = new Door(lan, announce);
        } catch (IOException | RuntimeException e) {
            if (announce) problem = "這個網路不能接收投放";
        }
        return d;
    }

    void close() {
        synchronized (lock) {
            closed = true;
            lock.notifyAll();
        }
        for (Door d : new Door[]{home, tailnet}) if (d != null) d.receiver.close();         // says goodbye
        Guest g = now;
        if (g != null) g.close();
    }

    // ------------------------------------------------------------------ what the senders want

    /** One network that songs come from. Each only hears about the song that was sent through it. */
    private final class Door implements Receiver.Host {
        final Route route;
        final Receiver receiver;
        private volatile Guest mine;

        Door(Route route, boolean announce) throws IOException {
            this.route = route;
            receiver = new Receiver(route, id(), name(), MIMES, this, announce, false);
        }

        /** What to type in on the phone. */
        String typed() {
            String l = receiver.location();
            l = l.substring(7, l.lastIndexOf('/'));
            return l.endsWith(":" + Receiver.PORT) ? l.substring(0, l.indexOf(':')) : l;
        }

        @Override
        public void start(Receiver.Item i) {
            begin(i, 0);
        }

        private void begin(Receiver.Item i, long fromMs) {
            Guest old = now;
            long room = Math.min(MAX_SIZE, dir.getUsableSpace() - KEEP_FREE);
            Guest g = new Guest(i, new Fetch(route, i.url, new File(dir, count.incrementAndGet() + ".tmp"), Math.max(1, room)), route);
            g.restMs = fromMs;
            if (old != null && old != mine && !old.failed && !old.stopped && !old.replaced) {      // the other network's: for its sender, paused
                old.restMs = old.shown ? player.position() : old.restMs;
                old.replaced = true;
            }
            mine = now = g;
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
            Guest g = mine;
            if (g != null && g.replaced) {
                begin(g.item, g.restMs);
                return;
            }
            SwingUtilities.invokeLater(() -> {
                if (isMine()) player.play();
            });
        }

        @Override
        public void pause() {
            SwingUtilities.invokeLater(() -> {
                if (isMine()) player.pause();
            });
        }

        @Override
        public void stop() {
            Guest g = mine;
            mine = null;
            if (now == g) now = null;
            if (g != null && !g.shown) g.close();
            SwingUtilities.invokeLater(() -> player.stopGuest(g));
        }

        @Override
        public void seek(long ms) {
            Guest g = mine;
            if (g != null && g.replaced) g.restMs = ms;
            SwingUtilities.invokeLater(() -> {
                if (isMine()) player.seekTo(ms);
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

        private boolean isMine() {
            return mine != null && player.guest() == mine;
        }

        @Override
        public Receiver.Status status() {
            Guest g = mine;
            if (g == null) return new Receiver.Status(Receiver.Status.STOPPED, false, 0, 0);
            long dur = g.song == null ? 0 : g.song.durationMs;
            if (g.failed) return new Receiver.Status(Receiver.Status.STOPPED, true, 0, dur);
            // "stopped" so soon after the start would mean to the sender that it can't be played here, and it would send the next one
            if (g.replaced) return new Receiver.Status(Receiver.Status.PAUSED, false, g.restMs, dur);
            if (!g.shown) return new Receiver.Status(Receiver.Status.LOADING, false, 0, dur);
            if (player.guest() != g || g.stopped) return new Receiver.Status(Receiver.Status.STOPPED, false, 0, dur);
            return new Receiver.Status(!player.wantsPlaying() ? Receiver.Status.PAUSED : player.sounding() ? Receiver.Status.PLAYING : Receiver.Status.LOADING,
                    false, player.position(), dur);
        }
    }
}
