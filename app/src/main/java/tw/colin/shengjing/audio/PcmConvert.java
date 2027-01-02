package tw.colin.shengjing.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Decoder output (any PCM layout) → interleaved float stereo. Mono is copied to both sides; >2 channels keep the first two (front L/R). */
public final class PcmConvert {
    // android.media.AudioFormat encodings
    public static final int PCM_16 = 2, PCM_8 = 3, PCM_FLOAT = 4, PCM_24_PACKED = 21, PCM_32 = 22;

    private PcmConvert() {}

    public static int bytesPerSample(int enc) {
        switch (enc) {
            case PCM_8: return 1;
            case PCM_FLOAT:
            case PCM_32: return 4;
            case PCM_24_PACKED: return 3;
            default: return 2;
        }
    }

    /** Frames held in {@code bytes} bytes. */
    public static int frames(int bytes, int enc, int channels) {
        return bytes / (bytesPerSample(enc) * Math.max(1, channels));
    }

    /** Converts {@code frames} frames from src (position..) into out[outFrame*2...]; src position is advanced. */
    public static void toStereo(ByteBuffer src, int enc, int channels, int frames, float[] out, int outFrame) {
        src.order(ByteOrder.LITTLE_ENDIAN);
        // Most decoder output is already interleaved stereo. Keep the inner loop contiguous
        // and avoid both per-sample format checks and temporary buffer views.
        if (channels == 2 && (enc == PCM_FLOAT || enc == PCM_16)) {
            int start = outFrame * 2, end = start + frames * 2;
            if (enc == PCM_FLOAT) {
                for (int i = start; i < end; i++) out[i] = src.getFloat();
            } else {
                for (int i = start; i < end; i++) out[i] = src.getShort() / 32768f;
            }
            return;
        }
        int ch = Math.max(1, channels);
        for (int i = 0; i < frames; i++) {
            float l = 0, r = 0;
            for (int c = 0; c < ch; c++) {
                float v = sample(src, enc);
                if (c == 0) l = v;
                else if (c == 1) r = v;
            }
            if (ch == 1) r = l;
            out[(outFrame + i) * 2] = l;
            out[(outFrame + i) * 2 + 1] = r;
        }
    }

    private static float sample(ByteBuffer b, int enc) {
        switch (enc) {
            case PCM_8:
                return ((b.get() & 0xFF) - 128) / 128f;
            case PCM_FLOAT:
                return b.getFloat();
            case PCM_32:
                return b.getInt() / 2147483648f;
            case PCM_24_PACKED: {
                int lo = b.get() & 0xFF, mid = b.get() & 0xFF, hi = b.get();
                return ((hi << 16) | (mid << 8) | lo) / 8388608f;
            }
            default:
                return b.getShort() / 32768f;
        }
    }

    /** Bit depth the decoder hands us, for display. */
    public static String describe(int enc) {
        switch (enc) {
            case PCM_8: return "8 bit";
            case PCM_FLOAT: return "32 bit 浮點";
            case PCM_32: return "32 bit";
            case PCM_24_PACKED: return "24 bit";
            default: return "16 bit";
        }
    }
}
