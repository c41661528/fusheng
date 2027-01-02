package tw.colin.shengjing.cast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import tw.colin.shengjing.meta.AudioFileInfo;

/**
 * In which format a song goes to a device: the file as it is when the device takes that, else decoded, with the rate and
 * the bit depth only lowered when the device says so or has refused more.
 */
final class CastPlan {
    private static final String[][] NAMES = {       // the first one is used when the device doesn't say
            {"MP3", "audio/mpeg", "audio/mp3", "audio/x-mp3", "audio/x-mpeg", "audio/mpeg3", "audio/mpg"},
            {"FLAC", "audio/flac", "audio/x-flac", "application/flac", "application/x-flac"},
            {"WAV", "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave", "audio/x-wave"},
            {"AIFF", "audio/aiff", "audio/x-aiff"},
            {"AAC", "audio/mp4", "audio/m4a", "audio/x-m4a"},
            {"ADTS", "audio/aac", "audio/x-aac", "audio/aacp", "audio/vnd.dlna.adts"},
            {"OGG", "audio/ogg", "audio/x-ogg", "application/ogg", "audio/vorbis"},
            {"OPUS", "audio/opus", "audio/x-opus"},
            {"WMA", "audio/x-ms-wma"},
    };
    private static final String FLAGS = "DLNA.ORG_FLAGS=01700000000000000000000000000000";

    /** What the device's list means for us. */
    static final class Sink {
        final List<String> mimes = new ArrayList<String>();
        final List<Integer> l16 = new ArrayList<Integer>();     // rates of two-channel L16
        boolean any;                                            // it said nothing useful, or takes everything

        static Sink parse(String s) {
            Sink k = new Sink();
            if (s.length() > 200000) s = s.substring(0, 200000);
            for (String e : s.split(",")) {
                String[] p = e.trim().split(":", 4);
                if (p.length < 3 || !p[0].equalsIgnoreCase("http-get") && !p[0].equals("*")) continue;
                String m = p[2].trim().toLowerCase(Locale.ROOT).replace(" ", "");
                String bare = m.split(";", 2)[0];
                if (bare.equals("*") || bare.equals("audio/*") || bare.equals("*/*")) k.any = true;
                else if (bare.equals("audio/l16")) {
                    int rate = number(m, "rate="), ch = number(m, "channels=");
                    if (ch == 0 || ch == 2) k.l16.add(rate >= 8000 && rate <= 384000 ? rate : 44100);
                } else k.mimes.add(m);
            }
            boolean audio = !k.l16.isEmpty();
            for (String m : k.mimes) audio |= m.startsWith("audio/") || m.contains("ogg") || m.contains("flac");
            if (!audio) k.any = true;
            return k;
        }

        private static int number(String m, String key) {
            int a = m.indexOf(";" + key);
            if (a < 0) return 0;
            int b = a = a + 1 + key.length();
            while (b < m.length() && b - a < 7 && Character.isDigit(m.charAt(b))) b++;
            return b == a ? 0 : Integer.parseInt(m.substring(a, b));
        }

        /** How the device writes this kind, or null if it doesn't take it. */
        String name(String kind) {
            for (String[] n : NAMES) {
                if (!n[0].equals(kind)) continue;
                for (String m : mimes) for (int i = 1; i < n.length; i++) if (m.split(";")[0].equals(n[i]) && !m.contains("codecs=")) return n[i];
                return null;
            }
            return null;
        }
    }

    /** One way to send the song. */
    static final class Step {
        static final int FILE = 0, WAV = 1, L16 = 2;
        final int how, maxRate, maxBits;
        final String mime;

        Step(int how, String mime, int maxRate, int maxBits) {
            this.how = how;
            this.mime = mime;
            this.maxRate = maxRate;
            this.maxBits = maxBits;
        }
    }

    /** Ready to be served. */
    static final class Ready {
        MediaServer.Content content;
        String mime, features, ext, text;
        int rate, bits;                                         // when converted
        boolean converted;
    }

    private CastPlan() {}

    static String kind(CastSong s) {
        AudioFileInfo i = s.info();
        String f = i == null ? "" : i.format, b = s.badge();
        if (f.equals("FLAC") || f.equals("MP3") || f.equals("WAV")) return f;
        if (f.startsWith("AIFF")) return i.lossless && !i.floatSamples && f.equals("AIFF") ? "AIFF" : "OTHER";
        if (f.equals("Opus")) return "OPUS";
        if (f.equals("Vorbis")) return "OGG";
        if (b.equals("AAC")) return s.ext().equals("aac") ? "ADTS" : i != null && i.lossless ? "ALAC" : "AAC";
        if (f.isEmpty() && (b.equals("MP3") || b.equals("FLAC") || b.equals("WAV")) || b.equals("WMA")) return b;
        return "OTHER";
    }

    private static String standard(String kind) {
        for (String[] n : NAMES) if (n[0].equals(kind)) return n[1];
        return null;
    }

    static int bits(AudioFileInfo i) {
        return i == null || i.floatSamples || !i.lossless ? 0 : i.bits;
    }

    static List<Step> steps(CastSong s, Sink sink) {
        List<Step> out = new ArrayList<Step>();
        String kind = kind(s), mime = sink.name(kind);
        boolean exact = !(kind.equals("WAV") && s.info() != null && s.info().floatSamples);     // "WAV" rarely means floating point
        if (mime == null && sink.any && !kind.equals("OTHER") && !kind.equals("WMA") && !kind.equals("OPUS")) mime = standard(kind);
        if (mime != null && exact) out.add(new Step(Step.FILE, mime, 0, 0));
        String wav = sink.name("WAV");
        if (wav == null && (sink.any || sink.l16.isEmpty())) wav = standard("WAV");
        if (wav != null) {
            if (out.isEmpty()) out.add(new Step(Step.WAV, wav, 0, 24));
            out.add(new Step(Step.WAV, wav, 48000, 16));
        }
        if (!sink.l16.isEmpty()) {
            int have = s.info() == null ? 44100 : s.info().sampleRate, best = 0;
            for (int r : sink.l16) {            // the song's own rate, else the nearest above it, else the highest
                if (r == have) best = r;
                else if (best != have && (best == 0 || best < have && r > best || r > have && r < best)) best = r;
            }
            out.add(new Step(Step.L16, "audio/L16;rate=" + best + ";channels=2", best, 16));
        }
        return out;
    }

    /** What a refusal is remembered by, so that the next song like this one doesn't go through it again. */
    static String signature(CastSong s, Step t) {
        AudioFileInfo i = s.info();
        return t.how + "|" + t.mime + "|" + t.maxRate + "|" + (i == null ? "?" : i.sampleRate + "/" + i.bits + "/" + i.channels);
    }

    static Ready ready(CastSong s, Step t) throws IOException {
        Ready r = new Ready();
        r.mime = t.mime;
        if (t.how == Step.FILE) {
            r.content = s.file();
            if (r.content.length() <= 0) throw new IOException("empty file");
            r.ext = s.ext().matches("[a-z0-9]{1,5}") ? s.ext() : "bin";
            r.features = (t.mime.equals("audio/mpeg") ? "DLNA.ORG_PN=MP3;" : "") + "DLNA.ORG_OP=01;DLNA.ORG_CI=0;" + FLAGS;
            r.text = "原始檔案，沒有轉換";
            return r;
        }
        int rate;
        long frames;
        PcmSource p = s.decoded().open();       // only the decoder knows for sure what comes out of it
        try {
            rate = p.rate();
            frames = p.frames();
        } finally {
            p.close();
        }
        if (rate <= 0 || frames <= 0) throw new IOException("unknown length");
        int bits = bits(s.info()), outBits = s.info() != null && s.info().lossless && bits != 16 ? Math.min(24, t.maxBits) : 16, outRate = rate;
        if (t.how == Step.L16) outRate = t.maxRate;
        else if (t.maxRate > 0 && rate > t.maxRate) outRate = rate % 11025 == 0 ? 44100 : 48000;
        if (PcmContent.size(frames, outBits) > PcmContent.MAX_DATA) {          // hours of it: too much for a WAV file
            outBits = 16;
            if (rate > 48000) outRate = rate % 11025 == 0 ? 44100 : 48000;
        }
        boolean wav = t.how == Step.WAV;
        long n = outRate == rate ? frames : (frames * outRate + rate - 1) / rate;
        r.content = new PcmContent(s.decoded(), outRate, outBits, n, wav, bits, outRate != rate);
        r.ext = wav ? "wav" : "pcm";
        r.features = (wav ? "" : "DLNA.ORG_PN=LPCM;") + "DLNA.ORG_OP=01;DLNA.ORG_CI=1;" + FLAGS;
        r.converted = true;
        r.rate = outRate;
        r.bits = outBits;
        r.text = "轉成 " + (wav ? "WAV" : "PCM") + "（" + AudioFileInfo.rateText(outRate) + " / " + outBits + " bit）送出";
        return r;
    }

    /** What the device shows about the song (DIDL-Lite). */
    static String meta(CastSong s, Ready r, String url, String coverUrl) throws IOException {
        StringBuilder b = new StringBuilder("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>")
                .append(Xml.escape(s.title)).append("</dc:title>");
        if (!s.artist.isEmpty()) b.append("<dc:creator>").append(Xml.escape(s.artist)).append("</dc:creator><upnp:artist>")
                .append(Xml.escape(s.artist)).append("</upnp:artist>");
        if (!s.album.isEmpty()) b.append("<upnp:album>").append(Xml.escape(s.album)).append("</upnp:album>");
        if (coverUrl != null) b.append("<upnp:albumArtURI>").append(Xml.escape(coverUrl)).append("</upnp:albumArtURI>");
        b.append("<upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo=\"http-get:*:").append(Xml.escape(r.mime)).append(':')
                .append(r.features).append("\" size=\"").append(r.content.length()).append('"');
        if (s.durationMs > 0) b.append(" duration=\"").append(Control.time(s.durationMs)).append(".000\"");
        return b.append('>').append(Xml.escape(url)).append("</res></item></DIDL-Lite>").toString();
    }
}
