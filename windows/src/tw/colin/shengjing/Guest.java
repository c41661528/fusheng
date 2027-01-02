package tw.colin.shengjing;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import tw.colin.shengjing.cast.Fetch;
import tw.colin.shengjing.cast.Receiver;
import tw.colin.shengjing.cast.Route;

/** A song that another device sent here to be played. It isn't in the library or the queue. */
final class Guest {
    private static final int MAX_SIDE = 6000;

    final Receiver.Item item;
    final Fetch fetch;
    private final Route route;
    /** Once its header was read. */
    volatile Song song;
    /** It couldn't be played; it was handed to the player; it stands at the start, as opposed to being paused. */
    volatile boolean failed, shown, stopped;
    /** Someone chose another song on this PC meanwhile; restMs is where it was then. */
    volatile boolean replaced;
    /** Where it is while nothing is open. */
    volatile long restMs;

    Guest(Receiver.Item item, Fetch fetch, Route route) {
        this.item = item;
        this.fetch = fetch;
        this.route = route;
    }

    /** Blocking; throws if this can't be played. */
    void read() throws IOException {
        String from = fetch.local();
        long size = fetch.length();
        Song s = new Song();
        s.cast = true;
        s.path = from;
        s.id = Song.hash(from);
        s.fill(Ffmpeg.probe(from));
        if (s.broken) throw new IOException("no sound in it");
        if (!item.title.isEmpty()) s.title = item.title;
        if (s.title.isEmpty()) s.title = "投放的歌曲";
        if (!item.artist.isEmpty()) s.artist = item.artist;
        if (!item.album.isEmpty()) s.album = item.album;
        s.fileName = s.title;
        s.size = size;
        // without an index, the length of a compressed file is only a guess; the sender knows it from its library
        if (item.durationMs > 0 && (s.durationMs <= 0 || !s.lossless() && Math.abs(s.durationMs - item.durationMs) > 2000)) s.durationMs = item.durationMs;
        song = s;
    }

    /** Blocking; null if there is none. */
    BufferedImage cover(int size) {
        BufferedImage b = decode(Receiver.picture(route, item.cover));
        if (b == null && song.hasArt) b = decode(Ffmpeg.scaledPicture(song.path, size));
        return b;
    }

    /** Looks at the size first: a small file can hold a picture that fills the memory. */
    static BufferedImage decode(byte[] b) {
        if (b == null) return null;
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(b))) {
            Iterator<ImageReader> i = ImageIO.getImageReaders(in);
            if (!i.hasNext()) return null;
            ImageReader r = i.next();
            try {
                r.setInput(in, true, true);
                int w = r.getWidth(0), h = r.getHeight(0);
                return w > 0 && h > 0 && w <= MAX_SIDE && h <= MAX_SIDE ? r.read(0) : null;
            } finally {
                r.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    void close() {
        fetch.close();
    }
}
