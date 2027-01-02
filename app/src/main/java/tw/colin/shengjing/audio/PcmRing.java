package tw.colin.shengjing.audio;

import java.util.Arrays;

/**
 * The most recent decoded stereo frames, addressed by their frame number in the song, so the analysis
 * can read exactly what the speaker is playing now. Thread-safe.
 */
public final class PcmRing {
    private final int cap;
    private final float[] buf;      // interleaved L R
    private long start;             // song frame of the oldest frame held
    private long end;               // song frame after the newest frame held

    public PcmRing(int capacityFrames) {
        cap = capacityFrames;
        buf = new float[capacityFrames * 2];
    }

    public int capacity() {
        return cap;
    }

    /** Forget everything; the next write starts at song frame {@code frame}. */
    public synchronized void reset(long frame) {
        start = end = frame;
    }

    public synchronized long end() {
        return end;
    }

    public synchronized long start() {
        return start;
    }

    public synchronized void write(float[] lr, int frameOff, int frames) {
        if (frames <= 0) return;
        // An oversized write only leaves its tail. Copy at most two spans under the lock.
        int n = Math.min(frames, cap);
        int skip = frames - n;
        int pos = (int) ((end + skip) % cap);
        int first = Math.min(n, cap - pos);
        System.arraycopy(lr, (frameOff + skip) * 2, buf, pos * 2, first * 2);
        if (first < n) System.arraycopy(lr, (frameOff + skip + first) * 2, buf, 0, (n - first) * 2);
        end += frames;
        if (end - start > cap) start = end - cap;
    }

    /**
     * Copies frames [from, from+frames) into out (interleaved). Returns how many frames at the start of out
     * were not available (before the oldest held frame), filled with zeros; -1 if the end isn't written yet.
     */
    public synchronized int read(long from, int frames, float[] out) {
        if (from + frames > end) return -1;
        int missing = (int) Math.min(frames, Math.max(0L, start - from));
        if (missing > 0) Arrays.fill(out, 0, missing * 2, 0f);
        int n = frames - missing;
        if (n > 0) {
            int pos = (int) ((from + missing) % cap);
            int first = Math.min(n, cap - pos);
            System.arraycopy(buf, pos * 2, out, missing * 2, first * 2);
            if (first < n) System.arraycopy(buf, 0, out, (missing + first) * 2, (n - first) * 2);
        }
        return missing;
    }
}
