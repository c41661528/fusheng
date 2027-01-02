package tw.colin.shengjing.analysis;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;

import java.nio.ByteBuffer;

import tw.colin.shengjing.audio.PcmConvert;

/**
 * Whole-song sampled analysis: decodes a short stretch in the middle of each of the timeline's cells
 * (in the background, separately from playback) and fills a correlation timeline plus an overall phase
 * distribution and stereo numbers.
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

    public void cancel() {
        cancelled = true;
    }

    /** Blocking; call on a background thread. Progress callbacks come on that thread. */
    public void run(Context ctx, Uri uri, long durationMs, Progress p) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(ctx, uri, null);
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
            if (durationMs <= 0 && mf.containsKey(MediaFormat.KEY_DURATION))
                durationMs = mf.getLong(MediaFormat.KEY_DURATION) / 1000;
            if (durationMs <= 0) throw new IllegalStateException("不知道歌曲長度");
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(mf, null, null, 0);
            codec.start();

            Result r = new Result();
            r.timeline = new CorrTimeline(durationMs);
            int rate = mf.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = mf.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int enc = Build.VERSION.SDK_INT >= 24 && mf.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    && MediaFormat.MIMETYPE_AUDIO_RAW.equals(mime)
                    ? mf.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
            long cellMs = durationMs / CorrTimeline.CELLS;
            long sliceMs = Math.max(60, Math.min(400, cellMs));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            float[] buf = new float[0];
            int cells = CorrTimeline.CELLS;
            for (int c = 0; c < cells && !cancelled; c++) {
                long startUs = Math.max(0, r.timeline.cellMid(c) - sliceMs / 2) * 1000L;
                long endUs = startUs + sliceMs * 1000L;
                ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                codec.flush();
                StereoMath.Acc acc = new StereoMath.Acc();
                boolean inEos = false, done = false;
                int guard = 0;
                while (!done && !cancelled && guard++ < 4000) {
                    if (!inEos) {
                        int ii = codec.dequeueInputBuffer(5000);
                        if (ii >= 0) {
                            ByteBuffer ib = codec.getInputBuffer(ii);
                            int n = ib == null ? -1 : ex.readSampleData(ib, 0);
                            if (n < 0 || ex.getSampleTime() > endUs + 500000) {
                                codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inEos = true;
                            } else {
                                codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                                ex.advance();
                            }
                        }
                    }
                    int oi = codec.dequeueOutputBuffer(info, 5000);
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = codec.getOutputFormat();
                        rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        enc = Build.VERSION.SDK_INT >= 24 && of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                                ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                        continue;
                    }
                    if (oi < 0) continue;
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) done = true;
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        int frames = PcmConvert.frames(info.size, enc, channels);
                        long t0 = info.presentationTimeUs;
                        int a = 0, b = frames;
                        if (t0 < startUs) a = (int) Math.min(frames, (startUs - t0) * rate / 1000000L);
                        long tEnd = t0 + frames * 1000000L / rate;
                        if (tEnd > endUs) b = (int) Math.max(a, (endUs - t0) * rate / 1000000L);
                        if (b > a) {
                            // Seeking to a sync point can return many frames before the slice.
                            // Only convert the part of this buffer used by the current cell.
                            ob.position(info.offset + a * channels * PcmConvert.bytesPerSample(enc));
                            ob.limit(info.offset + info.size);
                            if (buf.length < frames * 2) buf = new float[frames * 2];
                            PcmConvert.toStereo(ob, enc, channels, b - a, buf, 0);
                            acc.addFrames(buf, 0, b - a);
                            StereoMath.addPolar(buf, 0, b - a, r.polar);
                        }
                        if (tEnd >= endUs) done = true;
                    }
                    codec.releaseOutputBuffer(oi, false);
                }
                r.timeline.setCell(c, acc);
                r.total.add(acc);
                if ((c & 7) == 7 || c == cells - 1) p.onProgress(c + 1, cells);
            }
            if (!cancelled) p.onDone(r);
        } catch (Exception e) {
            if (!cancelled) p.onError(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            try {
                if (codec != null) {
                    codec.stop();
                    codec.release();
                }
            } catch (Exception ignored) {
            }
            ex.release();
        }
    }
}
