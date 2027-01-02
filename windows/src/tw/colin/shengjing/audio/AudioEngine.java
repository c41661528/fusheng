package tw.colin.shengjing.audio;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.swing.SwingUtilities;

import tw.colin.shengjing.Ffmpeg;
import tw.colin.shengjing.win.AudioOut;
import tw.colin.shengjing.win.Com;

/**
 * Plays one song: FFmpeg decodes it to 32-bit float at the file's own sample rate, WASAPI plays it. Every frame also goes
 * into a {@link PcmRing} addressed by song frame, so the analysis reads exactly what is being heard. To the analysis
 * (LiveAnalyzer, shared with the Android app) this looks the same as the engine on the phone.
 */
public final class AudioEngine {
    public interface Listener {
        void onFormat(Format f);

        void onEnded();

        void onError(String message);

        /** The device went away: playback has been paused. */
        void onDeviceLost();
    }

    public static final class Format {
        public int rate, channels;
        public String device = "";
        public int deviceRate, deviceChannels;
    }

    /** What to play. */
    public static final class Source {
        final String path;
        final int rate, channels;

        public Source(String path, int fileRate, int channels) {
            this.path = path;
            this.rate = fileRate > 192000 ? 176400 : fileRate;          // DSD: far above what a mixer takes
            this.channels = Math.max(1, channels);
        }
    }

    public final PcmRing ring = new PcmRing(1 << 19);

    private final Listener listener;
    private volatile Worker worker;
    private volatile float volume = 1f;

    public AudioEngine(Listener l) {
        listener = l;
    }

    public void open(Source s, long startMs, boolean play) {
        close();
        Worker w = new Worker(s, startMs * 1000L, play);
        worker = w;
        w.start();
    }

    public void close() {
        Worker w = worker;
        worker = null;
        if (w != null) w.shutdown();
    }

    public boolean isOpen() {
        Worker w = worker;
        return w != null && w.isAlive();
    }

    public void play() {
        Worker w = worker;
        if (w != null) w.setPlaying(true);
    }

    public void pause() {
        Worker w = worker;
        if (w != null) w.setPlaying(false);
    }

    public boolean isPlaying() {
        Worker w = worker;
        return w != null && w.playing && !w.ended;
    }

    /** Really moving on, as opposed to loading. */
    public boolean isSounding() {
        Worker w = worker;
        return w != null && w.playing && !w.ended && w.seekTargetUs < 0;
    }

    public void seekTo(long ms) {
        Worker w = worker;
        if (w != null) w.seek(Math.max(0, ms) * 1000L);
    }

    public void setVolume(float v) {
        volume = Math.max(0, Math.min(1, v));
        Worker w = worker;
        if (w != null) w.wake();
    }

    public float volume() {
        return volume;
    }

    /** Song position being heard now, ms; -1 when nothing is open. */
    public long positionMs() {
        Worker w = worker;
        if (w == null) return -1;
        long target = w.seekTargetUs;
        if (target >= 0) return target / 1000;
        return w.playedFrame() * 1000L / w.src.rate;
    }

    public long playedFrame() {
        Worker w = worker;
        return w == null ? -1 : w.playedFrame();
    }

    public int sampleRate() {
        Worker w = worker;
        return w == null ? 0 : w.src.rate;
    }

    public int epoch() {
        Worker w = worker;
        return w == null ? 0 : w.epoch;
    }

    public Format format() {
        Worker w = worker;
        return w == null ? null : w.fmt;
    }

    // ------------------------------------------------------------------------------------------

    /** Keeps about two seconds of decoded sound ready, so a slow disk is not heard. */
    private static final class Decoder extends Thread {
        private static final int CHUNK = 8192;
        static final float[] END = new float[0];
        final ArrayBlockingQueue<float[]> ready;
        private final Process p;
        private final int channels;
        private volatile boolean stop;
        volatile boolean failed;

        Decoder(Source s, long us) throws IOException {
            super("decoder");
            setDaemon(true);
            channels = s.channels;
            ready = new ArrayBlockingQueue<>(Math.max(8, s.rate * 2 / CHUNK));
            p = Ffmpeg.decode(s.path, us, s.rate, s.channels);
            start();
        }

        @Override
        public void run() {
            boolean any = false;
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[CHUNK * channels * 4];
                while (!stop) {
                    int n = in.readNBytes(b, 0, b.length);
                    int frames = PcmConvert.frames(n, PcmConvert.PCM_FLOAT, channels);
                    if (frames > 0) {
                        any = true;
                        float[] lr = new float[frames * 2];
                        PcmConvert.toStereo(ByteBuffer.wrap(b, 0, n), PcmConvert.PCM_FLOAT, channels, frames, lr, 0);
                        put(lr);
                    }
                    if (n < b.length) break;
                }
                if (!stop && !any && p.waitFor() != 0) failed = true;
            } catch (IOException e) {
                failed = !any;
            } catch (InterruptedException ignored) {
            }
            try {
                put(END);
            } catch (InterruptedException ignored) {
            }
        }

        private void put(float[] x) throws InterruptedException {
            while (!stop && !ready.offer(x, 200, TimeUnit.MILLISECONDS)) ;
        }

        void close() {
            stop = true;
            p.destroyForcibly();
            interrupt();
        }
    }

    private final class Worker extends Thread {
        final Source src;
        final long startUs;
        private final AudioOut out = new AudioOut();
        volatile boolean stop, playing, ended;
        volatile long pendingSeekUs = -1;
        /** Where playback is heading, until it has started from there. */
        volatile long seekTargetUs;
        volatile int epoch;
        volatile Format fmt;
        // the last reading of the device's clock; in between, time goes on by itself
        private long baseFrame, written;
        private long readFrame, readNanos;
        private boolean running;

        private Decoder dec;
        private float[] chunk;
        private int chunkPos;
        private boolean eof;
        private float shownVolume = -1;

        Worker(Source s, long startUs, boolean play) {
            super("player");
            setDaemon(true);
            setPriority(MAX_PRIORITY);
            src = s;
            this.startUs = startUs;
            seekTargetUs = startUs;
            playing = play;
            readFrame = startUs * s.rate / 1000000L;
        }

        synchronized void wake() {
            notifyAll();
        }

        void setPlaying(boolean p) {
            if (p && ended) seek(0);
            playing = p;
            wake();
        }

        void seek(long us) {
            seekTargetUs = us;
            pendingSeekUs = us;
            ended = false;
            wake();
        }

        synchronized long playedFrame() {
            long f = readFrame;
            if (running) f += Math.min(src.rate / 4, (System.nanoTime() - readNanos) * src.rate / 1000000000L);
            return Math.max(baseFrame, Math.min(baseFrame + written, f));
        }

        private synchronized void readClock(boolean moving) {
            long f = baseFrame + Math.round(out.heard() * src.rate);
            if (moving && running) f = Math.max(f, readFrame);
            readFrame = f;
            readNanos = System.nanoTime();
            running = moving;
        }

        void shutdown() {
            stop = true;
            wake();
            try {
                join(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void post(Runnable r) {
            SwingUtilities.invokeLater(() -> {
                if (worker == Worker.this) r.run();
            });
        }

        @Override
        public void run() {
            AudioOut.enter();
            try {
                openDevice();
                beginAt(startUs);
                play();
            } catch (InterruptedException ignored) {
            } catch (IOException e) {
                if (!stop) post(() -> listener.onError("無法啟動解碼器"));
            } catch (Com.ComException e) {
                if (!stop) post(() -> listener.onError(e.hr == 0x80070490 ? "沒有播放裝置" : "播放裝置不能用（" + e.getMessage() + "）"));
            } catch (RuntimeException e) {
                if (!stop) post(() -> listener.onError(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            } finally {
                if (dec != null) dec.close();
                try {
                    out.close();
                } finally {
                    AudioOut.leave();
                }
            }
        }

        private void openDevice() {
            out.open(src.rate);
            shownVolume = -1;
            Format f = new Format();
            f.rate = src.rate;
            f.channels = src.channels;
            f.device = out.name;
            f.deviceRate = out.mixRate;
            f.deviceChannels = out.mixChannels;
            fmt = f;
            post(() -> listener.onFormat(f));
        }

        private void beginAt(long us) throws IOException {
            if (dec != null) dec.close();
            out.flush();
            synchronized (this) {
                running = false;
                written = 0;
                baseFrame = readFrame = us * src.rate / 1000000L;
            }
            ring.reset(baseFrame);
            epoch++;
            chunk = null;
            eof = false;
            dec = new Decoder(src, us);
        }

        private void play() throws IOException, InterruptedException {
            long lastCheck = System.nanoTime();
            while (!stop) {
                try {
                    long seek = pendingSeekUs;
                    if (seek >= 0) {
                        pendingSeekUs = -1;
                        beginAt(seek);
                        continue;
                    }
                    if (System.nanoTime() - lastCheck > 1_000_000_000L) {
                        lastCheck = System.nanoTime();
                        String now = AudioOut.defaultId();
                        if (!now.isEmpty() && !now.equals(out.id)) {
                            moveDevice();
                            continue;
                        }
                    }
                    if (shownVolume != volume) out.setVolume(shownVolume = volume);
                    boolean wrote = fill();
                    if (dec.failed) throw new IllegalStateException("檔案讀不出聲音");
                    // start only once there is something to hear, so the clock does not run ahead
                    if (playing && !ended && (written > 0 || eof)) {
                        out.start();
                        readClock(true);
                        if (pendingSeekUs < 0) seekTargetUs = -1;
                    } else {
                        out.pause();
                        readClock(false);
                        if (written > 0 && pendingSeekUs < 0) seekTargetUs = -1;
                    }
                    if (eof && !ended && playing && readFrame >= baseFrame + written - 16) {
                        ended = true;
                        out.pause();
                        post(listener::onEnded);
                    }
                    synchronized (this) {
                        if (!stop && pendingSeekUs < 0) wait(!playing || ended ? 100 : wrote || written == 0 ? 4 : 10);
                    }
                } catch (Com.ComException e) {
                    if (stop) return;
                    moveDevice();                                      // unplugged, or its format was changed in Windows
                }
            }
        }

        /** Goes on from the same place on the device that Windows plays to now; paused if the old one was unplugged. */
        private void moveDevice() throws IOException {
            long us = seekTargetUs >= 0 ? seekTargetUs : playedFrame() * 1000000L / src.rate;
            boolean unplugged = !out.present();
            if (unplugged && playing) {
                playing = false;
                post(listener::onDeviceLost);
            }
            seekTargetUs = us;
            openDevice();
            beginAt(us);
        }

        private boolean fill() {
            int room = out.space();
            boolean wrote = false;
            while (room > 0 && !eof) {
                if (chunk == null) {
                    chunk = dec.ready.poll();
                    chunkPos = 0;
                    if (chunk == null) break;
                    if (chunk == Decoder.END) {
                        eof = true;
                        int quiet = Math.min(room, src.rate / 20);      // so the very last frames are played out for certain
                        out.write(new float[quiet * 2], 0, quiet);
                        break;
                    }
                }
                int n = Math.min(room, chunk.length / 2 - chunkPos);
                ring.write(chunk, chunkPos, n);
                out.write(chunk, chunkPos, n);
                synchronized (this) {
                    written += n;
                }
                chunkPos += n;
                room -= n;
                wrote = true;
                if (chunkPos * 2 >= chunk.length) chunk = null;
            }
            return wrote;
        }
    }
}
