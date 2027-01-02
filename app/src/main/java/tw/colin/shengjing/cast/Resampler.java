package tw.colin.shengjing.cast;

import java.io.IOException;

/**
 * Another sample rate, for devices that can't take the song's own: a windowed-sinc filter that keeps everything up to
 * about 92 % of the lower of the two limits. Every output frame depends only on its number, so a device that asks for
 * the same bytes twice gets the same bytes twice.
 */
final class Resampler implements PcmSource {
    private static final double BETA = 9, ROLLOFF = 0.95;

    private final PcmSource in;
    private final int rate, up, down, half;
    private final float[][] taps;
    private long next;                  // output frame
    private float[] buf = new float[0]; // input frames [from, to), interleaved
    private long from, to;
    private boolean ended, placed;

    Resampler(PcmSource in, int rate) {
        this.in = in;
        this.rate = rate;
        int g = gcd(in.rate(), rate);
        up = rate / g;
        down = in.rate() / g;
        double low = Math.min(1, rate / (double) in.rate());
        half = (int) Math.ceil(36 / low);
        double cut = low * ROLLOFF;     // of the input's Nyquist frequency
        taps = new float[up][2 * half];
        double i0 = bessel(BETA);
        for (int ph = 0; ph < up; ph++) {
            double sum = 0;
            double[] t = new double[2 * half];
            for (int k = 0; k < t.length; k++) {
                double x = k - half + 1 - ph / (double) up, w = x / half;
                double sinc = x == 0 ? 1 : Math.sin(Math.PI * cut * x) / (Math.PI * cut * x);
                t[k] = Math.abs(w) >= 1 ? 0 : sinc * bessel(BETA * Math.sqrt(1 - w * w)) / i0;
                sum += t[k];
            }
            for (int k = 0; k < t.length; k++) taps[ph][k] = (float) (t[k] / sum);
        }
    }

    private static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }

    private static double bessel(double x) {
        double s = 1, t = 1;
        for (int k = 1; k < 60; k++) {
            t *= x * x / (4.0 * k * k);
            s += t;
            if (t < s * 1e-14) break;
        }
        return s;
    }

    @Override
    public int rate() {
        return rate;
    }

    @Override
    public long frames() {
        return (in.frames() * up + down - 1) / down;
    }

    @Override
    public void seek(long frame) {
        next = frame;
        placed = false;
    }

    @Override
    public int read(float[] lr, int off, int frames) throws IOException {
        long total = frames();
        if (next >= total) return -1;
        int n = (int) Math.min(frames, Math.min(total - next, 2048));
        long first = next * down / up - half + 1, last = (next + n - 1) * down / up + half;
        load(first, last + 1);
        for (int i = 0; i < n; i++) {
            long pos = (next + i) * down;
            float[] t = taps[(int) (pos % up)];
            int p = (int) (pos / up - half + 1 - from) * 2;
            double l = 0, r = 0;
            for (int k = 0; k < t.length; k++) {
                l += t[k] * buf[p + 2 * k];
                r += t[k] * buf[p + 2 * k + 1];
            }
            lr[(off + i) * 2] = (float) l;
            lr[(off + i) * 2 + 1] = (float) r;
        }
        next += n;
        return n;
    }

    /** Makes buf hold input frames [a, b); there is silence before the song and after it. */
    private void load(long a, long b) throws IOException {
        float[] old = buf;
        long keep = placed ? Math.max(0, to - a) : 0;
        if (buf.length < (b - a) * 2) buf = new float[(int) (b - a) * 2];
        if (!placed) {
            ended = false;
            in.seek(Math.max(0, a));
        } else System.arraycopy(old, (int) (a - from) * 2, buf, 0, (int) keep * 2);
        from = a;
        to = a + keep;
        placed = true;
        while (to < 0 && to < b) {
            buf[(int) (to - a) * 2] = buf[(int) (to - a) * 2 + 1] = 0;
            to++;
        }
        while (to < b) {
            int n = ended ? -1 : in.read(buf, (int) (to - a), (int) (b - to));
            if (n > 0) to += n;
            else {
                ended = true;
                java.util.Arrays.fill(buf, (int) (to - a) * 2, (int) (b - a) * 2, 0);
                to = b;
            }
        }
    }

    @Override
    public void close() {
        in.close();
    }
}
