package tw.colin.shengjing;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.text.format.DateUtils;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;

/**
 * The user's own Discord channel for covers: its webhook link, what was uploaded there, and how the last upload went.
 * All of it is in a file of its own that is left out of backups (res/xml/backup_rules.xml and extraction_rules.xml),
 * because whoever has the link can post in the channel.
 */
final class CoverChannel implements CoverUpload.Store {
    private static final String FILE = "cover_channel";
    private static final String LINK = "link", OUTCOME = "outcome", OUTCOME_AT = "outcome_at", OUTCOME_OF = "outcome_of";
    /** Longest side of the picture that is uploaded, and its JPEG quality. */
    private static final int SIZE = 512, QUALITY = 85;

    private final SharedPreferences prefs;

    CoverChannel(Context c) {
        prefs = prefs(c);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** null: none, and nothing is uploaded. */
    static String link(Context c) {
        return CoverUpload.link(prefs(c).getString(LINK, null));
    }

    /** link null: removes it, and everything that is known about the uploads. */
    static void setLink(Context c, String link) {
        SharedPreferences.Editor e = prefs(c).edit().clear();
        if (link != null) e.putString(LINK, link);
        e.apply();
    }

    /** For the menu: what it does, or how the last upload went. */
    static String status(Context c) {
        String link = link(c);
        if (link == null) return "貼上自己私人頻道的 webhook 連結，檔案裡的封面就會上傳到那裡。沒有連結就不會上傳";
        SharedPreferences p = prefs(c);
        int o = CoverUpload.webhookId(link).equals(p.getString(OUTCOME_OF, "")) ? p.getInt(OUTCOME, 0) : 0;
        if (o == 0) return "已設定，還沒有上傳過封面";
        String when = "（" + DateUtils.formatDateTime(c, p.getLong(OUTCOME_AT, 0),
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_NUMERIC_DATE) + "）";
        switch (o) {
            case CoverUpload.OK: return "上次上傳成功" + when;
            case CoverUpload.NO_ANSWER: return "上次上傳失敗：連不上 Discord，晚點播歌時會再試" + when;
            case CoverUpload.SLOW_DOWN: return "上次上傳失敗：Discord 要求等一下，晚點播歌時會再試" + when;
            case CoverUpload.LINK_GONE: return "上次上傳失敗：這個連結不能用了，請換一個" + when;
            default: return "上次上傳失敗：Discord 不收這張封面" + when;
        }
    }

    // ------------------------------------------------------------------ CoverUpload.Store

    @Override
    public String get(String key) {
        return prefs.getString(key, null);
    }

    @Override
    public void put(String key, String value) {
        if (value == null) prefs.edit().remove(key).apply();
        else prefs.edit().putString(key, value).apply();
    }

    @Override
    public void outcome(String webhookId, int outcome, long now) {
        prefs.edit().putString(OUTCOME_OF, webhookId).putInt(OUTCOME, outcome).putLong(OUTCOME_AT, now).apply();
    }

    // ------------------------------------------------------------------ the file's picture

    /** The picture in the music file as it is, or null. Not on the main thread. */
    static byte[] embedded(Context c, String uri) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(c, Uri.parse(uri));
            return r.getEmbeddedPicture();
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
    }

    static String hash(byte[] pic) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(pic)) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);             // every Android has it
        }
    }

    /** Square, small, and drawn anew, so that nothing else that was in the picture's file goes along. */
    static byte[] jpeg(byte[] pic) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
            int sample = 1;
            while (Math.min(o.outWidth, o.outHeight) / (sample * 2) >= SIZE) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap b = BitmapFactory.decodeByteArray(pic, 0, pic.length, o);
            if (b == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            return WidgetState.square(b, SIZE).compress(Bitmap.CompressFormat.JPEG, QUALITY, out) ? out.toByteArray() : null;
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }
}
