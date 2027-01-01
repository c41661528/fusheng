package tw.colin.shengjing;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import tw.colin.shengjing.meta.AudioFileInfo;

/** What is new in the Windows version: every format through FFmpeg, the library, tags, settings. args: an empty folder to work in. */
public final class WindowsTest {
    private static int ok, bad;

    private static void check(boolean good, String what) {
        if (good) ok++;
        else {
            bad++;
            System.out.println("FAIL " + what);
        }
    }

    private static void eq(Object want, Object got, String what) {
        check(want.equals(got), what + ": wanted " + want + ", got " + got);
    }

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0], "音樂 café");
        formats(dir);
        library(dir);
        tags();
        settings();
        covers();
        System.out.println("WindowsTest: " + ok + " ok, " + bad + " failed");
        System.exit(bad == 0 ? 0 : 1);
    }

    /** 6 seconds: left 1000 Hz at 0.5, right 3000 Hz at 0.25, and in the third second nothing. */
    private static void make(File f, int rate, String... codec) throws Exception {
        f.getParentFile().mkdirs();
        List<String> c = new ArrayList<>(Arrays.asList(AppDirs.tool("ffmpeg.exe"), "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i",
                "aevalsrc='0.5*sin(2*PI*1000*t)*(1-between(t,2,3))|0.25*sin(2*PI*3000*t)*(1-between(t,2,3))':s=" + rate + ":d=6",
                "-metadata", "title=歌 " + f.getName(), "-metadata", "artist=歌手", "-metadata", "album=專輯", "-metadata", "track=3/9"));
        c.addAll(Arrays.asList(codec));
        c.add(f.getPath());
        Process p = new ProcessBuilder(c).redirectErrorStream(true).start();
        String said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IOException(f.getName() + ": " + said);
    }

    private static float[] decode(File f, long fromUs, int rate) throws IOException {
        Process p = Ffmpeg.decode(f.getPath(), fromUs, rate, 2);
        byte[] b = p.getInputStream().readAllBytes();
        float[] out = new float[b.length / 4];
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out);
        return out;
    }

    /** How strong a tone is in one channel, from a second on, over half a second. */
    private static double tone(float[] x, int ch, int rate, double from, double hz) {
        double re = 0, im = 0;
        int n = rate / 2, s = (int) (from * rate);
        for (int i = 0; i < n && (s + i) * 2 + ch < x.length; i++) {
            re += x[(s + i) * 2 + ch] * Math.cos(2 * Math.PI * hz * i / rate);
            im += x[(s + i) * 2 + ch] * Math.sin(2 * Math.PI * hz * i / rate);
        }
        return 2 * Math.hypot(re, im) / n;
    }

    private static void formats(File dir) throws Exception {
        Object[][] all = {
                // file, rate, bits, lossless, how
                {"a16.flac", 44100, 16, true, "-c:a flac -sample_fmt s16"},
                {"a24.flac", 96000, 24, true, "-c:a flac -sample_fmt s32 -bits_per_raw_sample 24"},
                {"b192.flac", 192000, 24, true, "-c:a flac -sample_fmt s32 -bits_per_raw_sample 24"},
                {"c16.wav", 44100, 16, true, "-c:a pcm_s16le"},
                {"c24.wav", 96000, 24, true, "-c:a pcm_s24le"},
                {"c32f.wav", 48000, 32, true, "-c:a pcm_f32le"},
                {"d16.aiff", 44100, 16, true, "-c:a pcm_s16be -write_id3v2 1"},
                {"d24.aif", 96000, 24, true, "-c:a pcm_s24be -write_id3v2 1"},
                {"e.mp3", 44100, 0, false, "-c:a libmp3lame -b:a 192k"},
                {"f.m4a", 48000, 0, false, "-c:a aac -b:a 192k"},
                {"g16.m4a", 44100, 16, true, "-c:a alac -sample_fmt s16p"},
                {"g24.m4a", 96000, 24, true, "-c:a alac -sample_fmt s32p -bits_per_raw_sample 24"},
                {"h.ogg", 44100, 0, false, "-c:a libvorbis -q:a 6"},
                {"i.opus", 48000, 0, false, "-c:a libopus -b:a 160k"},
        };
        for (Object[] r : all) {
            String n = (String) r[0];
            File f = new File(dir, "格式/" + n);
            int rate = (Integer) r[1];
            make(f, rate, ((String) r[4]).split(" "));
            Song s = Song.of(f);
            s.size = f.length();
            s.fill(Ffmpeg.probe(f.getPath()));
            check(!s.broken, n + " can be played");
            eq("歌 " + n, s.title, n + " title");
            eq("歌手", s.artist, n + " artist");
            eq("專輯", s.album, n + " album");
            eq(3, s.track % 1000, n + " track");
            check(Math.abs(s.durationMs - 6000) < 60, n + " length " + s.durationMs);
            AudioFileInfo i = Player.readInfo(s);
            eq(rate, i.sampleRate, n + " rate");
            eq(r[2], i.bits, n + " bits");
            eq(r[3], i.lossless, n + " lossless");
            eq(2, i.channels, n + " channels");

            float[] x = decode(f, 0, rate);
            boolean lossy = !(Boolean) r[3];
            check(Math.abs(x.length / 2 - 6 * rate) <= (lossy ? 2400 : 0), n + " frames " + x.length / 2);
            double tol = lossy ? 0.03 : 0.002;
            check(Math.abs(tone(x, 0, rate, 1, 1000) - 0.5) < tol, n + " left " + tone(x, 0, rate, 1, 1000));
            check(Math.abs(tone(x, 1, rate, 1, 3000) - 0.25) < tol, n + " right " + tone(x, 1, rate, 1, 3000));
            check(tone(x, 0, rate, 1, 3000) < 0.01, n + " channels apart");
            check(tone(x, 0, rate, 2.25, 1000) < 0.01, n + " silence in the third second");

            // from 2.9 s on: 0.1 s of silence, then the tone; shows that seeking lands where it should
            float[] y = decode(f, 2_900_000, rate);
            int first = 0;
            while (first < y.length / 2 && Math.abs(y[first * 2]) < 0.1f) first++;
            check(Math.abs(first / (double) rate - 0.1) < (lossy ? 0.03 : 0.003), n + " seek is off by " + (first / (double) rate - 0.1) + " s");
        }
        // the same samples, bit for bit, at 24 bits
        float[] p = decode(new File(dir, "格式/a24.flac"), 0, 96000), q = decode(new File(dir, "格式/c24.wav"), 0, 96000);
        check(Arrays.equals(p, q), "24-bit FLAC and WAV are the same");
    }

    private static void library(File dir) throws Exception {
        File lib = new File(dir, "庫");
        make(new File(lib, "甲/2 b.mp3"), 44100, "-c:a", "libmp3lame");
        Files.copy(new File(lib, "甲/2 b.mp3").toPath(), new File(lib, "甲/10 a.MP3").toPath());
        new File(lib, ".隱藏").mkdirs();
        Files.copy(new File(lib, "甲/2 b.mp3").toPath(), new File(lib, ".隱藏/x.mp3").toPath());
        Files.copy(new File(lib, "甲/2 b.mp3").toPath(), new File(lib, "._2 b.mp3").toPath());
        Files.write(new File(lib, "empty.mp3").toPath(), new byte[0]);
        Files.write(new File(lib, "notes.txt").toPath(), "x".getBytes());
        Files.write(new File(lib, "broken.mp3").toPath(), "this is not music at all".getBytes());
        List<Song> all = Library.scan(List.of(lib.getPath(), new File(lib, "甲").getPath()), new ArrayList<>(), (d, t) -> {});
        eq(3, all.size(), "files found, each once");
        List<Song> l = Library.playable(all);
        eq(2, l.size(), "songs, without the broken file");
        Library.sort(l, Library.SORT_FILE);
        eq("2 b.mp3", l.get(0).fileName, "2 comes before 10");
        eq(1, Library.byAlbum(l).size(), "albums");
        eq(1, Library.byFolder(l).size(), "folders");
        check(Library.matches(l.get(0), "歌手"), "search by artist");
        check(!Library.matches(l.get(0), "沒有這首"), "search finds nothing");
        List<Song> saved = Library.saved();
        eq(3, saved.size(), "saved index");
        eq(l.get(0).id, Library.playable(saved).stream().filter(s -> s.fileName.equals("2 b.mp3")).findFirst().get().id, "the same id the next time");
        boolean[] opened = {false};
        Library.scan(List.of(lib.getPath()), saved, (d, t) -> opened[0] = true);
        check(!opened[0], "an unchanged file is not opened again");
    }

    private static String latin(String s, String cs) throws Exception {
        return new String(s.getBytes(cs), StandardCharsets.ISO_8859_1);
    }

    private static void tags() throws Exception {
        for (String s : new String[]{"Beyoncé", "Mötley Crüe", "Sigur Rós – Ágætis byrjun", "Plain", "米津玄師", "Don\u0092t you \u0093go\u0094", "It\u0092s, it\u0092s"})
            eq(s, TagText.repair(s), "stays");
        eq("周杰倫", TagText.repair(latin("周杰倫", "Big5")), "Big5");
        eq("米津玄師", TagText.repair(latin("米津玄師", "windows-31j")), "Shift-JIS");
        eq("2018 LIVE at 日本武道館", TagText.repair(latin("2018 LIVE at 日本武道館", "windows-31j")), "Shift-JIS after English");
        Song.Tags t = new Song.Tags(("{\n \"format\": {\n  \"tags\": {\n   \"artist\": \"凛\",\n   \"genre\": \"\uFFFDx\",\n   \"artist\": \"\uFFFD?\",\n"
                + "   \"genre\": \"Rock \\\"n\\\" roll\",\n   \"artist\": \"c\"\n  }\n }\n}\n").getBytes(StandardCharsets.UTF_8));
        eq("凛", t.get("artist"), "the first of two tags");
        eq("Rock \"n\" roll", t.get("genre"), "the readable of two tags");
    }

    private static void settings() {
        Prefs p = Prefs.open("test_prefs");
        p.put("n", 5);
        p.put("s", "字");
        p.put("b", true);
        p.put("gone", "x");
        p.put("gone", null);
        p.flush();
        eq(5, p.get("n", 0), "number");
        eq("字", p.get("s", ""), "text");
        eq(true, p.get("b", false), "switch");
        eq("none", p.get("gone", "none"), "removed");
    }

    private static void covers() {
        String secret = "https://discord.com/api/webhooks/123456789012345678/not-a-real-one_ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwx";
        String enc = CoverChannel.protect(secret);
        check(enc != null && !enc.contains("webhooks"), "the link is stored encrypted");
        eq(secret, CoverChannel.unprotect(enc), "and comes back");
        check(CoverChannel.unprotect("AAAA") == null, "rubbish is not a link");
        eq("https://cdn.discordapp.com:443/attachments/1/2/cover.jpg?ex=a&is=b&hm=c",
                CoverChannel.forStatus("https://cdn.discordapp.com/attachments/1/2/cover.jpg?ex=a&is=b&hm=c"), "picture link for the status");
        check(CoverChannel.forStatus("https://example.com/a.jpg") == null, "only Discord's own");
    }
}
