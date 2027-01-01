package tw.colin.shengjing;

import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/**
 * The user's own Discord channel for covers: its webhook link, what was uploaded there, and how the last upload went. The
 * link is as good as a password for that channel: it is stored encrypted for this Windows account (DPAPI), and never logged.
 */
final class CoverChannel implements CoverUpload.Store {
    private static final String LINK = "link", OUTCOME = "outcome", OUTCOME_AT = "outcome_at", OUTCOME_OF = "outcome_of";
    private static final int SIZE = 512;
    private static final float QUALITY = 0.85f;
    /** The longest picture link Discord on a PC takes. */
    private static final int MAX_LINK = 256;
    private static final Pattern DISCORD_FILE = Pattern.compile("https://(?:cdn\\.discordapp\\.com|media\\.discordapp\\.net)/(attachments/\\S+)");

    private static Prefs prefs() {
        return Prefs.open("cover_channel");
    }

    /** null: none, and nothing is uploaded. */
    static String link() {
        String s = prefs().get(LINK, "");
        return s.isEmpty() ? null : CoverUpload.link(unprotect(s));
    }

    /** link null: removes it, and everything that is known about the uploads. False if Windows can't encrypt it. */
    static boolean setLink(String link) {
        String s = link == null ? null : protect(link);
        if (link != null && s == null) return false;
        prefs().clear();
        if (s != null) prefs().put(LINK, s);
        return true;
    }

    static String status() {
        String link = link();
        if (link == null) return "貼上自己私人頻道的 webhook 連結，檔案裡的封面就會上傳到那裡。沒有連結就不會上傳";
        Prefs p = prefs();
        int o = CoverUpload.webhookId(link).equals(p.get(OUTCOME_OF, "")) ? p.get(OUTCOME, 0) : 0;
        if (o == 0) return "已設定，還沒有上傳過封面";
        String when = "（" + new SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(new Date(p.get(OUTCOME_AT, 0L))) + "）";
        switch (o) {
            case CoverUpload.OK: return "上次上傳成功" + when;
            case CoverUpload.NO_ANSWER: return "上次上傳失敗：連不上 Discord，晚點播歌時會再試" + when;
            case CoverUpload.SLOW_DOWN: return "上次上傳失敗：Discord 要求等一下，晚點播歌時會再試" + when;
            case CoverUpload.LINK_GONE: return "上次上傳失敗：這個連結不能用了，請換一個" + when;
            default: return "上次上傳失敗：Discord 不收這張封面" + when;
        }
    }

    /**
     * The uploaded picture's address the way Discord on a PC takes it. Checked with the desktop app on 2027-01-02: it drops
     * "mp:attachments/…" altogether, and recognises links to its own picture servers and cuts off their query. Without the
     * signature in there nobody gets to see the picture. With the port written out (443 is what https uses anyway) it treats
     * the link like any other on the web: Discord's servers fetch the picture, signature and all.
     *
     * @return null if this is not a picture on Discord, or is longer than Discord takes
     */
    static String forStatus(String url) {
        java.util.regex.Matcher m = DISCORD_FILE.matcher(url == null ? "" : url);
        if (!m.matches()) return null;
        String s = "https://cdn.discordapp.com:443/" + m.group(1);
        return s.length() > MAX_LINK ? null : s;
    }

    // ------------------------------------------------------------------ CoverUpload.Store

    @Override
    public String get(String key) {
        return prefs().get(key, (String) null);
    }

    @Override
    public void put(String key, String value) {
        prefs().put(key, value);
    }

    @Override
    public void outcome(String webhookId, int outcome, long now) {
        prefs().put(OUTCOME_OF, webhookId);
        prefs().put(OUTCOME, outcome);
        prefs().put(OUTCOME_AT, now);
    }

    // ------------------------------------------------------------------ the file's picture

    static String hash(byte[] pic) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(pic)) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Square, small, and drawn anew, so that nothing else that was in the picture's file goes along. */
    static byte[] jpeg(String path) {
        try {
            byte[] png = Ffmpeg.scaledPicture(path, 1024);
            BufferedImage src = png == null ? null : ImageIO.read(new ByteArrayInputStream(png));
            if (src == null) return null;
            int side = Math.min(src.getWidth(), src.getHeight()), to = Math.min(SIZE, side);
            BufferedImage sq = new BufferedImage(to, to, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = sq.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            int x = (src.getWidth() - side) / 2, y = (src.getHeight() - side) / 2;
            g.drawImage(src, 0, 0, to, to, x, y, x + side, y + side, null);
            g.dispose();
            ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
                ImageWriteParam p = w.getDefaultWriteParam();
                p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                p.setCompressionQuality(QUALITY);
                w.setOutput(ios);
                w.write(null, new IIOImage(sq, null, null), p);
            } finally {
                w.dispose();
            }
            return out.toByteArray();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ Windows' own encryption

    static String protect(String s) {
        byte[] r = crypt("CryptProtectData", s.getBytes(StandardCharsets.UTF_8));
        return r == null ? null : Base64.getEncoder().encodeToString(r);
    }

    static String unprotect(String s) {
        try {
            byte[] r = crypt("CryptUnprotectData", Base64.getDecoder().decode(s));
            return r == null ? null : new String(r, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static byte[] crypt(String what, byte[] data) {
        if (data.length == 0) return null;
        Memory buf = new Memory(data.length), in = new Memory(16), out = new Memory(16);
        buf.write(0, data, 0, data.length);
        in.clear();
        out.clear();
        in.setInt(0, data.length);
        in.setPointer(8, buf);
        int ok = NativeLibrary.getInstance("crypt32").getFunction(what).invokeInt(new Object[]{in, null, null, null, null, 1, out});
        buf.clear();
        Pointer p = out.getPointer(8);
        if (ok == 0 || p == null) return null;
        byte[] r = p.getByteArray(0, out.getInt(0));
        NativeLibrary.getInstance("kernel32").getFunction("LocalFree").invokePointer(new Object[]{p});
        return r;
    }

    // ------------------------------------------------------------------ the connection

    /** The same as CoverUpload.Net, but says that it is the Windows version. */
    static final class Net implements CoverUpload.Web {
        @Override
        public CoverUpload.Reply send(String url, String contentType, byte[] body) throws IOException {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);        // the link goes to Discord and nowhere else
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "Florics (Windows)");
            c.setRequestProperty("Accept", "application/json");
            try {
                if (body != null) {
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", contentType);
                    c.setFixedLengthStreamingMode(body.length);
                    try (java.io.OutputStream out = c.getOutputStream()) {
                        out.write(body);
                    }
                }
                int code = c.getResponseCode();
                try (java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
                    byte[] b = in == null ? new byte[0] : in.readNBytes(256 * 1024);
                    return new CoverUpload.Reply(code, new String(b, StandardCharsets.UTF_8), c.getHeaderField("Retry-After"));
                }
            } finally {
                c.disconnect();
            }
        }
    }
}
