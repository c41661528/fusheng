package tw.colin.shengjing;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import tw.colin.shengjing.ui.Placeholder;
import tw.colin.shengjing.ui.Ui;

/** Covers for lists: loaded in the background, the rows on screen first, kept in memory. */
final class ArtLoader {
    static final int SMALL = 0, LARGE = 1;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<Long, Bitmap> cache;
    /** Songs without a picture: don't open the file again on every scroll. Main thread only. */
    private final Set<Long> none = new HashSet<Long>();
    /** Only the main thread binds/recycles views and publishes results. One decode per song and size. */
    private final HashMap<Long, Request> loading = new HashMap<Long, Request>();
    private final ThreadPoolExecutor exec;

    ArtLoader(Context c) {
        ctx = c.getApplicationContext();
        int kb = (int) Math.min(48 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 8);
        cache = new LruCache<Long, Bitmap>(Math.max(4096, kb)) {
            @Override
            protected int sizeOf(Long k, Bitmap b) {
                return Math.max(1, b.getByteCount() / 1024);
            }
        };
        // newest request first, so a fast scroll doesn't wait for rows that are already gone
        exec = new ThreadPoolExecutor(2, 2, 5, TimeUnit.SECONDS, new LinkedBlockingDeque<Runnable>() {
            @Override
            public boolean offer(Runnable r) {
                return offerFirst(r);
            }

            private static final long serialVersionUID = 1L;
        });
        exec.allowCoreThreadTimeOut(true);
    }

    static long key(Song s, int size) {
        return s.id * 2 + size;
    }

    void put(Song s, int size, Bitmap b) {
        cache.put(key(s, size), b);
    }

    /** After a rescan: covers may have changed. */
    void forget() {
        // A decode already running must not put stale artwork back after a rescan.
        loading.clear();
        exec.getQueue().clear();
        cache.evictAll();
        none.clear();
    }

    void shutdown() {
        loading.clear();
        exec.shutdownNow();
    }

    /** Shows the song's cover in iv, now or when it is loaded; a placeholder until then. */
    void bind(final ImageView iv, final Song s, final int size) {
        final Long key = key(s, size);
        Object previous = iv.getTag();
        boolean same = key.equals(previous);
        if (!same) {
            Request old = loading.get(previous);
            // Don't accumulate an unbounded backlog while flinging. If a decode already
            // started, it can still be shared when the user scrolls back to this row.
            if (old != null && old.targets.remove(iv) && old.targets.isEmpty() && exec.remove(old))
                loading.remove(previous);
            iv.setTag(key);
        }
        Bitmap b = cache.get(key);
        if (b != null && same && iv.getDrawable() instanceof BitmapDrawable
                && ((BitmapDrawable) iv.getDrawable()).getBitmap() == b) return;
        Request pending = loading.get(key);
        if (same && b == null && pending != null && pending.targets.contains(iv)) return;
        iv.animate().cancel();
        iv.setAlpha(1f);
        if (b != null) {
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(b);
            return;
        }
        if (!(iv.getDrawable() instanceof Placeholder)) {
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setImageDrawable(new Placeholder(ctx));
        }
        if (none.contains(s.id) || exec.isShutdown()) return;
        if (pending != null) {
            pending.targets.add(iv);
            return;
        }
        Request request = new Request(key, s, size);
        request.targets.add(iv);
        loading.put(key, request);
        exec.execute(request);
    }

    private final class Request implements Runnable {
        final Long key;
        final Song song;
        final int size;
        final ArrayList<ImageView> targets = new ArrayList<ImageView>(1);

        Request(Long key, Song song, int size) {
            this.key = key;
            this.song = song;
            this.size = size;
        }

        @Override
        public void run() {
            final Bitmap res = load(song, Ui.dp(ctx, size == LARGE ? 180 : 56));
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (loading.get(key) != Request.this) return;
                    loading.remove(key);
                    if (res == null) {
                        none.add(song.id);
                        return;
                    }
                    cache.put(key, res);
                    for (ImageView iv : targets) {
                        if (!key.equals(iv.getTag())) continue;
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        iv.setImageBitmap(res);
                        iv.setAlpha(0.2f);
                        iv.animate().alpha(1f).setDuration(160);
                    }
                }
            });
        }
    }

    private Bitmap load(Song s, int px) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                return ctx.getContentResolver().loadThumbnail(s.uri, new Size(px, px), null);
            } catch (Exception e) {
                return null;
            }
        }
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, s.uri);
            byte[] pic = r.getEmbeddedPicture();
            if (pic == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
            int sample = 1;
            while (Math.min(o.outWidth, o.outHeight) / (sample * 2) >= px) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
        } catch (Exception e) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
    }
}
