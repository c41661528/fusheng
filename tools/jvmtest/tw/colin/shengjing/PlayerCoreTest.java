package tw.colin.shengjing;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;

import tw.colin.floatlyrics.core.SongMatcher;
import tw.colin.floatlyrics.core.TrackInfo;
import tw.colin.shengjing.analysis.CorrTimeline;
import tw.colin.shengjing.analysis.Spectrum;
import tw.colin.shengjing.analysis.StereoMath;
import tw.colin.shengjing.audio.PcmConvert;
import tw.colin.shengjing.audio.PcmRing;
import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.meta.ByteSource;
import tw.colin.shengjing.meta.TagLyrics;

/** Plain-JVM tests for the player's analysis math, PCM handling and file-header / tag parsing. */
public final class PlayerCoreTest {
    private static int passed, failed;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static void check(boolean ok, String name) {
        if (ok) passed++;
        else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    private static void near(double exp, double act, double tol, String name) {
        boolean ok = Math.abs(exp - act) <= tol;
        if (!ok) System.out.println("  expected " + exp + " ± " + tol + " got " + act);
        check(ok, name);
    }

    private static void eq(Object exp, Object act, String name) {
        boolean ok = exp == null ? act == null : exp.equals(act);
        if (!ok) System.out.println("  expected <" + exp + "> got <" + act + ">");
        check(ok, name);
    }

    public static void main(String[] args) throws Exception {
        spectrum();
        stereo();
        polar();
        ring();
        timeline();
        convert();
        headers();
        tags();
        names();
        widgetColors();
        presence();
        covers();
        System.out.println("passed " + passed + ", failed " + failed);
        if (failed > 0) System.exit(1);
    }

    static void presence() {
        eq(null, PresenceInfo.fit(null), "no text");
        eq(null, PresenceInfo.fit("  "), "only spaces");
        eq("夜に駆ける", PresenceInfo.fit(" 夜に駆ける "), "trimmed");
        eq(2, PresenceInfo.fit("花").length(), "one character is made two");
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 126) sb.append('あ');
        eq(sb + "いう", PresenceInfo.fit(sb + "いう"), "128 characters fit");
        eq(sb + "い…", PresenceInfo.fit(sb + "いうえ"), "129 are cut to 128");
        eq(sb + "…", PresenceInfo.fit(sb + "\uD83C\uDFB5\uD83C\uDFB5"), "an emoji is not cut in half");
        PresenceInfo a = PresenceInfo.of("歌", "人", "", 30000, 200000, 1000000);
        eq(970000L, a.start, "start");
        eq(1170000L, a.end, "end");
        eq(null, a.album, "no album");
        eq(0L, PresenceInfo.of("歌", "人", "", 0, 0, 1000000).end, "unknown length has no end");
        check(a.same(PresenceInfo.of("歌", "人", "", 40300, 200000, 1010000)), "playing on is not news");
        check(!a.same(PresenceInfo.of("歌", "人", "", 60000, 200000, 1010000)), "a seek is");
        check(!a.same(PresenceInfo.of("歌二", "人", "", 30000, 200000, 1000000)), "another song is");
        check(!a.same(null), "after a pause");
    }

    /** One row of an iTunes answer. */
    private static String hit(int id, String title, String artist, String album, long ms, String art) {
        return "{\"wrapperType\":\"track\",\"kind\":\"song\",\"trackId\":" + id + ",\"trackName\":\"" + title + "\",\"artistName\":\"" + artist
                + "\",\"collectionName\":\"" + album + "\",\"trackTimeMillis\":" + ms
                + ",\"artworkUrl100\":\"https://img.test/" + art + "/100x100bb.jpg\"}";
    }

    /** Answers by shop; remembers what was asked. */
    private static final class Shops implements CoverFinder.Fetcher {
        final java.util.Map<String, String> rows = new java.util.HashMap<String, String>();
        final java.util.List<String> asked = new java.util.ArrayList<String>();
        boolean offline;

        @Override
        public String get(String url) throws java.io.IOException {
            asked.add(url);
            if (offline) throw new java.io.IOException("offline");
            for (String c : rows.keySet()) if (url.contains("country=" + c + "&")) return "{\"results\":[" + rows.get(c) + "]}";
            return "{\"resultCount\":0,\"results\":[]}";
        }
    }

    private static TrackInfo track(String title, String artist, String album, long ms) {
        return new TrackInfo(title, artist, album, ms, "");
    }

    static void covers() throws Exception {
        Shops shops = new Shops();
        CoverFinder f = new CoverFinder(new SongMatcher(null), shops);
        shops.rows.put("jp", hit(1, "テストの歌", "ある歌手", "ベスト盤", 200000, "best") + ","
                + hit(2, "テストの歌", "ある歌手", "春のテスト - EP", 200500, "ep"));
        eq("https://img.test/ep/512x512bb.jpg", f.find(track("テストの歌", "ある歌手", "春のテスト", 200000)), "the cover of the same album");
        eq("https://img.test/ep/512x512bb.jpg", f.find(track("テストの歌", "ある歌手", "春のテスト - EP", 200000)), "album named with its kind");
        eq("https://img.test/best/512x512bb.jpg", f.find(track("テストの歌", "ある歌手", "", 200000)), "no album: the best match");
        eq(3, shops.asked.size(), "a good first answer is enough");
        check(shops.asked.get(0).contains("country=jp"), "kana: the Japanese shop first");

        eq(null, f.find(track("テストの歌", "べつの人", "春のテスト", 200000)), "another artist's song of that name");
        eq(null, f.find(track("テストの歌", "ある歌手", "春のテスト", 260000)), "a very different length");
        shops.asked.clear();
        eq(null, f.find(track("テストの歌.flac", "", "", 200000)), "no artist");
        eq(0, shops.asked.size(), "no artist: nothing is asked");

        shops.rows.clear();
        shops.rows.put("jp", hit(3, "測試歌", "某歌手", "某專輯", 180000, "tw"));
        eq("https://img.test/tw/512x512bb.jpg", f.find(track("測試歌", "某歌手", "某專輯", 180000)), "found in the second shop");
        check(shops.asked.get(0).contains("country=tw") && shops.asked.get(1).contains("country=jp"), "no kana: the Taiwanese shop first");

        shops.rows.clear();
        shops.rows.put("jp", hit(4, "Test Song", "Test Band", "Test", 180000, new String(new char[300]).replace('\0', 'x')));
        eq(null, f.find(track("Test Song", "Test Band", "Test", 180000)), "an address too long for Discord");
        shops.offline = true;
        boolean threw = false;
        try {
            f.find(track("Test Song", "Test Band", "Test", 180000));
        } catch (java.io.IOException e) {
            threw = true;
        }
        check(threw, "offline is not the same as no cover");

        String k = PresenceInfo.of("歌", "人", "甲", 0, 0, 0).coverKey();
        eq(k, PresenceInfo.of("歌", "人", "甲", 5000, 200000, 9).coverKey(), "one cover wherever the song is");
        check(!k.equals(PresenceInfo.of("歌", "人", "乙", 0, 0, 0).coverKey()), "another album, another cover");
    }

    static void names() {
        final java.text.Collator col = java.text.Collator.getInstance(java.util.Locale.TRADITIONAL_CHINESE);
        col.setStrength(java.text.Collator.PRIMARY);
        String[] want = {"1 - a.flac", "01 - a.flac", "2.flac", "02 New Generation.flac", "10 b.flac", "100.mp3", "Track 2.flac",
                "track 10.flac", "Unravel.flac", "unravel 2.flac", "unravel 11.flac"};
        java.util.List<String> l = new java.util.ArrayList<String>(java.util.Arrays.asList(want));
        java.util.Comparator<String> cmp = new java.util.Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return NaturalOrder.files(col, a, b);
            }
        };
        for (int seed = 0; seed < 20; seed++) {
            java.util.Collections.shuffle(l, new java.util.Random(seed));
            java.util.Collections.sort(l, cmp);
            eq(java.util.Arrays.asList(want), l, "file names in number order " + seed);
        }
        // a sort must never contradict itself, or Java throws in the middle of it
        java.util.Random r = new java.util.Random(5);
        String[] bits = {"a", "B", " ", "0", "1", "02", "10", "-", "歌", "天", ".", "flac", "あ"};
        String[] x = new String[70];
        for (int i = 0; i < x.length; i++) {
            StringBuilder b = new StringBuilder();
            for (int k = r.nextInt(5); k >= 0; k--) b.append(bits[r.nextInt(bits.length)]);
            x[i] = b.toString();
        }
        boolean anti = true, trans = true;
        for (String a : x) for (String b : x) {
            int ab = Integer.signum(cmp.compare(a, b));
            anti &= ab == -Integer.signum(cmp.compare(b, a));
            for (String c : x) if (ab < 0 && cmp.compare(b, c) < 0) trans &= cmp.compare(a, c) < 0;
        }
        check(anti, "file name order: a<b is b>a");
        check(trans, "file name order: a<b<c is a<c");
        eq("2", NaturalOrder.mark("02 New Generation.flac"), "scroll mark: number without zeros");
        eq("0", NaturalOrder.mark("00.flac"), "scroll mark: zero");
        eq("2", NaturalOrder.mark("20241231_rec"), "scroll mark: long number");
        eq("U", NaturalOrder.mark(" unravel"), "scroll mark: letter");
        eq("天", NaturalOrder.mark("天ノ弱"), "scroll mark: Chinese");
        eq("", NaturalOrder.mark(""), "scroll mark: nothing");
    }

    static int[] flat(int n, int... colours) {
        int[] px = new int[n * n];
        for (int i = 0; i < px.length; i++) px[i] = colours[(i / n) * colours.length / n];
        return px;
    }

    static void widgetColors() {
        int n = 40;
        // whatever the cover, the text must stand out from the dark part and from the cover behind it
        java.util.Random r = new java.util.Random(3);
        double worstBg = 99, worstCover = 99, brightest = 0;
        for (int k = 0; k < 400; k++) {
            int c1 = WidgetColors.rgb(r.nextFloat() * 360, r.nextFloat(), r.nextFloat()), c2 = WidgetColors.rgb(r.nextFloat() * 360, r.nextFloat(), r.nextFloat());
            WidgetColors w = WidgetColors.of(flat(n, c1, c2), n, n);
            double bg = WidgetColors.luminance(w.bg);
            brightest = Math.max(brightest, bg);
            worstBg = Math.min(worstBg, (WidgetColors.luminance(w.tint2) + .05) / (bg + .05));
            for (boolean two : new boolean[]{false, true}) worstCover = Math.min(worstCover, Math.min(
                    w.contrast(w.tint, two ? WidgetColors.HIGH_AT : WidgetColors.TITLE_AT, w.shade(two)),
                    w.contrast(w.tint2, WidgetColors.ARTIST_AT, w.shade(two))));
        }
        check(worstBg >= 4.3, "widget: text on the dark part, worst contrast " + worstBg);
        check(worstCover >= 3.1, "widget: text on the cover, worst contrast " + worstCover);
        check(brightest < .03, "widget: the lower part stays dark, brightest " + brightest);
        WidgetColors blue = WidgetColors.of(flat(n, 0x1A35C8, 0x10239A, 0x0A1560), n, n);
        float[] h = WidgetColors.hsv(blue.bg);
        check(h[0] > 215 && h[0] < 245 && h[1] > .7f, "widget: a blue cover gives a blue widget, hue " + h[0]);
        check(blue.shade(false) < .05f, "widget: a dark cover needs no extra shade, " + blue.shade(false));
        WidgetColors white = WidgetColors.of(flat(n, 0xFFFFFF), n, n);
        check(WidgetColors.hsv(white.bg)[1] == 0 && WidgetColors.hsv(white.tint)[1] == 0, "widget: a grey cover stays grey");
        check(white.shade(false) > .25f && white.shade(true) > white.shade(false), "widget: a white cover gets darkened behind the text, " + white.shade(false));
        // a little colour in a mostly black picture decides, not the black
        int[] px = flat(n, 0x050505);
        for (int i = 0; i < px.length; i += 4) px[i] = 0xE02020;
        h = WidgetColors.hsv(WidgetColors.of(px, n, n).tint);
        check(h[0] < 12 || h[0] > 348, "widget: red on black gives red, hue " + h[0]);
    }

    static void spectrum() {
        int n = 4096, rate = 48000;
        Spectrum sp = new Spectrum(n);
        float[] x = new float[n];
        int bin = 256;                         // exactly on a bin: 3000 Hz
        double f = (double) bin * rate / n;
        for (int i = 0; i < n; i++) x[i] = (float) Math.sin(2 * Math.PI * f * i / rate);
        float[] db = new float[sp.bins()];
        sp.compute(x, 0, db);
        near(0, db[bin], 0.1, "full-scale sine reads 0 dB");
        int peak = 0;
        for (int k = 1; k < db.length; k++) if (db[k] > db[peak]) peak = k;
        eq(bin, peak, "peak at the tone's bin");
        check(db[bin + 40] < -90, "far from the tone is quiet");
        for (int i = 0; i < n; i++) x[i] *= 0.1f;
        sp.compute(x, 0, db);
        near(-20, db[bin], 0.1, "-20 dB sine");
        java.util.Arrays.fill(x, 0);
        sp.compute(x, 0, db);
        eq(Spectrum.FLOOR_DB, db[10], "silence at floor");
        float[] cols = new float[8];
        float[] in = new float[17];
        java.util.Arrays.fill(in, -100);
        in[5] = -3;
        Spectrum.columns(in, 17, cols, 8);
        near(-3, cols[2], 0, "column keeps its loudest bin");
        near(-100, cols[0], 0, "column 0");
    }

    static float[] stereoSine(int frames, double gl, double gr, double phase) {
        float[] lr = new float[frames * 2];
        for (int i = 0; i < frames; i++) {
            double t = 2 * Math.PI * 440 * i / 48000.0;
            lr[i * 2] = (float) (gl * Math.sin(t));
            lr[i * 2 + 1] = (float) (gr * Math.sin(t + phase));
        }
        return lr;
    }

    static void stereo() {
        StereoMath.Acc a = new StereoMath.Acc();
        a.addFrames(stereoSine(48000, 0.5, 0.5, 0), 0, 48000);
        near(1, a.corr(), 1e-6, "mono corr +1");
        near(0, a.sideShare(), 1e-6, "mono side share 0");
        near(0, a.balanceDb(), 1e-6, "mono balance 0 dB");
        eq("居中", StereoMath.balanceLabel(a.balanceDb()), "centre label");
        near(20 * Math.log10(0.5) - 3.0103, a.dbfsL(), 0.01, "sine RMS dBFS");

        a.reset();
        a.addFrames(stereoSine(48000, 0.5, 0.5, Math.PI), 0, 48000);
        near(-1, a.corr(), 1e-6, "anti-phase corr -1");
        near(1, a.sideShare(), 1e-6, "anti-phase all side");

        a.reset();
        a.addFrames(stereoSine(48000, 0.5, 0.5, Math.PI / 2), 0, 48000);
        near(0, a.corr(), 1e-3, "90° corr 0");
        near(0.5, a.sideShare(), 1e-3, "90° half side");

        a.reset();
        a.addFrames(stereoSine(48000, 0.5, 0.25, 0), 0, 48000);
        near(-6.02, a.balanceDb(), 0.01, "right 6 dB quieter");
        check(StereoMath.balanceLabel(a.balanceDb()).startsWith("偏左"), "left-heavy label");

        a.reset();
        a.addFrames(new float[2000], 0, 1000);
        check(a.silent() && Double.isNaN(a.corr()), "silence has no correlation");

        a.reset();
        a.addFrames(stereoSine(4800, 0.5, 0, 0), 0, 4800);
        near(0, a.corr(), 1e-9, "one silent channel reads 0");
        eq("+0.32", StereoMath.corrLabel(0.3249), "corr label");
    }

    static void polar() {
        near(0, StereoMath.angle(1, 1), 1e-9, "L=R top");
        near(0, StereoMath.angle(-1, -1), 1e-9, "L=R negative still top");
        near(Math.PI / 2, StereoMath.angle(0, 1), 1e-9, "R only right");
        near(3 * Math.PI / 2, StereoMath.angle(1, 0), 1e-9, "L only left");
        near(Math.PI, StereoMath.angle(1, -1), 1e-9, "anti-phase bottom");
        double[] bins = new double[StereoMath.POLAR_BINS];
        StereoMath.addPolar(stereoSine(4800, 0.5, 0.5, 0), 0, 4800, bins);
        eq(0, maxBin(bins), "mono lands in bin 0");
        double[] md = StereoMath.meanDirection(bins);
        near(1, md[1], 1e-6, "mono fully concentrated");
        bins = new double[StereoMath.POLAR_BINS];
        StereoMath.addPolar(stereoSine(4800, 0, 0.5, 0), 0, 4800, bins);
        eq(StereoMath.POLAR_BINS / 4, maxBin(bins), "right-only lands at 90°");
        float[] r = new float[StereoMath.POLAR_BINS];
        StereoMath.radii(bins, true, 1, r);
        near(0.92, r[StereoMath.POLAR_BINS / 4], 1e-6, "normalised max radius");
        near(0, r[0], 1e-6, "empty direction 0");
    }

    static int maxBin(double[] b) {
        int m = 0;
        for (int i = 1; i < b.length; i++) if (b[i] > b[m]) m = i;
        return m;
    }

    static void ring() {
        PcmRing r = new PcmRing(8);
        r.reset(100);
        float[] in = new float[20];
        for (int i = 0; i < 10; i++) {
            in[i * 2] = i;
            in[i * 2 + 1] = -i;
        }
        r.write(in, 0, 10);
        eq(110L, r.end(), "ring end");
        eq(102L, r.start(), "ring keeps capacity");
        float[] out = new float[8];
        eq(0, r.read(106, 4, out), "read held frames");
        near(6, out[0], 0, "frame 106 L");
        near(-9, out[7], 0, "frame 109 R");
        eq(-1, r.read(108, 4, out), "future frames not ready");
        eq(2, r.read(100, 4, out), "two frames too old");
        near(0, out[0], 0, "missing filled with zero");
        near(2, out[4], 0, "frame 102 after the gap");
    }

    static void timeline() {
        CorrTimeline t = new CorrTimeline(60000);    // 100 ms per cell
        eq(0, t.cellAt(0), "cell 0");
        eq(5, t.cellAt(550), "cell of 550 ms");
        eq(599, t.cellAt(99999), "clamped last cell");
        int rate = 48000;
        float[] a = stereoSine(rate, 0.5, 0.5, 0);           // 1 s in phase
        t.addFrames(a, 0, rate, 0, rate);
        float[] b = stereoSine(rate / 10, 0.5, 0.5, Math.PI); // 100 ms anti-phase at 5.0 s
        t.addFrames(b, 0, rate / 10, 5L * rate, rate);
        float[] v = new float[CorrTimeline.CELLS];
        t.values(v);
        near(1, v[3], 1e-3, "played cell in phase");
        near(-1, v[50], 1e-3, "anti-phase cell");
        check(Float.isNaN(v[20]), "unplayed cell is empty");
        CorrTimeline.Summary s = t.summary();
        eq(11, s.filled, "10 + 1 cells filled");
        eq(50, s.minCell, "lowest cell");
        eq(5050L, s.minMs, "lowest cell mid time");
        near(1.0 / 11, s.negShare, 1e-9, "negative share");
        near((10 - 1) / 11.0, s.mean, 1e-3, "mean corr");
    }

    static void convert() {
        ByteBuffer bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        bb.putShort((short) 16384).putShort((short) -32768).putShort((short) 0).putShort((short) 32767);
        bb.flip();
        float[] out = new float[4];
        PcmConvert.toStereo(bb, PcmConvert.PCM_16, 2, 2, out, 0);
        near(0.5, out[0], 1e-6, "16-bit L");
        near(-1, out[1], 1e-6, "16-bit R");
        bb = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) 0).put((byte) 0).put((byte) 0x40).put((byte) 0).put((byte) 0).put((byte) 0xC0);
        bb.flip();
        PcmConvert.toStereo(bb, PcmConvert.PCM_24_PACKED, 1, 2, out, 0);
        near(0.5, out[0], 1e-6, "24-bit mono to L");
        near(0.5, out[1], 1e-6, "24-bit mono to R");
        near(-0.5, out[2], 1e-6, "24-bit negative");
        bb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        bb.putFloat(0.25f).putFloat(-0.25f).putFloat(0.9f).putFloat(0.9f).putFloat(0.9f).putFloat(0.9f);
        bb.flip();
        float[] o6 = new float[2];
        PcmConvert.toStereo(bb, PcmConvert.PCM_FLOAT, 6, 1, o6, 0);
        near(0.25, o6[0], 0, "5.1 keeps front L");
        near(-0.25, o6[1], 0, "5.1 keeps front R");
        eq(0, bb.remaining(), "5.1 frame consumed whole");
        eq(10, PcmConvert.frames(60, PcmConvert.PCM_24_PACKED, 2), "frames of 24-bit stereo");
    }

    // ---------------------------------------------------------------- byte builders

    static byte[] le32(long v) {
        return new byte[]{(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)};
    }

    static byte[] le16(int v) {
        return new byte[]{(byte) v, (byte) (v >> 8)};
    }

    static byte[] be32(long v) {
        return new byte[]{(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v};
    }

    static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    static byte[] s(String x) {
        return x.getBytes(Charset.forName("ISO-8859-1"));
    }

    static byte[] flacFile(int rate, int ch, int bits, long total, byte[]... extraBlocks) {
        long v = ((long) rate << 44) | ((long) (ch - 1) << 41) | ((long) (bits - 1) << 36) | total;
        byte[] si = new byte[34];
        for (int i = 0; i < 8; i++) si[10 + i] = (byte) (v >>> (56 - 8 * i));
        byte[] streaminfo = cat(new byte[]{(byte) (extraBlocks.length == 0 ? 0x80 : 0), 0, 0, 34}, si);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(s("fLaC"), 0, 4);
        o.write(streaminfo, 0, streaminfo.length);
        for (int i = 0; i < extraBlocks.length; i++) {
            byte[] b = extraBlocks[i];
            b[0] = (byte) ((b[0] & 0x7F) | (i == extraBlocks.length - 1 ? 0x80 : 0));
            o.write(b, 0, b.length);
        }
        o.write(new byte[100], 0, 100);
        return o.toByteArray();
    }

    static byte[] vorbisBlock(String... comments) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] vendor = s("test");
        byte[] h = cat(le32(vendor.length), vendor, le32(comments.length));
        o.write(h, 0, h.length);
        for (String c : comments) {
            byte[] cb = c.getBytes(UTF8);
            byte[] e = cat(le32(cb.length), cb);
            o.write(e, 0, e.length);
        }
        byte[] body = o.toByteArray();
        return cat(new byte[]{4, (byte) (body.length >> 16), (byte) (body.length >> 8), (byte) body.length}, body);
    }

    static void headers() throws Exception {
        AudioFileInfo i = AudioFileInfo.read(ByteSource.of(flacFile(96000, 2, 24, 16704000)));
        eq("FLAC", i.format, "flac format");
        eq(96000, i.sampleRate, "flac rate");
        eq(24, i.bits, "flac bits");
        eq(2, i.channels, "flac channels");
        eq(16704000L, i.totalFrames, "flac total");
        eq("96 kHz", i.rateText(), "rate text");
        eq("44.1 kHz", AudioFileInfo.rateText(44100), "44.1 text");

        byte[] id3 = cat(s("ID3"), new byte[]{3, 0, 0, 0, 0, 0, 20}, new byte[20]);
        i = AudioFileInfo.read(ByteSource.of(cat(id3, flacFile(44100, 1, 16, 1000))));
        eq(44100, i.sampleRate, "flac after ID3");
        eq(1, i.channels, "flac mono");

        byte[] fmt = cat(le16(1), le16(2), le32(192000), le32(192000 * 6), le16(6), le16(24));
        byte[] wav = cat(s("RIFF"), le32(1000), s("WAVE"), s("LIST"), le32(3), s("abc"), new byte[1],
                s("fmt "), le32(16), fmt, s("data"), le32(600), new byte[600]);
        i = AudioFileInfo.read(ByteSource.of(wav));
        eq("WAV", i.format, "wav format");
        eq(192000, i.sampleRate, "wav rate");
        eq(24, i.bits, "wav bits");
        eq(100L, i.totalFrames, "wav frames (odd chunk padded)");

        byte[] ext = cat(le16(0xFFFE), le16(2), le32(48000), le32(48000 * 8), le16(8), le16(32), le16(22), le16(32),
                le32(3), le16(3), new byte[14]);
        wav = cat(s("RIFF"), le32(1000), s("WAVE"), s("fmt "), le32(40), ext, s("data"), le32(80), new byte[80]);
        i = AudioFileInfo.read(ByteSource.of(wav));
        check(i.floatSamples && i.bits == 32, "extensible float wav");
        eq("32 bit 浮點", i.bitsText(), "float bits text");

        byte[] rate80 = {0x40, 0x0E, (byte) 0xAC, 0x44, 0, 0, 0, 0, 0, 0};    // 44100
        byte[] comm = cat(new byte[]{0, 2}, be32(1234), new byte[]{0, 16}, rate80);
        byte[] aiff = cat(s("FORM"), be32(100), s("AIFF"), s("COMM"), be32(18), comm, s("SSND"), be32(8), new byte[8]);
        i = AudioFileInfo.read(ByteSource.of(aiff));
        eq("AIFF", i.format, "aiff");
        eq(44100, i.sampleRate, "aiff rate");
        eq(16, i.bits, "aiff bits");

        byte[] mp3 = cat(new byte[]{0, 0, (byte) 0xFF, (byte) 0xFB, (byte) 0x90, (byte) 0xC4}, new byte[200]);
        i = AudioFileInfo.read(ByteSource.of(mp3));
        eq("MP3", i.format, "mp3");
        eq(44100, i.sampleRate, "mp3 rate");
        eq(1, i.channels, "mp3 mono (mode 3)");
        eq("有損壓縮", i.bitsText(), "lossy bits text");

        byte[] opusHead = cat(s("OpusHead"), new byte[]{1, 2, 0, 0}, le32(44100), new byte[3]);
        byte[] ogg = cat(s("OggS"), new byte[22], new byte[]{1, (byte) opusHead.length}, opusHead, new byte[50]);
        i = AudioFileInfo.read(ByteSource.of(ogg));
        eq("Opus", i.format, "opus");
        eq(44100, i.sampleRate, "opus input rate");
    }

    static byte[] id3Tag(int ver, byte[]... frames) {
        byte[] body = cat(frames);
        int n = body.length;
        byte[] size = {(byte) ((n >> 21) & 0x7F), (byte) ((n >> 14) & 0x7F), (byte) ((n >> 7) & 0x7F), (byte) (n & 0x7F)};
        return cat(s("ID3"), new byte[]{(byte) ver, 0, 0}, size, body);
    }

    static byte[] frame(int ver, String id, byte[] data) {
        int n = data.length;
        byte[] size = ver == 4
                ? new byte[]{(byte) ((n >> 21) & 0x7F), (byte) ((n >> 14) & 0x7F), (byte) ((n >> 7) & 0x7F), (byte) (n & 0x7F)}
                : be32(n);
        return cat(s(id), size, new byte[]{0, 0}, data);
    }

    static void tags() throws Exception {
        String lrc = "[00:01.00]第一句\n[00:03.50]二番目の歌詞";
        byte[] f = flacFile(48000, 2, 16, 10, vorbisBlock("TITLE=x", "LYRICS=" + lrc));
        eq(lrc, TagLyrics.read(ByteSource.of(f)), "flac LYRICS");
        f = flacFile(48000, 2, 16, 10, vorbisBlock("COMMENT=https://example.com/a", "LYRICS=x"));
        eq("https://example.com/a", TagLyrics.comment(ByteSource.of(f)), "flac COMMENT");
        eq(null, TagLyrics.comment(ByteSource.of(flacFile(48000, 2, 16, 10, vorbisBlock("TITLE=t")))), "no comment");
        f = flacFile(48000, 2, 16, 10, new byte[]{1, 0, 0, 2, 0, 0}, vorbisBlock("unsyncedlyrics=純文字\n第二行"));
        eq("純文字\n第二行", TagLyrics.read(ByteSource.of(f)), "flac UNSYNCEDLYRICS after padding block");
        eq(null, TagLyrics.read(ByteSource.of(flacFile(48000, 2, 16, 10))), "flac without lyrics");

        byte[] utf8 = lrc.getBytes(UTF8);
        byte[] uslt = cat(new byte[]{3}, s("jpn"), s("desc"), new byte[]{0}, utf8);
        byte[] mp3 = cat(id3Tag(4, frame(4, "TIT2", cat(new byte[]{3}, s("t"))), frame(4, "USLT", uslt)),
                new byte[]{(byte) 0xFF, (byte) 0xFB, (byte) 0x90, (byte) 0x44}, new byte[100]);
        eq(lrc, TagLyrics.read(ByteSource.of(mp3)), "id3v2.4 USLT utf-8");

        byte[] u16 = "歌詞テスト".getBytes(Charset.forName("UTF-16"));   // with BOM
        uslt = cat(new byte[]{1}, s("eng"), new byte[]{(byte) 0xFF, (byte) 0xFE, 0, 0}, u16);
        mp3 = cat(id3Tag(3, frame(3, "USLT", uslt)), new byte[50]);
        eq("歌詞テスト", TagLyrics.read(ByteSource.of(mp3)), "id3v2.3 USLT utf-16");
        byte[] comm = cat(new byte[]{3}, s("eng"), new byte[]{0}, "好歌".getBytes(UTF8));
        mp3 = cat(id3Tag(3, frame(3, "COMM", comm)), new byte[50]);
        eq("好歌", TagLyrics.comment(ByteSource.of(mp3)), "id3 COMM");

        byte[] sylt = cat(new byte[]{3}, s("jpn"), new byte[]{2, 1}, new byte[]{0},
                "一".getBytes(UTF8), new byte[]{0}, be32(1500), "二".getBytes(UTF8), new byte[]{0}, be32(62340));
        mp3 = cat(id3Tag(3, frame(3, "SYLT", sylt)), new byte[50]);
        eq("[00:01.50]一\n[01:02.34]二\n", TagLyrics.read(ByteSource.of(mp3)), "SYLT to LRC");

        byte[] dataAtom = cat(be32(16 + utf8.length), s("data"), be32(1), be32(0), utf8);
        byte[] lyr = cat(be32(8 + dataAtom.length), cat(s(""), new byte[]{(byte) 0xA9}, s("lyr")), dataAtom);
        byte[] ilst = cat(be32(8 + lyr.length), s("ilst"), lyr);
        byte[] meta = cat(be32(12 + ilst.length), s("meta"), new byte[4], ilst);
        byte[] udta = cat(be32(8 + meta.length), s("udta"), meta);
        byte[] mvhd = cat(be32(16), s("mvhd"), new byte[8]);
        byte[] moov = cat(be32(8 + mvhd.length + udta.length), s("moov"), mvhd, udta);
        byte[] m4a = cat(be32(16), s("ftyp"), s("M4A "), be32(0), be32(16), s("mdat"), new byte[8], moov);
        eq(lrc, TagLyrics.read(ByteSource.of(m4a)), "mp4 ©lyr");

        byte[] wavId3 = id3Tag(3, frame(3, "USLT", cat(new byte[]{0}, s("eng"), new byte[]{0}, s("la la"))));
        byte[] wav = cat(s("RIFF"), le32(100), s("WAVE"), s("fmt "), le32(16), new byte[16],
                s("data"), le32(4), new byte[4], s("id3 "), le32(wavId3.length), wavId3);
        eq("la la", TagLyrics.read(ByteSource.of(wav)), "wav id3 chunk");
    }
}
