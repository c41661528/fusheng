package tw.colin.shengjing.cast;

import java.io.IOException;

import tw.colin.shengjing.meta.AudioFileInfo;

/** One song for a device: what to show, and where to get it. The methods run on the player's own thread. */
public abstract class CastSong {
    public final String title, artist, album;
    public final long durationMs;       // 0 = not known

    protected CastSong(String title, String artist, String album, long durationMs) {
        this.title = title;
        this.artist = artist;
        this.album = album;
        this.durationMs = durationMs;
    }

    /** What the file's header says, or null. */
    protected abstract AudioFileInfo info();

    /** FLAC, MP3, AAC …, and the file name's ending. */
    protected abstract String badge();

    protected abstract String ext();

    /** The file as it is. */
    protected abstract MediaServer.Content file() throws IOException;

    /** The song decoded. */
    protected abstract PcmSource.Opener decoded();

    /** A JPEG, or null. */
    protected abstract byte[] cover();
}
