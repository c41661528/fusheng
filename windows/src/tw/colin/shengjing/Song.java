package tw.colin.shengjing;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Locale;

import tw.colin.shengjing.meta.AudioFileInfo;

/** One audio file, with what its tags and headers say. */
public final class Song {
    public long id;
    public String path = "", title = "", artist = "", album = "", fileName = "", folder = "", folderPath = "";
    public String albumArtist = "", codec = "", container = "";
    public long durationMs, dateAdded, dateModified, size;        // dates in seconds since the epoch
    public long albumId = -1;
    /** disc × 1000 + track, 0 = unknown; the same as Android's media library. */
    public int track;
    public int rate, channels, bits;
    public boolean hasArt;
    /** ffprobe found no sound in it. */
    public boolean broken;
    /** Sent here by another device: path is an address inside this program, and there is nothing beside it. */
    public boolean cast;

    public String subtitle() {
        return artist.isEmpty() ? fileName : artist;
    }

    public boolean lossless() {
        return codec.startsWith("pcm_") || codec.startsWith("dsd_")
                || java.util.Set.of("flac", "alac", "ape", "wavpack", "tta", "truehd", "mlp").contains(codec);
    }

    public String formatBadge() {
        switch (codec) {
            case "flac": return "FLAC";
            case "alac": return "ALAC";
            case "aac": return "AAC";
            case "mp3": return "MP3";
            case "opus": return "OPUS";
            case "vorbis": return "OGG";
            case "ape": return "APE";
            case "wavpack": return "WV";
            case "tta": return "TTA";
        }
        if (codec.startsWith("wma")) return "WMA";
        if (codec.startsWith("dsd_")) return "DSD";
        int dot = fileName.lastIndexOf('.');
        String ext = dot >= 0 ? fileName.substring(dot + 1).toUpperCase(Locale.ROOT) : "";
        return ext.equals("AIF") ? "AIFF" : ext.isEmpty() ? "音訊" : ext;
    }

    /** What ffprobe knows, for the containers AudioFileInfo leaves to the system (MP4 and others). */
    AudioFileInfo info() {
        AudioFileInfo a = new AudioFileInfo();
        a.format = formatBadge();
        a.sampleRate = rate;
        a.channels = channels;
        a.lossless = lossless();
        a.bits = a.lossless ? bits : 0;
        a.floatSamples = codec.startsWith("pcm_f");
        return a;
    }

    static Song of(File f) {
        Song s = new Song();
        s.path = f.getPath();
        s.fileName = f.getName();
        File p = f.getParentFile();
        s.folder = p == null ? "" : p.getName().isEmpty() ? p.getPath() : p.getName();
        s.folderPath = p == null ? "" : p.getPath();
        s.id = hash(s.path.toLowerCase(Locale.ROOT));
        return s;
    }

    /** A number that stays the same from one run to the next; never negative. */
    static long hash(String t) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(t.getBytes(StandardCharsets.UTF_8));
            long v = 0;
            for (int i = 0; i < 8; i++) v = v << 8 | d[i] & 0xFF;
            return v & Long.MAX_VALUE;
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ ffprobe

    /** Fills in tags and format from ffprobe's JSON (null: nothing could be read). */
    void fill(byte[] probe) {
        String t = "", a = "", al = "", trk = "", dsc = "";
        broken = true;
        if (probe != null) try {
            Tags tags = new Tags(probe);
            JSONObject au = tags.audio;
            if (au != null) {
                broken = false;
                codec = au.optString("codec_name", "");
                rate = au.optInt("sample_rate", 0);
                channels = au.optInt("channels", 0);
                bits = au.optInt("bits_per_raw_sample", 0);
                if (bits == 0) bits = au.optInt("bits_per_sample", 0);
                if (rate <= 0 || channels <= 0) broken = true;
            }
            container = tags.format.optString("format_name", "");
            double d = tags.format.optDouble("duration", au == null ? 0 : au.optDouble("duration", 0));
            durationMs = Double.isNaN(d) ? 0 : Math.round(d * 1000);
            hasArt = tags.hasPicture;
            t = tags.get("title");
            a = tags.get("artist");
            al = tags.get("album");
            albumArtist = tags.get("album_artist", "albumartist", "album artist");
            trk = tags.get("track", "tracknumber");
            dsc = tags.get("disc", "discnumber");
        } catch (JSONException ignored) {
        }
        title = t.isEmpty() ? fileName : t;
        artist = a;
        album = al;
        int n = number(trk), disc = number(dsc);
        track = n <= 0 ? 0 : Math.max(0, Math.min(99, disc)) * 1000 + Math.min(999, n);
        setAlbumId();
    }

    /** Two albums of the same name stay apart: by album artist, or by folder when there is none. */
    private void setAlbumId() {
        albumId = album.isEmpty() ? -1 : hash(album + "\n" + (albumArtist.isEmpty() ? folderPath : albumArtist));
    }

    /** "3/12" → 3. */
    static int number(String s) {
        int i = 0, v = 0;
        s = s.trim();
        while (i < s.length() && i < 6 && Character.isDigit(s.charAt(i))) v = v * 10 + Character.digit(s.charAt(i++), 10);
        return v;
    }

    /** ffprobe's answer: tags by name whatever their case, from the file and from its audio stream (Ogg). */
    static final class Tags {
        final JSONObject format;
        JSONObject audio;
        boolean hasPicture;
        private final java.util.Map<String, String> tags = new java.util.LinkedHashMap<>();

        Tags(byte[] json) throws JSONException {
            JSONObject o = new JSONObject(firstOfEach(new String(json, StandardCharsets.UTF_8)));
            format = o.has("format") ? o.getJSONObject("format") : new JSONObject();
            add(format.optJSONObject("tags"));
            for (int i = 0; o.has("streams") && i < o.getJSONArray("streams").length(); i++) {
                JSONObject st = o.getJSONArray("streams").getJSONObject(i);
                String type = st.optString("codec_type");
                if (type.equals("audio") && audio == null) {
                    audio = st;
                    add(st.optJSONObject("tags"));
                } else if (type.equals("video") && st.optJSONObject("disposition") != null
                        && st.optJSONObject("disposition").optInt("attached_pic") == 1) hasPicture = true;
            }
        }

        /**
         * A WAV file may have its tags twice, the second time in some old encoding. ffprobe then writes both under the same name
         * and JSON keeps the last; this keeps the first that is readable. ffprobe writes one tag per line.
         */
        static String firstOfEach(String json) {
            java.util.List<String> out = new java.util.ArrayList<>();
            java.util.Map<String, Integer> seen = new java.util.HashMap<>();
            java.util.regex.Pattern key = java.util.regex.Pattern.compile("^\\s+\"((?:[^\"\\\\]|\\\\.)+)\": \"");
            for (String l : json.split("\r?\n")) {
                java.util.regex.Matcher m = key.matcher(l);
                if (m.find()) {
                    Integer at = seen.get(m.group(1));
                    if (at != null) {
                        if (out.get(at).indexOf(0xFFFD) >= 0) out.set(at, l.endsWith(",") ? l : l + ",");
                        continue;
                    }
                    seen.put(m.group(1), out.size());
                } else {
                    if (l.endsWith("{")) seen.clear();
                    int last = out.size() - 1;
                    if (l.trim().startsWith("}") && last >= 0 && out.get(last).endsWith(",")) out.set(last, out.get(last).substring(0, out.get(last).length() - 1));
                }
                out.add(l);
            }
            return String.join("\n", out);
        }

        private void add(JSONObject t) {
            if (t == null) return;
            for (Iterator<?> it = t.keys(); it.hasNext(); ) {
                String k = (String) it.next(), v = t.optString(k, "").trim();
                if (!v.isEmpty() && v.indexOf(0xFFFD) < 0) tags.putIfAbsent(k.toLowerCase(Locale.ROOT), TagText.repair(v));
            }
        }

        String get(String... names) {
            for (String n : names) if (tags.containsKey(n)) return tags.get(n);
            return "";
        }

        String lyrics() {
            String r = get("lyrics", "syncedlyrics", "lrc", "unsyncedlyrics", "unsynced lyrics");
            if (r.isEmpty()) for (String k : tags.keySet()) if (k.startsWith("lyrics-")) return tags.get(k);
            return r;
        }
    }

    // ------------------------------------------------------------------ the saved index

    JSONObject save() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("p", path).put("t", title).put("a", artist).put("al", album).put("aa", albumArtist).put("c", codec).put("f", container);
        o.put("d", durationMs).put("da", dateAdded).put("dm", dateModified).put("s", size).put("n", track);
        o.put("r", rate).put("ch", channels).put("b", bits).put("art", hasArt).put("x", broken);
        return o;
    }

    static Song load(JSONObject o) {
        Song s = of(new File(o.optString("p")));
        s.title = o.optString("t");
        s.artist = o.optString("a");
        s.album = o.optString("al");
        s.albumArtist = o.optString("aa");
        s.codec = o.optString("c");
        s.container = o.optString("f");
        s.durationMs = o.optLong("d");
        s.dateAdded = o.optLong("da");
        s.dateModified = o.optLong("dm");
        s.size = o.optLong("s");
        s.track = o.optInt("n");
        s.rate = o.optInt("r");
        s.channels = o.optInt("ch");
        s.bits = o.optInt("b");
        s.hasArt = o.optBoolean("art");
        s.broken = o.optBoolean("x");
        s.setAlbumId();
        return s;
    }
}
