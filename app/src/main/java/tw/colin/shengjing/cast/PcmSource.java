package tw.colin.shengjing.cast;

import java.io.Closeable;
import java.io.IOException;

/** A song as decoded stereo, from any place in it. Used by one thread at a time. */
public interface PcmSource extends Closeable {
    interface Opener {
        PcmSource open() throws IOException;
    }

    int rate();

    /** The song's length; what is missing at the end counts as silence. */
    long frames();

    /** The next read starts here. */
    void seek(long frame) throws IOException;

    /** Interleaved left and right into lr from frame off on; the number of frames, at least 1, or -1 at the end. */
    int read(float[] lr, int off, int frames) throws IOException;

    @Override
    void close();
}
