package tw.colin.shengjing.analysis;

import java.io.InputStream;
import java.nio.ByteBuffer;

import tw.colin.shengjing.Ffmpeg;
import tw.colin.shengjing.audio.PcmConvert;

/**
 * Whole-song sampled analysis: a short stretch in the middle of each of the timeline's cells, the same stretches as on the
 * phone. Here the song is decoded once from start to end, which on a PC is quicker than jumping 600 times.
 */
public final class WholeSongAnalyzer {
    public interface Progress {
        void onProgress(int done, int total);

        void onDone(Result r);

        void onError(String msg);
    }

    public static final class Result {
        public CorrTimeline timeline;
        public double[] polar = new double[StereoMath.POLAR_BINS];
        public StereoMath.Acc total = new StereoMath.Acc();
    }

    private volatile boolean cancelled;
    private volatile Process process;

    public void cancel() {
        cancelled = true;
        Process p = process;
        if (p != null) p.destroyForcibly();
    }

    /** Blocking; call on a background thread. Progress callbacks come on that thread. */
    public void run(String path, int rate, int channels, long durationMs, Progress progress) {
        if (cancelled) return;
        try {
            if (durationMs <= 0) throw new IllegalStateException("不知道歌曲長度");
            if (rate <= 0) throw new IllegalStateException("檔案裡沒有音訊");
            channels = Math.max(1, channels);
            Result r = new Result();
            r.timeline = new CorrTimeline(durationMs);
            int cells = CorrTimeline.CELLS;
            long sliceMs = Math.max(60, Math.min(400, durationMs / cells));
            StereoMath.Acc[] acc = new StereoMath.Acc[cells];
            for (int i = 0; i < cells; i++) acc[i] = new StereoMath.Acc();
            Process p = Ffmpeg.decode(path, 0, rate, channels);
            process = p;
            long at = 0;
            int first = 0, told = 0;
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[16384 * channels * 4];
                float[] lr = new float[16384 * 2];
                while (!cancelled && first < cells) {
                    int n = in.readNBytes(b, 0, b.length);
                    int frames = PcmConvert.frames(n, PcmConvert.PCM_FLOAT, channels);
                    if (frames == 0) break;
                    PcmConvert.toStereo(ByteBuffer.wrap(b, 0, n), PcmConvert.PCM_FLOAT, channels, frames, lr, 0);
                    for (int c = first; c < cells; c++) {
                        long s = Math.max(0, r.timeline.cellMid(c) - sliceMs / 2) * rate / 1000, e = s + sliceMs * rate / 1000;
                        if (s >= at + frames) break;
                        int x = (int) Math.max(0, s - at), y = (int) Math.min(frames, e - at);
                        if (y > x) {
                            acc[c].addFrames(lr, x, y - x);
                            StereoMath.addPolar(lr, x, y - x, r.polar);
                        }
                        if (e <= at + frames && c == first) first++;
                    }
                    at += frames;
                    if (first - told >= 8) progress.onProgress(told = first, cells);
                }
            } finally {
                p.destroyForcibly();
            }
            if (cancelled) return;
            if (at == 0) throw new IllegalStateException("檔案讀不出聲音");
            for (int c = 0; c < cells; c++) {
                r.timeline.setCell(c, acc[c]);
                r.total.add(acc[c]);
            }
            progress.onDone(r);
        } catch (Exception e) {
            if (!cancelled) progress.onError(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }
}
