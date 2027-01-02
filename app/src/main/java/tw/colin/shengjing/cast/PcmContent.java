package tw.colin.shengjing.cast;

import java.io.IOException;
import java.io.OutputStream;

/**
 * A song as a WAV file, or as bare samples the way DLNA wants them (L16, high byte first), made while it is being sent.
 * Its length is known beforehand and it can be read from any byte on, so the device can jump around in it.
 */
final class PcmContent implements MediaServer.Content {
    static final int HEADER = 44;
    /** Beyond this a WAV file can't say how long it is. */
    static final long MAX_DATA = 0xFFFFFFFFL - 64;

    private final PcmSource.Opener song;
    private final int rate, bits;
    private final long frames;
    private final boolean wav, dither;

    /** sourceBits: what the song has, 0 if it isn't a whole number of bits (lossy or floating point). */
    PcmContent(PcmSource.Opener song, int rate, int bits, long frames, boolean wav, int sourceBits, boolean resampled) {
        this.song = song;
        this.rate = rate;
        this.bits = bits;
        this.frames = frames;
        this.wav = wav;
        this.dither = bits == 16 && (resampled || sourceBits != 16);
    }

    static long size(long frames, int bits) {
        return frames * 2 * (bits / 8);
    }

    @Override
    public long length() {
        return (wav ? HEADER : 0) + size(frames, bits);
    }

    byte[] header() {
        long data = size(frames, bits);
        byte[] h = new byte[HEADER];
        text(h, 0, "RIFF");
        le(h, 4, data + HEADER - 8, 4);
        text(h, 8, "WAVEfmt ");
        le(h, 16, 16, 4);
        le(h, 20, 1, 2);
        le(h, 22, 2, 2);
        le(h, 24, rate, 4);
        le(h, 28, (long) rate * 2 * (bits / 8), 4);
        le(h, 32, 2 * (bits / 8), 2);
        le(h, 34, bits, 2);
        text(h, 36, "data");
        le(h, 40, data, 4);
        return h;
    }

    private static void text(byte[] b, int p, String s) {
        for (int i = 0; i < s.length(); i++) b[p + i] = (byte) s.charAt(i);
    }

    private static void le(byte[] b, int p, long v, int n) {
        for (int i = 0; i < n; i++) b[p + i] = (byte) (v >> (8 * i));
    }

    @Override
    public void send(OutputStream out, long from, long count) throws IOException {
        if (wav && from < HEADER) {
            int n = (int) Math.min(count, HEADER - from);
            out.write(header(), (int) from, n);
            from += n;
            count -= n;
        }
        if (count <= 0) return;
        if (wav) from -= HEADER;
        int bytes = 2 * (bits / 8), skip = (int) (from % bytes);
        long frame = from / bytes;
        float[] lr = new float[4096 * 2];
        byte[] b = new byte[4096 * bytes];
        PcmSource s = song.open();
        try {
            if (s.rate() != rate) s = new Resampler(s, rate);
            s.seek(frame);
            boolean end = false;
            while (count > 0) {
                int n = end ? -1 : s.read(lr, 0, 4096);
                if (n <= 0) {               // the decoder had less than the file promised
                    end = true;
                    n = 4096;
                    java.util.Arrays.fill(lr, 0);
                }
                pack(lr, n, frame, b, end);
                frame += n;
                int k = (int) Math.min(count, n * bytes - skip);
                out.write(b, skip, k);
                count -= k;
                skip = 0;
            }
        } finally {
            s.close();
        }
    }

    private void pack(float[] lr, int n, long frame, byte[] b, boolean silence) {
        int bps = bits / 8;
        double full = 1L << (bits - 1);
        for (int i = 0; i < n * 2; i++) {
            double v = lr[i] * full;
            if (dither && !silence) v += noise(frame * 2 + i);
            long x = Math.round(Math.max(-full, Math.min(full - 1, v)));
            for (int k = 0; k < bps; k++) b[i * bps + k] = (byte) (x >> (8 * (wav ? k : bps - 1 - k)));
        }
    }

    /** Dither of up to one step either way, always the same one for the same sample. */
    private static double noise(long i) {
        long z = (i + 1) * 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z ^= z >>> 31;
        return ((z & 0xFFFFFFFFL) - (z >>> 32)) / 4294967296.0;
    }
}
