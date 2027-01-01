package tw.colin.shengjing;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

/** Covers: the one in the file, else a cover.jpg / folder.jpg beside it. Small ones for the lists are kept on disk. */
public final class Covers {
    private static final int THUMB = 256, KEEP = 400;
    private static final Map<Long, BufferedImage> thumbs = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, BufferedImage> e) {
            return size() > KEEP;
        }
    });
    private static final Set<Long> none = Collections.synchronizedSet(new HashSet<>()), asked = Collections.synchronizedSet(new HashSet<>());
    /** The newest request first: that is what is on screen now. */
    private static final ThreadPoolExecutor pool = new ThreadPoolExecutor(3, 3, 1, TimeUnit.MINUTES, new LinkedBlockingDeque<>() {
        @Override
        public boolean offer(Runnable r) {
            return offerFirst(r);
        }
    }, r -> {
        Thread t = new Thread(r, "thumbs");
        t.setDaemon(true);
        return t;
    });

    private Covers() {}

    /** The song's small cover if it is at hand; else null, and ready runs later if there is one. */
    public static BufferedImage thumb(Song s, Runnable ready) {
        long k = Song.hash(s.path + "|" + s.dateModified);
        BufferedImage b = thumbs.get(k);
        if (b != null || none.contains(k) || !asked.add(k)) return b;
        pool.execute(() -> {
            BufferedImage i = loadThumb(s, k);
            if (i == null) none.add(k);
            else thumbs.put(k, i);
            asked.remove(k);
            if (i != null) SwingUtilities.invokeLater(ready);
        });
        return null;
    }

    private static BufferedImage loadThumb(Song s, long k) {
        File f = new File(AppDirs.sub("thumbs"), Long.toHexString(k) + ".jpg");
        try {
            if (f.isFile()) {
                BufferedImage i = ImageIO.read(f);
                if (i != null) return i;
            }
        } catch (IOException | RuntimeException ignored) {
        }
        BufferedImage i = load(s, THUMB);
        if (i != null) try {
            ImageIO.write(i, "jpg", f);
        } catch (IOException | RuntimeException ignored) {
        }
        return i;
    }

    /** Blocks. */
    static BufferedImage load(Song s, int size) {
        BufferedImage i = s.hasArt ? decode(Ffmpeg.scaledPicture(s.path, size)) : null;
        if (i != null) return i;
        for (String n : new String[]{"cover", "folder", "front"}) for (String e : new String[]{".jpg", ".png", ".jpeg", ".webp"}) {
            File f = new File(s.folderPath, n + e);
            if (f.isFile() && (i = decode(Ffmpeg.scaledPicture(f.getPath(), size))) != null) return i;
        }
        return null;
    }

    private static BufferedImage decode(byte[] png) {
        try {
            return png == null ? null : ImageIO.read(new ByteArrayInputStream(png));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** After a rescan: files that had no cover may have one now. */
    static void forget() {
        none.clear();
    }
}
