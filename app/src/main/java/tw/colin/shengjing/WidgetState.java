package tw.colin.shengjing;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.File;
import java.io.FileOutputStream;

/**
 * What the home screen widget shows of a song. Kept on disk as well, so the widget is right after the app was closed or
 * the phone restarted, without starting the player.
 */
final class WidgetState {
    private static final String FILE = "widget";
    /** Longest side of the square cover that is kept. */
    static final int ART = 800;

    final long songId;
    final String title, artist;
    /** Square, or null when the song has no cover. */
    final Bitmap cover;
    /** From the cover; null without one (the app's own main colour is used then). */
    final WidgetColors colors;

    WidgetState(long songId, String title, String artist, Bitmap cover, WidgetColors colors) {
        this.songId = songId;
        this.title = title;
        this.artist = artist;
        this.cover = cover;
        this.colors = colors;
    }

    /** Not on the main thread: scales the picture and looks at its colours. */
    static WidgetState of(Song s, Bitmap art) {
        Bitmap sq = null;
        WidgetColors wc = null;
        if (art != null) {
            try {
                sq = square(art, ART);
                wc = colorsOf(sq);
            } catch (RuntimeException e) {
                sq = null;
                wc = null;
            } catch (OutOfMemoryError e) {
                sq = null;
                wc = null;
            }
        }
        return new WidgetState(s.id, s.title, s.artist, sq, wc);
    }

    static WidgetColors colorsOf(Bitmap sq) {
        int n = 40;
        Bitmap mid = Bitmap.createScaledBitmap(sq, n * 4, n * 4, true), small = Bitmap.createScaledBitmap(mid, n, n, true);
        int[] px = new int[n * n];
        small.getPixels(px, 0, n, 0, 0, n, n);
        return WidgetColors.of(px, n, n);
    }

    static Bitmap square(Bitmap b, int max) {
        if (b.getConfig() == Bitmap.Config.HARDWARE) b = b.copy(Bitmap.Config.ARGB_8888, false);
        int side = Math.min(b.getWidth(), b.getHeight()), out = Math.min(max, side);
        int x = (b.getWidth() - side) / 2, y = (b.getHeight() - side) / 2;
        Bitmap r = Bitmap.createBitmap(out, out, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(r);
        c.drawColor(0xFF000000);             // a see-through picture gets a black ground
        c.drawBitmap(b, new Rect(x, y, x + side, y + side), new Rect(0, 0, out, out), new Paint(Paint.FILTER_BITMAP_FLAG));
        return r;
    }

    private static File coverFile(Context c) {
        return new File(c.getFilesDir(), "widget_cover.jpg");
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** Not on the main thread. */
    void save(Context c) {
        File f = coverFile(c), t = new File(c.getFilesDir(), "widget_cover.tmp");
        boolean has = false;
        if (cover != null) {
            FileOutputStream o = null;
            try {
                o = new FileOutputStream(t);
                has = cover.compress(Bitmap.CompressFormat.JPEG, 90, o);
                o.close();
                o = null;
                has = has && t.renameTo(f);
            } catch (java.io.IOException e) {
                has = false;
            } finally {
                if (o != null) try {
                    o.close();
                } catch (java.io.IOException ignored) {
                }
            }
        }
        SharedPreferences.Editor e = prefs(c).edit().clear().putLong("song", songId).putString("title", title)
                .putString("artist", artist).putBoolean("cover", has);
        if (has) e.putInt("bg", colors.bg).putInt("tint", colors.tint).putInt("tint2", colors.tint2).putFloat("behind", colors.behind);
        e.commit();
    }

    /** What was shown last, or null if nothing was ever played. */
    static WidgetState load(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.contains("song")) return null;
        Bitmap b = p.getBoolean("cover", false) ? BitmapFactory.decodeFile(coverFile(c).getPath()) : null;
        WidgetColors wc = b == null ? null
                : new WidgetColors(p.getInt("bg", 0), p.getInt("tint", 0), p.getInt("tint2", 0), p.getFloat("behind", 0));
        return new WidgetState(p.getLong("song", -1), p.getString("title", ""), p.getString("artist", ""), b, wc);
    }
}
