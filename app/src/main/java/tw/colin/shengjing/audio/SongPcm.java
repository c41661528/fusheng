package tw.colin.shengjing.audio;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.IOException;
import java.nio.ByteBuffer;

import tw.colin.shengjing.cast.PcmSource;

/** A song decoded on demand, the same way {@link AudioEngine} does it, for sending it to a device that can't read the file. */
public final class SongPcm implements PcmSource {
    private static final int TRIES = 2000;      // of at most 10 ms each

    private final MediaExtractor ex = new MediaExtractor();
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private MediaCodec codec;
    private int rate, channels, encoding = AudioFormat.ENCODING_PCM_16BIT;
    private long total;
    private boolean inEos, outEos, fresh = true;
    private float[] buf = new float[0];         // decoded, not yet read: frames [at, end)
    private int at, end;
    private long skipTo = -1;                   // drop what comes before this frame

    /** fileRate, fileFrames: what the file's header says, 0 if it doesn't. */
    public SongPcm(Context c, Uri uri, int fileRate, long fileFrames) throws IOException {
        try {
            ex.setDataSource(c, uri, null);
            int ti = -1;
            MediaFormat mf = null;
            for (int i = 0; i < ex.getTrackCount() && ti < 0; i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) {
                    ti = i;
                    mf = f;
                }
            }
            if (ti < 0) throw new IOException("檔案裡沒有音訊");
            ex.selectTrack(ti);
            String mime = mf.getString(MediaFormat.KEY_MIME);
            rate = mf.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            channels = mf.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            codec = MediaCodec.createDecoderByType(mime);
            boolean configured = false;
            if (!MediaFormat.MIMETYPE_AUDIO_RAW.equals(mime)) {
                try {
                    MediaFormat ff = ex.getTrackFormat(ti);
                    ff.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT);
                    codec.configure(ff, null, null, 0);
                    configured = true;
                } catch (RuntimeException e) {
                    codec.release();
                    codec = MediaCodec.createDecoderByType(mime);
                }
            }
            if (!configured) codec.configure(mf, null, null, 0);
            codec.start();
            more();                             // only now is it certain what comes out
            long us = mf.containsKey(MediaFormat.KEY_DURATION) ? mf.getLong(MediaFormat.KEY_DURATION) : 0;
            total = fileFrames > 0 && fileRate == rate ? fileFrames : us * rate / 1000000L;
        } catch (IOException | RuntimeException e) {
            close();
            throw e instanceof IOException ? (IOException) e : new IOException("解碼失敗", e);
        }
    }

    @Override
    public int rate() {
        return rate;
    }

    @Override
    public long frames() {
        return total;
    }

    @Override
    public void seek(long frame) throws IOException {
        try {
            ex.seekTo(frame * 1000000L / rate, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            codec.flush();
        } catch (RuntimeException e) {
            throw new IOException("解碼失敗", e);
        }
        inEos = outEos = false;
        at = end = 0;
        fresh = true;
        skipTo = frame;
    }

    @Override
    public int read(float[] lr, int off, int frames) throws IOException {
        try {
            while (at >= end) if (!more()) return -1;
        } catch (RuntimeException e) {
            throw new IOException("解碼失敗", e);
        }
        int n = Math.min(frames, end - at);
        System.arraycopy(buf, at * 2, lr, off * 2, n * 2);
        at += n;
        return n;
    }

    /** Decodes the next piece into buf; false at the end of the song. */
    private boolean more() throws IOException {
        long frame = -1;
        for (int i = 0; i < TRIES && !outEos; i++) {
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
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat of = codec.getOutputFormat();
                rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                encoding = of.containsKey(MediaFormat.KEY_PCM_ENCODING) ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                continue;
            }
            if (oi < 0) continue;
            i = 0;
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outEos = true;
            ByteBuffer ob = codec.getOutputBuffer(oi);
            int n = 0, skip = 0;
            if (ob != null && info.size > 0) {
                ob.position(info.offset);
                ob.limit(info.offset + info.size);
                n = PcmConvert.frames(info.size, encoding, channels);
                if (buf.length < n * 2) buf = new float[n * 2];
                PcmConvert.toStereo(ob, encoding, channels, n, buf, 0);
                if (skipTo >= 0) {
                    // the time stamp is exact enough to find the frame after a jump; from there on they are counted
                    if (fresh) frame = Math.round(info.presentationTimeUs * (double) rate / 1000000);
                    fresh = false;
                    skip = (int) Math.max(0, Math.min(n, skipTo - frame));
                    if (skip < n) skipTo = -1;
                    else frame += n;
                }
            }
            codec.releaseOutputBuffer(oi, false);
            if (n > skip) {
                at = skip;
                end = n;
                return true;
            }
        }
        if (!outEos) throw new IOException("解碼器沒有回應");
        return false;
    }

    @Override
    public void close() {
        if (codec != null) {
            try {
                codec.stop();
            } catch (RuntimeException ignored) {
            }
            codec.release();
            codec = null;
        }
        ex.release();
    }
}
