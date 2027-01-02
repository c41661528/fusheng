package tw.colin.shengjing.cast;

import java.io.Closeable;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Plays songs on one device. The methods only write down what is wanted and return at once; a thread of its own brings
 * the device there, asks it every second how it is doing, and tells the listener what happened. Because only the latest
 * wish counts, skipping quickly through ten songs bothers the device with the last one only, and a command that gets
 * lost is simply given again.
 */
public final class CastPlayer implements Closeable {
    /** Called through the executor, never after close(). Anything about a song that was replaced meanwhile is left out. */
    public interface Listener {
        /** Really started, went on after a pause for buffering, or is somewhere else than it seemed. */
        void onMoved();

        /** Someone used the device's own remote control. */
        void onRemote(boolean playing);

        void onEnded();

        /** The device can't play this song, whatever it is sent as. */
        void onFailed(String why);

        /** The device is gone; the song was at posMs when it was last heard of. Nothing more will come. */
        void onLost(long posMs, String why);

        void onVolume(int v);

        /** Something worth telling, while the song goes on. */
        void onNotice(String text);
    }

    /** All in ms; the tests use shorter ones. */
    static final class Timing {
        int poll = 1000, quick = 300, paused = 2000, idle = 5000;
        int connect = 2500, read = 5000;
        /** How long a device may take to do as it was told before its state counts as its own decision. */
        int settle = 3500;
        /** Not playing after this long: it can't play this. Buffering is given more time than doing nothing. */
        int startIdle = 7000, startBusy = 30000;
        int lostAfter = 7000;
        /** Stopping this close to the end is the end. */
        int endSlack = 3000;
        /** A device that says it plays but never moves from the start doesn't know its position. */
        int blindAfter = 6000;
    }

    private static final int IDLE = 0, STARTING = 1, RUNNING = 2, PAUSED = 3;

    private final Control device;
    private final MediaServer server;
    private final Listener listener;
    private final Executor executor;
    private final Timing t;
    private final PositionClock clock = new PositionClock();
    private final Object lock = new Object();

    // what is wanted; guarded by lock
    private CastSong song;
    private int songNo;
    private boolean want;
    private long seek = -1;             // while the song is on the device
    private int volume = -1;
    private boolean closing, stopDevice, dropped;
    private String cut;
    private int wishes;                 // counts every change above

    private volatile CastPlan.Sink sink = CastPlan.Sink.parse("");
    private volatile String sentAs;
    private volatile int sentNo = -1;
    private volatile boolean sentConverted;
    private volatile int sentRate, sentBits;
    private volatile int volumeNow = -1;
    private volatile int volumeMax = 100;

    // the worker's own
    private int phase = IDLE, deviceNo = -1, planNo = -1, stepAt;
    private List<CastPlan.Step> steps;
    private final Set<String> refused = new HashSet<String>();
    private String url = "", path = "";
    private long phaseAt, toldAt, heardAt, volumeAt, volumeSetAt, nextPoll;
    private boolean obeyed, toldTwice, moved, blind, seekRefused;
    private long target = -1, targetUntil;      // a seek that the device's answers don't show yet
    private long startAt = -1;                  // to be sought as soon as it plays
    private long lastPlace = -1, heardPlace;
    private int fails, strangers, polls;
    private double toldOffset;

    public CastPlayer(Route route, Renderer r, Listener l, Executor ex) throws IOException {
        this(route, r, l, ex, new Timing());
    }

    /** far: over Tailscale and maybe a mobile network, where a few seconds without an answer are nothing unusual. */
    public CastPlayer(Route route, Renderer r, Listener l, Executor ex, boolean far) throws IOException {
        this(route, r, l, ex, far ? patient() : new Timing());
    }

    private static Timing patient() {
        Timing t = new Timing();
        t.connect = 6000;
        t.read = 8000;
        t.settle = 6000;
        t.startIdle = 15000;
        t.startBusy = 60000;
        t.lostAfter = 25000;
        return t;
    }

    CastPlayer(Route route, Renderer r, Listener l, Executor ex, Timing t) throws IOException {
        this.t = t;
        this.listener = l;
        this.executor = ex;
        device = new Control(route, r, t.connect, t.read);
        server = new MediaServer(route.address());
    }

    private static long now() {
        return System.nanoTime() / 1000000L;
    }

    /** Asks the device what it can do; blocking. Nothing else works before, and there is no thread to close if it throws. */
    public void connect() throws IOException {
        try {
            device.state();                     // is it there at all?
            sink = CastPlan.Sink.parse(device.sink());
            if (device.hasVolume()) {
                try {
                    volumeMax = device.maxVolume();
                    volumeNow = limit(device.volume());
                } catch (Control.Fault e) {
                    volumeNow = -1;
                }
            }
        } catch (IOException e) {
            server.close();
            throw e;
        }
        heardAt = volumeAt = now();
        Thread w = new Thread(new Runnable() {
            @Override
            public void run() {
                work();
            }
        }, "cast");
        w.start();
    }

    // ------------------------------------------------------------------ from outside

    public void open(CastSong s, long posMs, boolean play) {
        synchronized (lock) {
            song = s;
            songNo++;
            want = play;
            seek = -1;
            clock.rest(posMs);
            changed();
        }
    }

    public void play() {
        synchronized (lock) {
            want = true;
            changed();
        }
    }

    public void pause() {
        synchronized (lock) {
            want = false;
            clock.rest(clock.at(now()));
            changed();
        }
    }

    public void seekTo(long ms) {
        synchronized (lock) {
            seek = ms;
            clock.rest(ms);
            changed();
        }
    }

    public void setVolume(int v) {
        synchronized (lock) {
            volume = limit(v);
            volumeNow = volume;
            changed();
        }
    }

    /** -1: the device has no volume to set. */
    public int volume() {
        return volumeNow;
    }

    public int maxVolume() {
        return volumeMax;
    }

    public long position() {
        return clock.at(now());
    }

    /** Whether the song is moving on, as opposed to loading or standing still. */
    public boolean running() {
        return clock.running();
    }

    public boolean wantsPlaying() {
        synchronized (lock) {
            return want;
        }
    }

    /** How the current song is sent, for showing; null until that is settled. */
    public String sentAs() {
        return sentNo == current() ? sentAs : null;
    }

    public boolean converted() {
        return sentNo == current() && sentConverted;
    }

    /** Of the converted song. */
    public int sentRate() {
        return sentRate;
    }

    public int sentBits() {
        return sentBits;
    }

    /** The phone lost the network the device is on: there is no point in waiting for answers. */
    public void networkLost(String why) {
        synchronized (lock) {
            cut = why;
            changed();
        }
    }

    /** Lets go of the device. Returns at once; stop: silence it first. */
    public void close(boolean stop) {
        synchronized (lock) {
            closing = true;
            stopDevice = stop;
            dropped = true;
            changed();
        }
    }

    @Override
    public void close() {
        close(true);
    }

    private int limit(int v) {
        return Math.max(0, Math.min(volumeMax, v));
    }

    private int current() {
        synchronized (lock) {
            return songNo;
        }
    }

    private void changed() {
        wishes++;
        lock.notifyAll();
    }

    // ------------------------------------------------------------------ the worker

    private interface Event {
        void tell(Listener l);
    }

    /** no: the song it is about, or -1. */
    private void tell(final int no, final Event e) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                synchronized (lock) {
                    if (dropped || no >= 0 && no != songNo) return;
                }
                e.tell(listener);
            }
        });
    }

    private void tellMoved(int no) {
        toldOffset = clock.at(now()) - (double) now();
        tell(no, new Event() {
            @Override
            public void tell(Listener l) {
                l.onMoved();
            }
        });
    }

    private void tellNotice(int no, final String s) {
        tell(no, new Event() {
            @Override
            public void tell(Listener l) {
                l.onNotice(s);
            }
        });
    }

    private void work() {
        int done = -1;
        try {
            while (true) {
                String gone;
                synchronized (lock) {
                    while (!closing && wishes == done) {
                        long ms = nextPoll - now();
                        if (ms <= 0) break;
                        lock.wait(ms);
                    }
                    if (closing) break;
                    done = wishes;
                    gone = cut;
                }
                if (gone != null) {
                    lost(gone, false);
                    break;
                }
                try {
                    if (step()) done = -1;              // there may be more to do right away
                    heardAt = now();
                    fails = 0;
                } catch (Control.Fault e) {
                    heardAt = now();                    // it said no to a question: odd, but it is there
                    fails = 0;
                    nextPoll = now() + t.poll;
                } catch (IOException e) {
                    fails++;
                    if (fails >= 3 && now() - heardAt > t.lostAfter) {
                        lost("和裝置的連線中斷了", true);
                        break;
                    }
                    done = -1;
                    synchronized (lock) {
                        if (!closing) lock.wait(Math.min(700, t.poll));
                    }
                }
            }
            boolean stop;
            synchronized (lock) {
                stop = stopDevice;
            }
            if (stop && phase != IDLE) stopQuietly();
        } catch (InterruptedException ignored) {
        } finally {
            server.close();
        }
    }

    private void stopQuietly() {
        try {
            device.stop();
        } catch (IOException ignored) {
        }
        phase = IDLE;
    }

    private void lost(final String why, boolean stop) {
        final long pos = Math.max(0, heardPlace);
        synchronized (lock) {
            stopDevice = stop;
        }
        tell(-1, new Event() {
            @Override
            public void tell(Listener l) {
                l.onLost(pos, why);
            }
        });
    }

    /** Does the one thing that matters most right now; true if it changed something, false if it only asked. */
    private boolean step() throws IOException {
        CastSong s;
        int no, vol;
        boolean play;
        long to;
        synchronized (lock) {
            s = song;
            no = songNo;
            play = want;
            to = seek;
            vol = volume;
            volume = -1;
        }
        if (vol >= 0 && volumeNow >= 0) {
            volumeSetAt = now();
            try {
                device.setVolume(vol);
            } catch (Control.Fault ignored) {
            }
            return true;
        }
        if (phase != IDLE && deviceNo != no && !play) {
            halt();
            return true;
        }
        if (play && s != null && (phase == IDLE || deviceNo != no)) {
            load(s, no);
            return true;
        }
        if ((phase == RUNNING || phase == STARTING) && !play) {
            pauseDevice();
            return true;
        }
        if (phase == PAUSED && play) {
            order();
            try {
                device.play();
                phase(RUNNING);
            } catch (Control.Fault e) {
                phase(IDLE);                            // it forgot the song meanwhile: load it again
            }
            return true;
        }
        if (to >= 0) {
            if (phase == RUNNING || phase == PAUSED) {
                if (seekDevice(to, no)) taken(to);
                return true;
            }
            if (phase == STARTING) startAt = to;
            taken(to);
        }
        poll(s, no);
        return false;
    }

    /** That seek is done, unless there is a newer one. */
    private void taken(long to) {
        synchronized (lock) {
            if (seek == to) seek = -1;
        }
    }

    private void phase(int p) {
        phase = p;
        phaseAt = now();
        nextPoll = now() + t.quick;
        polls = 0;
    }

    /** A command is about to be given: what the device says shortly after may still be from before it. */
    private void order() {
        toldAt = now();
        obeyed = toldTwice = false;
    }

    private void halt() throws IOException {
        try {
            device.stop();
        } catch (Control.Fault ignored) {
        }
        phase(IDLE);
    }

    private void pauseDevice() throws IOException {
        order();
        if (phase == STARTING) {
            halt();
            return;
        }
        try {
            device.pause();
            phase(PAUSED);
        } catch (Control.Fault e) {
            halt();                                     // a device that can't pause: start over from here later
        }
    }

    private void load(CastSong s, int no) throws IOException {
        if (planNo != no) {
            planNo = no;
            stepAt = 0;
            steps = CastPlan.steps(s, sink);
            seekRefused = false;
        }
        while (stepAt < steps.size() && refused.contains(CastPlan.signature(s, steps.get(stepAt)))) stepAt++;
        if (stepAt >= steps.size()) {
            for (CastPlan.Step x : steps) refused.remove(CastPlan.signature(s, x));       // maybe it was a bad moment: try all again next time
            giveUp(no, "裝置不支援這個檔案");
            return;
        }
        CastPlan.Ready r;
        String cover = null;
        try {
            r = CastPlan.ready(s, steps.get(stepAt));
            byte[] jpeg = s.cover();
            if (jpeg != null) cover = server.add(new Bytes(jpeg), "image/jpeg", "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00f00000000000000000000000000000", "jpg", false);
        } catch (IOException | RuntimeException e) {          // about the file, not about the device
            String m = e.getMessage();
            if (steps.get(stepAt).how == CastPlan.Step.FILE) m = "讀不到檔案";
            giveUp(no, m == null ? "解碼失敗" : m);
            return;
        }
        url = server.add(r.content, r.mime, r.features, r.ext, true);
        path = url.substring(url.lastIndexOf('/'));
        String meta = CastPlan.meta(s, r, url, cover);
        sentAs = r.text;
        sentConverted = r.converted;
        sentRate = r.rate;
        sentBits = r.bits;
        sentNo = no;
        long from = clock.at(now());
        clock.rest(from);
        heardPlace = from;
        try {
            try {
                device.setUri(url, meta);
            } catch (Control.Fault e) {
                halt();                                 // some have to be stopped first
                device.setUri(url, meta);
            }
            try {
                device.play();
            } catch (Control.Fault e) {
                if (e.code != 701) throw e;             // "not now": it is still getting ready
                sleep(t.quick);
                device.play();
            }
        } catch (Control.Fault e) {
            refuse(s);
            return;
        }
        server.only(url, cover);                        // not before: some devices take a cut-off song for an error
        deviceNo = no;
        order();
        phase(STARTING);
        startAt = from >= 1000 ? from : -1;
        moved = blind = false;
        lastPlace = -1;
        strangers = 0;
        target = -1;
    }

    private void sleep(int ms) {
        synchronized (lock) {
            try {
                lock.wait(ms);
            } catch (InterruptedException ignored) {
            }
        }
    }

    /** Not like this: on to the next way of sending it. */
    private void refuse(CastSong s) {
        refused.add(CastPlan.signature(s, steps.get(stepAt)));
        stepAt++;
        phase(IDLE);
        nextPoll = 0;
    }

    private void giveUp(int no, final String why) {
        phase(IDLE);
        planNo = -1;
        synchronized (lock) {
            if (no != songNo) return;
            want = false;
        }
        tell(no, new Event() {
            @Override
            public void tell(Listener l) {
                l.onFailed(why);
            }
        });
    }

    private boolean seekDevice(long ms, int no) throws IOException {
        long whole = ms / 1000 * 1000;
        try {
            device.seek(whole);
        } catch (Control.Fault e) {
            if (e.code == 701 && now() - phaseAt < t.settle) {          // not ready yet: a little later
                sleep(t.quick);
                return false;
            }
            if (!seekRefused) tellNotice(no, "這個裝置不能跳到指定的位置");
            seekRefused = true;
            target = -1;
            return true;
        }
        if (phase == PAUSED) order();                                   // some start playing after a seek
        target = whole;
        targetUntil = now() + t.settle;
        heardPlace = whole;
        nextPoll = now() + t.quick;
        polls = 0;
        return true;
    }

    // ------------------------------------------------------------------ how it is doing

    private void poll(CastSong s, int no) throws IOException {
        int before;
        synchronized (lock) {
            before = wishes;
        }
        Control.State st = device.state();
        Control.Place pl = null;
        long t0 = now(), t1 = t0;
        if (phase != IDLE) {
            try {
                pl = device.place();
            } catch (Control.Fault e) {
                pl = new Control.Place();
            }
            t1 = now();
        }
        boolean news;
        synchronized (lock) {
            news = wishes != before;
        }
        if (!news && !(pl != null && stranger(pl))) judge(s, no, st, pl, t0, t1);
        askVolume();
        int wait = phase == IDLE ? t.idle : phase == PAUSED ? t.paused : phase == STARTING || ++polls < 8 ? t.quick : t.poll + t.poll / 7;
        if (phase == RUNNING && s != null && s.durationMs > 0) {        // be there when it ends
            long left = s.durationMs - clock.at(now());
            if (left < wait + t.quick) wait = (int) Math.max(t.quick, Math.min(wait, left));
        }
        if (nextPoll != 0 || phase != IDLE) nextPoll = now() + wait;
    }

    /** Whether the device plays something that isn't from us; then it isn't ours to control any more. */
    private boolean stranger(Control.Place pl) {
        boolean other = pl.uri.regionMatches(true, 0, "http://", 0, 7) && !pl.uri.contains(path) || pl.uri.regionMatches(true, 0, "https://", 0, 8);
        if (!other || now() - toldAt < t.settle || phase == STARTING) {
            strangers = 0;
            return false;
        }
        if (++strangers < 2) return true;
        phase = IDLE;
        lost("裝置正在播放別的內容", false);
        synchronized (lock) {
            closing = true;
        }
        return true;
    }

    private void judge(CastSong s, int no, Control.State st, Control.Place pl, long t0, long t1) throws IOException {
        boolean playing = st.transport.equals("PLAYING"), busy = st.transport.equals("TRANSITIONING"), paused = st.transport.startsWith("PAUSED"),
                stopped = st.transport.equals("STOPPED") || st.transport.equals("NO_MEDIA_PRESENT");
        boolean settling = now() - toldAt < t.settle;
        switch (phase) {
            case STARTING:
                long since = now() - phaseAt;
                // what it says at first may still be about the song before this one
                boolean ours = server.asked(url) && (since > t.settle || pl.uri.isEmpty() || pl.uri.contains(path));
                if (playing && ours) {
                    phase(RUNNING);
                    obeyed = true;
                    if (startAt >= 0) {
                        long to = startAt;
                        synchronized (lock) {
                            if (seek < 0) seek = to;                     // like any other seek, retried if it isn't ready yet
                            wishes++;
                        }
                        startAt = -1;
                    } else if (pl.ms > 0) place(no, pl, t0, t1);
                } else if (paused && ours && since > t.settle) {
                    remote(no, false, PAUSED);
                } else if (st.error && !busy && since > t.settle / 2 || since > (busy ? t.startBusy : t.startIdle)) {
                    if (!server.asked(url)) {
                        // it never came for the song, so another format won't help
                        stopQuietly();
                        lost("裝置連不到這支手機，可能是 Wi-Fi 不讓裝置互相連線", false);
                        synchronized (lock) {
                            closing = true;
                        }
                        return;
                    }
                    halt();
                    refuse(s);
                }
                break;
            case RUNNING:
                if (playing) {
                    obeyed = true;
                    if (atEnd(s, pl)) ended(no);
                    else place(no, pl, t0, t1);
                } else if (busy) {
                    clock.rest(clock.at(now()));
                } else if (paused || stopped) {
                    if (!obeyed && settling) break;
                    if (nearEnd(s, pl, paused)) ended(no);
                    else if (stopped && !moved && !blind && (st.error || now() - phaseAt < t.startIdle)) {
                        refuse(s);                                      // it tried, and got nowhere
                    } else if (!obeyed && !toldTwice) {
                        order();
                        toldTwice = true;
                        device.play();
                    } else remote(no, false, paused ? PAUSED : IDLE);
                }
                break;
            case PAUSED:
                if (paused) {
                    obeyed = true;
                    if (pl.ms > 0 && target < 0) heardPlace = pl.ms;
                } else if (stopped) {
                    if (!settling || obeyed) phase(IDLE);               // position kept; loaded again when it is to go on
                } else if (playing) {
                    if (!obeyed && settling) break;
                    if (!obeyed && !toldTwice) {
                        order();
                        toldTwice = true;
                        device.pause();
                    } else remote(no, true, RUNNING);
                }
                break;
            default:
                // started again at the device, after it was stopped there
                if (playing && !path.isEmpty() && deviceNo == no && now() - phaseAt > t.settle && device.place().uri.contains(path)) remote(no, true, RUNNING);
        }
    }

    /** The device moved on or stopped without being told to by us. */
    private void remote(int no, final boolean playing, int p) {
        synchronized (lock) {
            if (no != songNo) return;
            want = playing;
        }
        if (!playing) clock.rest(clock.at(now()));
        phase(p);
        obeyed = true;
        tell(no, new Event() {
            @Override
            public void tell(Listener l) {
                l.onRemote(playing);
            }
        });
    }

    private void place(int no, Control.Place pl, long t0, long t1) {
        boolean was = clock.running();
        if (target >= 0) {                                              // until the device's answers show the seek
            boolean there = pl.ms >= target - 1500 && pl.ms <= target + 1500 + now() - (targetUntil - t.settle);
            if (!there && now() < targetUntil) return;
            if (there) moved = true;
            target = -1;
        }
        if (pl.ms > 0 && lastPlace >= 0 && pl.ms != lastPlace) moved = true;
        boolean stuck = pl.ms == lastPlace || pl.ms < 0;
        if (pl.ms >= 0 || lastPlace < 0) lastPlace = pl.ms;
        if (!moved && stuck && !blind && now() - phaseAt > t.blindAfter) {
            blind = true;                                               // it doesn't tell: count for ourselves
            clock.run(clock.at(now()) + (was ? 0 : t.blindAfter), now());
        } else if (blind && !was) {
            clock.run(clock.at(now()), now());
        } else if (!blind && pl.ms > 0) {
            clock.answer(pl.ms, pl.fraction, t0, t1);
            heardPlace = pl.ms;
        }
        if (blind) {
            if (moved) blind = false;
            heardPlace = clock.at(now());
        }
        double off = clock.at(now()) - (double) now();
        if (clock.running() && (!was || Math.abs(off - toldOffset) > 800)) tellMoved(no);
    }

    private long length(CastSong s, Control.Place pl) {
        return s != null && s.durationMs > 0 ? s.durationMs : pl == null ? -1 : pl.durationMs;
    }

    /** paused: it takes more to believe that it isn't just paused. */
    private boolean nearEnd(CastSong s, Control.Place pl, boolean paused) {
        long len = length(s, pl);
        if (len <= 0) return !paused && server.finished(url);
        return clock.at(now()) >= len - Math.min(paused ? t.endSlack / 4 : t.endSlack, len / 3);
    }

    /** Still "playing", but there is nothing left to play. */
    private boolean atEnd(CastSong s, Control.Place pl) {
        long len = length(s, pl);
        return len > 0 && clock.running() && clock.at(now()) > len + t.endSlack && (pl.ms <= 0 || pl.ms >= len - t.endSlack);
    }

    private void ended(int no) {
        phase(IDLE);
        synchronized (lock) {
            if (no != songNo) return;
            want = false;                                               // the listener says what comes next
        }
        tell(no, new Event() {
            @Override
            public void tell(Listener l) {
                l.onEnded();
            }
        });
    }

    private void askVolume() throws IOException {
        if (volumeNow < 0 || now() - volumeAt < t.idle || now() - volumeSetAt < t.settle) return;
        volumeAt = now();
        final int v;
        try {
            v = limit(device.volume());
        } catch (Control.Fault e) {
            return;
        }
        synchronized (lock) {
            if (volume >= 0 || v == volumeNow) return;
            volumeNow = v;
        }
        tell(-1, new Event() {
            @Override
            public void tell(Listener l) {
                l.onVolume(v);
            }
        });
    }

    private static final class Bytes implements MediaServer.Content {
        private final byte[] b;

        Bytes(byte[] b) {
            this.b = b;
        }

        @Override
        public long length() {
            return b.length;
        }

        @Override
        public void send(java.io.OutputStream out, long from, long count) throws IOException {
            out.write(b, (int) from, (int) count);
        }
    }
}
