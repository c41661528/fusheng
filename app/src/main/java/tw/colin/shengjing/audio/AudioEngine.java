package tw.colin.shengjing.audio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.nio.ByteBuffer;

/**
 * Decodes one song with MediaExtractor + MediaCodec and plays it through an AudioTrack in float, at the file's
 * own sample rate. Every decoded frame also goes into a {@link PcmRing} addressed by song frame, so the
 * analysis can read exactly what is being heard.
 */
public final class AudioEngine {
    private static final String TAG = "AudioEngine";

    public interface Listener {
        void onFormat(Format f);

        void onEnded();

        void onError(String message);
    }

    /** What the decoder delivers and how the track plays it. */
    public static final class Format {
        public String mime = "";
        public String decoder = "";
        public int rate;
        public int channels;
        public int pcmEncoding;
        public int trackRate;
        public int trackChannels;
        public long durationUs;
    }

    public final PcmRing ring = new PcmRing(1 << 19);   // ~5 s at 96 kHz

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final Object lock = new Object();

    private volatile Worker worker;       // selected song, also read by the analyzer
    private Worker decoding;              // actual owner of the decoder, guarded by lock
    private volatile float volume = 1f;

    public AudioEngine(Context ctx, Listener l) {
        this.ctx = ctx.getApplicationContext();
        this.listener = l;
    }

    /** Starts decoding uri from startMs. Any previous song is stopped first. */
    public void open(Uri uri, long startMs, boolean play) {
        Worker w = new Worker(uri, startMs * 1000L, play);
        select(w);
        w.start();
    }

    public void close() {
        select(null);
    }

    private void select(Worker next) {
        Worker old;
        synchronized (lock) {
            old = worker;
            if (old != null) old.stop = true;
            worker = next;
        }
        if (old != null) old.interrupt();
    }

    public boolean isOpen() {
        return worker != null;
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

    public void seekTo(long ms) {
        Worker w = worker;
        if (w != null) w.seek(Math.max(0, ms) * 1000L);
    }

    public void setVolume(float v) {
        volume = Math.max(0, Math.min(1, v));
        Worker w = worker;
        if (w != null) w.applyVolume();
    }

    public float volume() {
        return volume;
    }

    /** Song position being heard now, ms; -1 when nothing is open. */
    public long positionMs() {
        Worker w = worker;
        if (w == null) return -1;
        long target = w.seekTargetUs;
        if (target >= 0) return target / 1000;       // on its way there: don't jump back to the old place meanwhile
        int rate = w.rate;
        if (rate <= 0) return w.startUs / 1000;
        return w.playedFrame() * 1000L / rate;
    }

    /** Song frame being heard now (for the ring), -1 if unknown. */
    public long playedFrame() {
        Worker w = worker;
        return w == null || w.rate <= 0 ? -1 : w.playedFrame();
    }

    public int sampleRate() {
        Worker w = worker;
        return w == null ? 0 : w.rate;
    }

    /** Number of seeks so far: changes whenever the played stream jumps. */
    public int epoch() {
        Worker w = worker;
        return w == null ? 0 : w.epoch;
    }

    public Format format() {
        Worker w = worker;
        return w == null ? null : w.fmt;
    }

    /** The AudioTrack in use (for routing / device info), or null. */
    public AudioTrack track() {
        Worker w = worker;
        return w == null ? null : w.track;
    }

    // ------------------------------------------------------------------------------------------

    private final class Worker extends Thread {
        final Uri uri;
        final long startUs;
        volatile boolean stop, playing, ended;
        volatile long pendingSeekUs = -1;
        /** Where a seek is heading, until playback has restarted from there. */
        volatile long seekTargetUs = -1;
        volatile int rate;
        volatile AudioTrack track;
        volatile Format fmt;
        volatile int epoch;
        // song frame of track frame 0 since the last flush, and the head position read right after it
        volatile long baseFrame;
        volatile long headBase;
        volatile long writtenSinceBase;
        boolean padded;

        Worker(Uri uri, long startUs, boolean play) {
            super("decoder");
            this.uri = uri;
            this.startUs = startUs;
            this.playing = play;
        }

        void setPlaying(boolean p) {
            playing = p;
            AudioTrack t = track;
            if (t != null) {
                try {
                    if (p && !ended && !stop) t.play();
                    else t.pause();
                } catch (IllegalStateException ignored) {
                }
            }
            synchronized (this) {
                notifyAll();
            }
        }

        void seek(long us) {
            seekTargetUs = us;
            pendingSeekUs = us;
            ended = false;
            synchronized (this) {
                notifyAll();
            }
        }

        void applyVolume() {
            AudioTrack t = track;
            if (t != null) {
                try {
                    t.setVolume(volume);
                } catch (IllegalStateException ignored) {
                }
            }
        }

        long playedFrame() {
            AudioTrack t = track;
            long head = 0;
            if (t != null) {
                try {
                    head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                } catch (IllegalStateException ignored) {
                }
            }
            long d = head - headBase;
            if (d < 0) d = 0;
            if (d > writtenSinceBase) d = writtenSinceBase;
            return baseFrame + d;
        }

        @Override
        public void run() {
            // Codec teardown can stall for hundreds of ms. Wait on the incoming decoder
            // instead of the UI thread. Rapid skips all wait for the actual owner, never
            // for another waiter that can itself be cancelled.
            Worker previous;
            synchronized (lock) {
                if (worker != this) return;
                previous = decoding;
            }
            if (previous != null) {
                try {
                    previous.join(1500);
                } catch (InterruptedException cancelled) {
                    return;
                }
                if (previous.isAlive()) previous.setPlaying(false);  // silence a stuck decoder before takeover
            }
            synchronized (lock) {
                if (worker != this) return;
                decoding = this;
            }
            try {
                playSong();
            } finally {
                synchronized (lock) {
                    if (decoding == this) decoding = null;
                }
            }
        }

        private void playSong() {
            MediaExtractor ex = new MediaExtractor();
            MediaCodec codec = null;
            try {
                ex.setDataSource(ctx, uri, null);
                if (stop) return;
                int ti = -1;
                MediaFormat mf = null;
                for (int i = 0; i < ex.getTrackCount(); i++) {
                    MediaFormat f = ex.getTrackFormat(i);
                    String m = f.getString(MediaFormat.KEY_MIME);
                    if (m != null && m.startsWith("audio/")) {
                        ti = i;
                        mf = f;
                        break;
                    }
                }
                if (ti < 0) throw new IllegalStateException("檔案裡沒有音訊");
                ex.selectTrack(ti);
                String mime = mf.getString(MediaFormat.KEY_MIME);
                Format f = new Format();
                f.mime = mime;
                f.durationUs = mf.containsKey(MediaFormat.KEY_DURATION) ? mf.getLong(MediaFormat.KEY_DURATION) : 0;
                codec = MediaCodec.createDecoderByType(mime);
                f.decoder = codec.getName();
                boolean configured = false;
                // Ask for float output so 24-bit sources keep their resolution (not for raw PCM, whose
                // "decoder" takes the encoding key as the input layout)
                if (Build.VERSION.SDK_INT >= 24 && !MediaFormat.MIMETYPE_AUDIO_RAW.equals(mime)) {
                    try {
                        MediaFormat ff = ex.getTrackFormat(ti);
                        ff.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT);
                        codec.configure(ff, null, null, 0);
                        configured = true;
                    } catch (Exception e) {
                        codec.release();
                        codec = MediaCodec.createDecoderByType(mime);
                    }
                }
                if (!configured) codec.configure(mf, null, null, 0);
                codec.start();
                if (stop) return;
                fmt = f;
                decode(ex, codec, f, mf);
            } catch (final Exception e) {
                if (!stop) {
                    Log.w(TAG, "decode failed", e);
                    final String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (worker == Worker.this) listener.onError(msg);
                        }
                    });
                }
            } finally {
                // Silence queued audio before any potentially slow codec teardown.
                AudioTrack t = track;
                track = null;
                if (t != null) {
                    try {
                        t.pause();
                        t.flush();
                    } catch (Exception ignored) {
                    }
                    try {
                        t.release();
                    } catch (Exception ignored) {
                    }
                }
                if (codec != null) {
                    try {
                        codec.stop();
                    } catch (Exception ignored) {
                    }
                    try {
                        codec.release();
                    } catch (Exception ignored) {
                    }
                }
                ex.release();
            }
        }

        // A vendor codec can outlive the join timeout. Do not let a late response
        // overwrite the next song's samples or reset its position.
        private void resetRing() {
            synchronized (ring) {
                if (!stop) ring.reset(baseFrame);
            }
        }

        private void decode(MediaExtractor ex, MediaCodec codec, Format f, MediaFormat inFmt) throws Exception {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int encoding = AudioFormat.ENCODING_PCM_16BIT;
            int channels = inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            rate = inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            boolean inEos = false, outEos = false;
            long discardUntilUs = -1;
            float[] stereo = new float[0];
            float[] out = new float[0];

            beginAt(ex, codec, startUs, false);
            discardUntilUs = startUs;

            while (!stop) {
                long seekUs = pendingSeekUs;
                if (seekUs >= 0) {
                    pendingSeekUs = -1;
                    beginAt(ex, codec, seekUs, true);
                    discardUntilUs = seekUs;
                    inEos = outEos = false;
                    ended = false;
                    continue;
                }
                if (outEos) {
                    waitForDrain();
                    continue;
                }
                if (!playing && track != null && writtenSinceBase > 0 && bufferedFrames() > rate / 2) {
                    synchronized (this) {
                        if (!playing && pendingSeekUs < 0 && !stop) wait(100);
                    }
                    continue;
                }
                if (!inEos) {
                    int ii = codec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(ii);
                        int n = ib == null ? -1 : ex.readSampleData(ib, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 5000);
                if (stop) return;
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    int newRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    encoding = Build.VERSION.SDK_INT >= 24 && of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                    if (newRate != rate || track == null) {
                        long songFrame = playedFrame();
                        long us = rate > 0 ? songFrame * 1000000L / rate : 0;
                        rate = newRate;
                        makeTrack(Math.min(2, channels));
                        baseFrame = us * rate / 1000000L;
                        resetRing();
                    }
                    f.rate = rate;
                    f.channels = channels;
                    f.pcmEncoding = encoding;
                    f.trackRate = rate;
                    f.trackChannels = Math.min(2, channels);
                    final Format pub = f;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (worker == Worker.this) listener.onFormat(pub);
                        }
                    });
                    continue;
                }
                if (oi < 0) continue;
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outEos = true;
                ByteBuffer ob = codec.getOutputBuffer(oi);
                if (ob != null && info.size > 0) {
                    if (track == null) {     // decoder never announced a format
                        makeTrack(Math.min(2, channels));
                        f.rate = f.trackRate = rate;
                        f.channels = channels;
                        f.trackChannels = Math.min(2, channels);
                        f.pcmEncoding = encoding;
                    }
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    int frames = PcmConvert.frames(info.size, encoding, channels);
                    int skip = 0;
                    if (discardUntilUs >= 0) {
                        long endUs = info.presentationTimeUs + frames * 1000000L / rate;
                        if (endUs <= discardUntilUs) skip = frames;
                        else if (info.presentationTimeUs < discardUntilUs)
                            skip = (int) ((discardUntilUs - info.presentationTimeUs) * rate / 1000000L);
                        if (skip < frames) discardUntilUs = -1;
                    }
                    int keep = frames - skip;
                    if (keep > 0) {
                        if (skip > 0) ob.position(info.offset + skip * channels * PcmConvert.bytesPerSample(encoding));
                        if (stereo.length < keep * 2) stereo = new float[keep * 2];
                        PcmConvert.toStereo(ob, encoding, channels, keep, stereo, 0);
                        synchronized (ring) {
                            if (stop) return;
                            ring.write(stereo, 0, keep);
                        }
                        int tc = track.getChannelCount();
                        if (tc == 1) {
                            if (out.length < keep) out = new float[keep];
                            for (int i = 0; i < keep; i++) out[i] = stereo[i * 2];
                            writeAll(out, 0, keep);
                        } else {
                            writeAll(stereo, 0, keep * 2);
                        }
                        writtenSinceBase += keep;
                    }
                }
                codec.releaseOutputBuffer(oi, false);
            }
        }

        private long bufferedFrames() {
            AudioTrack t = track;
            if (t == null) return 0;
            long head = (t.getPlaybackHeadPosition() & 0xFFFFFFFFL) - headBase;
            return writtenSinceBase - Math.max(0, head);
        }

        /**
         * Seeks the extractor and restarts from song time us. The AudioTrack is replaced with a fresh one:
         * after pause/flush (and after a track has played to its end) some devices keep reporting the old
         * play-head position for a while, which froze the position and the analysis after a replay or seek.
         * A new track always starts counting from 0.
         */
        private void beginAt(MediaExtractor ex, MediaCodec codec, long us, boolean flushCodec) {
            if (us > 0 || flushCodec) ex.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            if (flushCodec) codec.flush();
            padded = false;
            AudioTrack t = track;
            if (t != null) makeTrack(t.getChannelCount());
            writtenSinceBase = 0;
            baseFrame = rate > 0 ? us * rate / 1000000L : 0;
            resetRing();
            epoch++;
            if (flushCodec && pendingSeekUs < 0) seekTargetUs = -1;
        }

        private void makeTrack(int ch) {
            AudioTrack old = track;
            if (old != null) {
                try {
                    old.pause();
                    old.flush();
                } catch (Exception ignored) {
                }
                old.release();
            }
            int mask = ch == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_FLOAT);
            int bytesPerFrame = 4 * ch;
            int want = Math.max(min * 2, rate / 4 * bytesPerFrame);      // at least 250 ms
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(rate)
                            .setChannelMask(mask)
                            .build())
                    .setBufferSizeInBytes(want)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            t.setVolume(volume);
            headBase = 0;
            writtenSinceBase = 0;
            track = t;
            if (playing && !stop) t.play();
        }

        /** Non-blocking writes so pause / seek / stop stay responsive. */
        private void writeAll(float[] data, int off, int len) throws InterruptedException {
            while (len > 0 && !stop && pendingSeekUs < 0) {
                AudioTrack t = track;
                if (t == null) return;
                int n = t.write(data, off, len, AudioTrack.WRITE_NON_BLOCKING);
                if (n < 0) throw new IllegalStateException("AudioTrack write " + n);
                off += n;
                len -= n;
                if (len > 0) {
                    synchronized (this) {
                        wait(playing ? 8 : 50);
                    }
                }
            }
        }

        /**
         * Everything is written: wait for the track to play it out, then report the end once. A little
         * silence goes in after the last frame so a short tail isn't left below the track's start threshold
         * (no stop(), which leaves the play-head unreliable on some devices).
         */
        private void waitForDrain() throws InterruptedException {
            AudioTrack t = track;
            if (t == null || ended) {
                synchronized (this) {
                    if (pendingSeekUs < 0 && !stop) wait(100);
                }
                return;
            }
            if (!padded) {
                padded = true;
                int ch = t.getChannelCount();
                float[] zeros = new float[Math.max(1, rate / 4) * ch];
                writeAll(zeros, 0, zeros.length);     // not counted in writtenSinceBase
            }
            long head = (t.getPlaybackHeadPosition() & 0xFFFFFFFFL) - headBase;
            if (head >= writtenSinceBase - 16) {
                ended = true;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (worker == Worker.this) listener.onEnded();
                    }
                });
                return;
            }
            synchronized (this) {
                wait(20);
            }
        }
    }
}
