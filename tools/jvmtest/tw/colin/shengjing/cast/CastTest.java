package tw.colin.shengjing.cast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import tw.colin.shengjing.meta.AudioFileInfo;

/** Casting, on the JVM and against {@link FakeRenderer}: nothing here leaves this computer. */
public final class CastTest {
    private static int passed, failed;

    private static void check(boolean ok, String name) {
        if (ok) passed++;
        else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    private static void eq(Object exp, Object act, String name) {
        boolean ok = exp == null ? act == null : exp.equals(act);
        if (!ok) System.out.println("  expected <" + exp + "> got <" + act + ">");
        check(ok, name);
    }

    private static void near(double exp, double act, double tol, String name) {
        boolean ok = Math.abs(exp - act) <= tol;
        if (!ok) System.out.println("  expected " + exp + " ± " + tol + " got " + act);
        check(ok, name);
    }

    private interface Cond {
        boolean ok() throws Exception;
    }

    private static boolean until(String name, int ms, Cond c) throws Exception {
        long end = System.nanoTime() + ms * 1000000L;
        boolean ok = c.ok();
        while (!ok && System.nanoTime() < end) {
            Thread.sleep(5);
            ok = c.ok();
        }
        check(ok, name);
        return ok;
    }

    public static void main(String[] args) throws Exception {
        typed();
        xml();
        strangeHttp();
        descriptions();
        discovery();
        times();
        clock();
        plans();
        pcm();
        resampling();
        server();
        playing();
        seeking();
        ending();
        remoteControl();
        formats();
        difficultDevices();
        goingAway();
        System.out.println("CastTest: passed " + passed + ", failed " + failed);
        System.exit(failed > 0 ? 1 : 0);
    }

    // ------------------------------------------------------------------ addresses typed in

    private static boolean near(String a, String own) {
        return Receiver.near(LanHttp.literal(a), LanHttp.literal(own));
    }

    private static boolean resolves(String s) {
        try {
            return Typed.parse(s).resolve() != null;
        } catch (IOException e) {
            return false;
        }
    }

    static void typed() {
        eq("100.101.102.103", String.valueOf(Typed.parse(" 100.101.102.103 ")), "address");
        eq(Receiver.PORT, Typed.parse("my-pc").port, "the usual port");
        eq("my-pc.tail1.ts.net:81", String.valueOf(Typed.parse("My-PC.tail1.ts.net:81")), "name and port");
        for (String bad : new String[]{"", ":", "1.2.3", "100.1.1.256", "a b", "http://100.1.1.1", "100.1.1.1/x", "a_b", "-a", "a..b", "x:0", "x:99999", "x:y", "user@pc", "電腦", "[::1]"})
            check(Typed.parse(bad) == null, "not an address: " + bad);
        check(resolves("100.101.102.103") && resolves("192.168.1.9") && resolves("127.0.0.1"), "private ones");
        for (String bad : new String[]{"8.8.8.8", "100.63.1.1", "100.128.0.1", "172.32.0.1"}) check(!resolves(bad), "not on the internet: " + bad);
        check(near("192.168.1.5", "192.168.1.2") && near("10.0.0.5", "192.168.1.2"), "neighbours at home");
        check(!near("8.8.8.8", "192.168.1.2") && !near("127.0.0.1", "192.168.1.2"), "others");
        check(!near("100.101.102.103", "192.168.1.2"), "at home, that range is nobody we know");
        check(near("100.101.102.103", "100.64.0.9") && !near("192.168.1.5", "100.64.0.9") && !near("8.8.8.8", "100.64.0.9"), "on Tailscale only others there");
    }

    // ------------------------------------------------------------------ what devices say

    private static boolean xmlFails(String s) {
        try {
            Xml.parse(s);
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    static void xml() throws Exception {
        Xml.Node n = Xml.parse("\uFEFF<?xml version='1.0'?><!-- a > b --><a:r x='>'><b>1 &lt;&#50;&#x33;&amp;amp;</b><c/><b>x</b><d><![CDATA[<&>]]></d></a:r> junk");
        eq("r", n.name, "name without prefix");
        eq("1 <23&amp;", n.text("b"), "entities, once");
        eq("<&>", n.text("d"), "CDATA");
        eq("", n.text("none"), "missing child");
        check(xmlFails("<!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><r>&x;</r>"), "no document types, so no entities");
        eq("&x;&#xZZ;&#99999999;", Xml.parse("<r>&x;&#xZZ;&#99999999;</r>").text(), "unknown entities stay text");
        for (String bad : new String[]{"", "hello", "<a>", "<a><b></a></b>", "<a", "</a>", "<a x='>", "<a><![CDATA[", "<>", "<!-- "}) check(xmlFails(bad), "broken: " + bad);
        StringBuilder deep = new StringBuilder(), wide = new StringBuilder("<a>");
        for (int i = 0; i < 100000; i++) deep.append("<a>");
        for (int i = 0; i < 100000; i++) wide.append("<b/>");
        check(xmlFails(deep.toString()), "too deep");
        check(xmlFails(wide + "</a>"), "too many");
        eq("a&lt;b&gt;&amp;&quot;&apos;花\uD83C\uDFB5", Xml.escape("a<b>&\"'花\u0000\u0008\uD83C\uDFB5\uD83C"), "escape drops what XML forbids");
    }

    /** Answers one connection with these bytes, slowly if asked to. */
    private static URL raw(final byte[] answer, final int pauseMs) throws Exception {
        final ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread() {
            @Override
            public void run() {
                try {
                    Socket c = s.accept();
                    c.getInputStream().read(new byte[4096]);
                    for (int i = 0; i < answer.length; i += pauseMs > 0 ? 1 : answer.length) {
                        c.getOutputStream().write(answer, i, pauseMs > 0 ? 1 : answer.length);
                        if (pauseMs > 0) Thread.sleep(pauseMs);
                    }
                    c.close();
                    s.close();
                } catch (Exception ignored) {
                }
            }
        };
        t.setDaemon(true);
        t.start();
        return new URL("http://127.0.0.1:" + s.getLocalPort() + "/x");
    }

    private static String get(String answer, int pauseMs, int max, int readMs) throws Exception {
        try {
            LanHttp.Reply r = LanHttp.get(new Local(), raw(answer.getBytes("UTF-8"), pauseMs), max, 1000, readMs);
            return r.code + " " + new String(r.body, "UTF-8");
        } catch (IOException e) {
            return "failed";
        }
    }

    /** This computer. */
    private static final class Local implements Route {
        @Override
        public InetAddress address() {
            return LanHttp.literal("127.0.0.1");
        }

        @Override
        public Socket socket() {
            return new Socket();
        }

        @Override
        public java.net.DatagramSocket udp() throws IOException {
            return new java.net.DatagramSocket(0, address());
        }
    }

    static void strangeHttp() throws Exception {
        eq("200 hello", get("HTTP/1.1 200 OK\r\ncontent-LENGTH: 5\r\n\r\nhello, more", 0, 100, 1000), "length");
        eq("200 hello", get("HTTP/1.0 200\n\nhello", 0, 100, 1000), "until it hangs up, bare newlines");
        eq("200 hello", get("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2;x=1\r\nhe\r\n3\r\nllo\r\n0\r\n\r\n", 0, 100, 1000), "chunks");
        for (String bad : new String[]{"", "\r\n", "SSH-2.0-x\r\n\r\n", "HTTP/1.1 abc\r\n\r\n", "HTTP/1.1 200 OK\r\nContent-Length: -5\r\n\r\n",
                "HTTP/1.1 200 OK\r\nContent-Length: 50\r\n\r\nshort", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nFFFFFFFFFF\r\n"})
            eq("failed", get(bad, 0, 100, 1000), "broken: " + bad.trim());
        char[] big = new char[200000];
        Arrays.fill(big, 'x');
        eq("failed", get("HTTP/1.1 200 OK\r\n\r\n" + new String(big), 0, 100, 1000), "body too long");
        eq("failed", get("HTTP/1.1 200 OK\r\nX: " + new String(big), 0, 1000000, 1000), "header too long");
        long t = System.nanoTime();
        eq("failed", get("HTTP/1.1 200 OK\r\n\r\n" + new String(big), 60, 1000000, 400), "one byte at a time doesn't go on for ever");
        check(System.nanoTime() - t < 1500000000L, "the limit is for the whole answer");
        for (String h : new String[]{"example.com", "1.2.3", "1.2.3.256", "::1", "", "0x7f.0.0.1"}) eq(null, LanHttp.literal(h), "no number: " + h);
        try {
            LanHttp.get(new Local(), new URL("http://localhost/"), 10, 100, 100);
            check(false, "no names");
        } catch (IOException e) {
            check(true, "no names");
        }
    }

    private static Renderer describe(String xml) {
        try {
            return Renderer.parse(xml.getBytes("UTF-8"), new URL("http://10.0.0.5:8080/a/desc.xml"));
        } catch (IOException e) {
            return null;
        }
    }

    private static String dev(String base, String name, String avt, String url) {
        return "<root>" + base + "<device><friendlyName>" + name + "</friendlyName><UDN>u</UDN><serviceList><service><serviceType>" + avt
                + "</serviceType><controlURL>" + url + "</controlURL><SCPDURL/></service></serviceList></device></root>";
    }

    static void descriptions() throws Exception {
        String avt = "urn:schemas-upnp-org:service:AVTransport:2";
        eq("http://10.0.0.5:8080/a/c?x=1", describe(dev("", "TV", avt, "c?x=1")).transport.control.toString(), "next to the description");
        eq("http://10.0.0.5:8080/c", describe(dev("", "TV", avt, "/c")).transport.control.toString(), "absolute path");
        eq("http://10.0.0.5:9/c", describe(dev("<URLBase>http://10.0.0.5:9/</URLBase>", "TV", avt, "/c")).transport.control.toString(), "URLBase");
        eq("http://10.0.0.5:8080/c", describe(dev("<URLBase>http://evil.test/</URLBase>", "TV", avt, "/c")).transport.control.toString(), "a URLBase elsewhere doesn't count");
        for (String u : new String[]{"http://10.0.0.6/c", "https://10.0.0.5/c", "file:///c", "", "http://a@10.0.0.5/c", "/c&#10;X: y"})
            eq(null, describe(dev("", "TV", avt, u)), "can't be told to go to " + u);
        eq(null, describe(dev("", "TV", "urn:schemas-upnp-org:service:ContentDirectory:1", "/c")), "a server is no player");
        eq(null, describe("<html><body>router</body></html>"), "a web page");
        eq("a b", describe(dev("", " a\n\u202E\u0007 b ", avt, "/c")).name, "odd characters in the name");
        eq("10.0.0.5", describe(dev("", "", avt, "/c")).name, "no name");
        StringBuilder l = new StringBuilder();
        for (int i = 0; i < 500; i++) l.append("長");
        eq(60, describe(dev("", l.toString(), avt, "/c")).name.length(), "long name");
    }

    static void discovery() throws Exception {
        final FakeRenderer d = new FakeRenderer();
        final List<Renderer> got = Collections.synchronizedList(new ArrayList<Renderer>());
        Ssdp s = new Ssdp();
        s.search(d, d.search(), 900, new Ssdp.Found() {
            @Override
            public void onFound(Renderer r) {
                got.add(r);
            }
        });
        eq(1, got.size(), "found once, and nothing from the nonsense around it");
        eq("客廳 & 電視", got.get(0).name, "its name, from a device inside another");
        eq("uuid:fake", got.get(0).id, "its id");
        check(got.get(0).rendering != null && got.get(0).connection != null, "its services");
        check(d.count("search") >= 3, "asked more than once");
        final Ssdp q = new Ssdp();
        long t = System.nanoTime();
        new Thread() {
            @Override
            public void run() {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ignored) {
                }
                q.stop();
            }
        }.start();
        q.search(d, d.search(), 20000, new Ssdp.Found() {
            @Override
            public void onFound(Renderer r) {
            }
        });
        check(System.nanoTime() - t < 3000000000L, "stops when told to");
        d.die();
    }

    static void times() {
        eq("1:02:03", Control.time(3723999), "time");
        eq(3723000L, Control.parseTime("1:02:03"), "whole seconds");
        eq(3723450L, Control.parseTime("01:02:03.45"), "fraction");
        eq(3000L, Control.parseTime("0:00:03.1/2"), "fraction as a fraction");
        for (String s : new String[]{"", "NOT_IMPLEMENTED", "-1:00:00", "99", "1:2", "9999999999:00:00"}) eq(-1L, Control.parseTime(s), "no time: " + s);
    }

    /** A device that answers in whole seconds: how far off is what we show? */
    static void clock() {
        PositionClock c = new PositionClock();
        c.rest(0);
        java.util.Random r = new java.util.Random(5);
        double start = 1000370;                 // when the song began
        long t = 1000500, last = 0;
        double worst = 0, back = 0;
        for (long next = t; t < 1060000; t += 16) {
            if (t >= next) {
                long d = 5 + r.nextInt(60), at = t + r.nextInt((int) d);
                c.answer((long) Math.floor((at - start) / 1000) * 1000, false, t, t + d);
                next = t + (t < 1003000 ? 300 : 1142);
            }
            long p = c.at(t);
            if (t > 1012000) worst = Math.max(worst, Math.abs(p - (t - start)));
            if (t > 1003000) back = Math.max(back, last - p);
            last = p;
        }
        near(0, worst, 120, "after ten seconds within 120 ms, from whole seconds");
        eq(0.0, back, "never runs backwards");
        c.answer(20000, false, t, t + 10);      // the device lost ten seconds and more
        near(20500, c.at(t + 10), 600, "follows a jump at once");
        c.rest(c.at(t + 10));
        long p = c.at(t + 20);
        eq(p, c.at(t + 9000), "stands still");
        c.run(5000, t);
        eq(5250L, c.at(t + 250), "runs by itself");
    }

    // ------------------------------------------------------------------ formats

    private static AudioFileInfo info(String format, int rate, int bits, boolean lossless) {
        AudioFileInfo i = new AudioFileInfo();
        i.format = format;
        i.sampleRate = rate;
        i.bits = bits;
        i.channels = 2;
        i.lossless = lossless;
        return i;
    }

    /** A made-up song: a file of made-up bytes, and a tone for the decoder. */
    private static final class Tune extends CastSong {
        AudioFileInfo info;
        String badge, ext;
        byte[] file = "this is the file itself".getBytes();
        final int rate;

        Tune(String title, long ms, AudioFileInfo i, String badge, String ext) {
            super(title, "歌手 & Co", "專輯", ms);
            info = i;
            rate = i == null ? 44100 : i.sampleRate;
            this.badge = badge;
            this.ext = ext;
        }

        @Override
        protected AudioFileInfo info() {
            return info;
        }

        @Override
        protected String badge() {
            return badge;
        }

        @Override
        protected String ext() {
            return ext;
        }

        @Override
        protected MediaServer.Content file() throws IOException {
            if (file == null) throw new IOException("/storage/secret/path.flac not found");
            return content(file);
        }

        @Override
        protected PcmSource.Opener decoded() {
            return new PcmSource.Opener() {
                @Override
                public PcmSource open() {
                    return new Tone(rate, 1000, durationMs * rate / 1000, 0);
                }
            };
        }

        @Override
        protected byte[] cover() {
            return new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, 3};
        }
    }

    private static MediaServer.Content content(final byte[] b) {
        return new MediaServer.Content() {
            @Override
            public long length() {
                return b.length;
            }

            @Override
            public void send(OutputStream out, long from, long count) throws IOException {
                out.write(b, (int) from, (int) count);
            }
        };
    }

    /** A tone of half full scale on the left, a ramp of 16-bit steps on the right; may end earlier than it says. */
    private static final class Tone implements PcmSource {
        final int rate, missing;
        final double hz;
        final long frames;
        long at;

        Tone(int rate, double hz, long frames, int missing) {
            this.rate = rate;
            this.hz = hz;
            this.frames = frames;
            this.missing = missing;
        }

        static double left(double hz, long n, int rate) {
            return 0.5 * Math.sin(2 * Math.PI * hz * n / rate);
        }

        static int right(long n) {
            return (int) (n * 7 % 65536) - 32768;
        }

        @Override
        public int rate() {
            return rate;
        }

        @Override
        public long frames() {
            return frames;
        }

        @Override
        public void seek(long f) {
            at = f;
        }

        @Override
        public int read(float[] lr, int off, int n) {
            n = (int) Math.min(Math.min(n, 777), frames - missing - at);
            if (n <= 0) return -1;
            for (int i = 0; i < n; i++, at++) {
                lr[(off + i) * 2] = (float) left(hz, at, rate);
                lr[(off + i) * 2 + 1] = right(at) / 32768f;
            }
            return n;
        }

        @Override
        public void close() {
        }
    }

    private static String plan(CastSong s, String sink) {
        StringBuilder b = new StringBuilder();
        for (CastPlan.Step t : CastPlan.steps(s, CastPlan.Sink.parse(sink)))
            b.append(b.length() > 0 ? " | " : "").append(t.how == CastPlan.Step.FILE ? "file " : t.how == CastPlan.Step.WAV ? "pcm " : "l16 ").append(t.mime)
                    .append(t.maxRate > 0 ? " " + t.maxRate : "").append(t.maxBits > 0 ? "/" + t.maxBits : "");
        return b.toString();
    }

    static void plans() throws Exception {
        String all = "http-get:*:audio/x-flac:*,http-get:*:audio/mpeg:DLNA.ORG_PN=MP3;DLNA.ORG_OP=01,http-get:*:audio/x-wav:*,http-get:*:image/jpeg:*,http-get:*:audio/mp4:*";
        Tune flac = new Tune("a", 1000, info("FLAC", 44100, 16, true), "FLAC", "flac"), alac = new Tune("a", 1000, info("ALAC", 96000, 24, true), "AAC", "m4a"),
                aac = new Tune("a", 1000, info("AAC", 44100, 0, false), "AAC", "m4a"), opus = new Tune("a", 1000, info("Opus", 48000, 0, false), "OPUS", "opus"),
                wavFloat = new Tune("a", 1000, info("WAV", 48000, 32, true), "WAV", "wav"), odd = new Tune("a", 1000, null, "APE", "ape");
        wavFloat.info.floatSamples = true;
        eq("file audio/x-flac | pcm audio/x-wav 48000/16", plan(flac, all), "as it is, under the device's own name for it");
        eq("pcm audio/x-wav/24 | pcm audio/x-wav 48000/16", plan(alac, all), "ALAC isn't what devices mean by audio/mp4");
        eq("file audio/mp4 | pcm audio/x-wav 48000/16", plan(aac, all), "AAC is");
        eq("pcm audio/x-wav/24 | pcm audio/x-wav 48000/16", plan(opus, all), "not supported");
        eq("pcm audio/x-wav/24 | pcm audio/x-wav 48000/16", plan(wavFloat, all), "floating point WAV");
        eq("file audio/flac | pcm audio/wav 48000/16", plan(flac, ""), "a device that doesn't say gets a try");
        eq("file audio/flac | pcm audio/wav 48000/16", plan(flac, "http-get:*:*:*"), "takes everything");
        eq("file audio/flac | pcm audio/wav 48000/16", plan(flac, ",,::,x,\u0000,http-get:*:video/mp4:*"), "nonsense");
        eq("pcm audio/wav/24 | pcm audio/wav 48000/16", plan(odd, ""), "unknown file");
        String tv = "http-get:*:audio/mpeg:*,http-get:*:audio/L16;rate=44100;channels=2:DLNA.ORG_PN=LPCM,http-get:*:audio/L16; rate=48000; channels=2:*,http-get:*:audio/L16;rate=48000;channels=1:*";
        eq("l16 audio/L16;rate=44100;channels=2 44100/16", plan(flac, tv), "only L16");
        eq("l16 audio/L16;rate=48000;channels=2 48000/16", plan(alac, tv), "the nearest rate");

        CastPlan.Ready r = CastPlan.ready(alac, CastPlan.steps(alac, CastPlan.Sink.parse(all)).get(0));
        eq("轉成 WAV（96 kHz / 24 bit）送出", r.text, "nothing lowered at first");
        check(r.converted, "converted");
        r = CastPlan.ready(alac, CastPlan.steps(alac, CastPlan.Sink.parse(all)).get(1));
        eq("轉成 WAV（48 kHz / 16 bit）送出", r.text, "lowered after that");
        r = CastPlan.ready(flac, CastPlan.steps(flac, CastPlan.Sink.parse(all)).get(0));
        check(!r.converted && r.features.contains("DLNA.ORG_OP=01;DLNA.ORG_CI=0"), "original");
        String m = CastPlan.meta(new Tune("<b>&\"", 61000, flac.info, "FLAC", "flac"), r, "http://10.0.0.1:5/x.flac", "http://10.0.0.1:5/c.jpg");
        Xml.Node x = Xml.parse(m);
        eq("<b>&\"", x.find("title").text(), "title survives");
        eq("http://10.0.0.1:5/x.flac", x.find("res").text(), "address");
        check(m.contains("duration=\"0:01:01.000\"") && m.contains("size=\"23\"") && m.contains("http-get:*:audio/x-flac:DLNA.ORG_OP=01"), "what it is");
        Tune hours = new Tune("a", 3 * 3600000L, info("ALAC", 192000, 24, true), "AAC", "m4a");
        r = CastPlan.ready(hours, CastPlan.steps(hours, CastPlan.Sink.parse(all)).get(0));
        check(r.content.length() < 0xFFFFFFFFL, "three hours still fit into a WAV file");
    }

    private static byte[] send(MediaServer.Content c, long from, long n) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        c.send(o, from, n);
        return o.toByteArray();
    }

    private static PcmContent pcm(final int rate, final int missing, int outRate, int bits, boolean wav, int sourceBits) {
        final long frames = rate / 2;
        return new PcmContent(new PcmSource.Opener() {
            @Override
            public PcmSource open() {
                return new Tone(rate, 1000, frames, missing);
            }
        }, outRate, bits, frames * outRate / rate, wav, sourceBits, rate != outRate);
    }

    static void pcm() throws Exception {
        PcmContent c = pcm(44100, 0, 44100, 16, true, 16);
        byte[] w = send(c, 0, c.length());
        eq(c.length(), (long) w.length, "as long as promised");
        AudioFileInfo i = AudioFileInfo.read(tw.colin.shengjing.meta.ByteSource.of(w));
        eq("WAV 44100 16 2 22050", i.format + " " + i.sampleRate + " " + i.bits + " " + i.channels + " " + i.totalFrames, "a proper WAV file");
        boolean same = true;
        for (int f = 0; f < 22050; f++) same &= (short) ((w[44 + f * 4 + 2] & 0xFF) | w[44 + f * 4 + 3] << 8) == Tone.right(f);
        check(same, "16 bit go through without losing a bit");
        java.util.Random r = new java.util.Random(1);
        for (PcmContent p : new PcmContent[]{c, pcm(96000, 0, 96000, 24, true, 24), pcm(96000, 0, 48000, 16, true, 24), pcm(88200, 300, 44100, 16, false, 24)}) {
            byte[] all = send(p, 0, p.length());
            boolean ok = all.length == p.length();
            for (int k = 0; k < 40; k++) {
                int a = k == 0 ? 43 : r.nextInt(all.length), n = 1 + r.nextInt(Math.min(30000, all.length - a));
                ok &= Arrays.equals(Arrays.copyOfRange(all, a, a + n), send(p, a, n));
            }
            check(ok, "any part is the same as in the whole");
        }
        byte[] be = send(pcm(44100, 0, 44100, 16, false, 16), 0, 400);
        eq((short) Tone.right(50), (short) (be[202] << 8 | be[203] & 0xFF), "L16 has the high byte first, and no header");
        PcmContent cut = pcm(44100, 5000, 44100, 16, true, 16);
        byte[] s = send(cut, 0, cut.length());
        check(s.length == cut.length() && s[s.length - 1] == 0 && s[s.length - 2] == 0, "a file that ends early is filled up with silence");
    }

    private static double level(float[] lr, int from, int n, double hz, int rate) {
        double a = 0, b = 0;
        for (int i = 0; i < n; i++) {
            a += lr[(from + i) * 2] * Math.sin(2 * Math.PI * hz * (from + i) / rate);
            b += lr[(from + i) * 2] * Math.cos(2 * Math.PI * hz * (from + i) / rate);
        }
        return 2 * Math.hypot(a, b) / n;
    }

    private static float[] resampled(int in, int out, double hz) throws IOException {
        Resampler s = new Resampler(new Tone(in, hz, in, 0), out);
        float[] lr = new float[out * 2];
        int n = 0;
        for (int k; n < out && (k = s.read(lr, n, out - n)) > 0; ) n += k;
        check(n == out, "one second stays one second");
        return lr;
    }

    static void resampling() throws Exception {
        for (int[] p : new int[][]{{96000, 48000}, {192000, 48000}, {176400, 44100}, {44100, 48000}, {96000, 44100}}) {
            String n = p[0] + " to " + p[1];
            near(0.5, level(resampled(p[0], p[1], 1000), 4800, p[1] / 2, 1000, p[1]), 0.0005, "1 kHz, " + n);
            near(0.5, level(resampled(p[0], p[1], 18000), 4800, p[1] / 2, 18000, p[1]), 0.005, "18 kHz, " + n);
            if (p[0] < p[1] * 2) continue;
            float[] x = resampled(p[0], p[1], p[1] * 0.6);         // would come back as a tone that isn't in the song
            double max = 0;
            for (int i = 4800; i < p[1] / 2; i++) max = Math.max(max, Math.abs(x[i * 2]));
            check(max < 0.5e-4, "nothing from above the limit, " + n + ": " + max);
        }
    }

    // ------------------------------------------------------------------ the server on the phone

    /** status line + headers, a blank line, and the body as latin-1. */
    private static String ask(String url, String request) throws Exception {
        URL u = new URL(url);
        Socket s = new Socket(u.getHost(), u.getPort());
        s.setSoTimeout(3000);
        s.getOutputStream().write(request.replace("$", u.getPath()).getBytes("ISO-8859-1"));
        String a;
        try {
            a = new String(FakeRenderer.all(s.getInputStream()), "ISO-8859-1");
        } catch (IOException e) {
            a = "cut off";
        }
        s.close();
        return a;
    }

    private static String range(String url, String r) throws Exception {
        String a = ask(url, "GET $ HTTP/1.1\r\nHost: x\r\nrange: " + r + "\r\n\r\n");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)Content-Range: bytes ([^\r]*)").matcher(a);
        return a.substring(9, 12) + " " + (m.find() ? m.group(1) + " " : "") + a.substring(a.indexOf("\r\n\r\n") + 4);
    }

    static void server() throws Exception {
        MediaServer m = new MediaServer(LanHttp.literal("127.0.0.1"));
        String u = m.add(content("0123456789".getBytes()), "audio/flac", "DLNA.ORG_OP=01", "flac", true), other = m.add(content("x".getBytes()), "image/jpeg", "", "jpg", false);
        check(u.matches("http://127\\.0\\.0\\.1:\\d+/[0-9a-f]{32}\\.flac"), "a path nobody can guess");
        check(!u.substring(u.lastIndexOf('/')).equals(other.substring(other.lastIndexOf('/'))), "each has its own");
        check(!m.asked(u), "not asked for yet");
        String h = ask(u, "HEAD $ HTTP/1.1\r\nHost: x\r\n\r\n");
        check(h.startsWith("HTTP/1.1 200 ") && h.contains("Content-Length: 10\r\n") && h.contains("Accept-Ranges: bytes") && h.contains("Content-Type: audio/flac")
                && h.contains("contentFeatures.dlna.org: DLNA.ORG_OP=01") && h.contains("transferMode.dlna.org: Streaming") && h.endsWith("\r\n\r\n"), "HEAD");
        check(!m.finished(u), "HEAD isn't fetching it");
        check(ask(u, "GET $ HTTP/1.0\r\n\r\n").endsWith("\r\n\r\n0123456789"), "GET");
        check(m.asked(u) && m.finished(u), "fetched");
        eq("206 2-4/10 234", range(u, "bytes=2-4"), "from to");
        eq("206 7-9/10 789", range(u, "bytes=7-"), "from");
        eq("206 7-9/10 789", range(u, "bytes=-3"), "the last ones");
        eq("206 0-9/10 0123456789", range(u, "bytes=-300"), "more than there is");
        eq("206 8-9/10 89", range(u, "bytes=8-99999999999"), "beyond the end");
        eq("416 */10 ", range(u, "bytes=10-"), "after the end");
        for (String bad : new String[]{"bytes=5-2", "bytes=-", "bytes=a-b", "bytes=0-1,4-5", "lines=1-2", "bytes=99999999999999999999-"})
            eq("200 0123456789", range(u, bad), "not understood, so all of it: " + bad);
        for (String p : new String[]{"/", "/../../etc/passwd", "/sdcard/Music/a.flac", "/%2e%2e/x", u.substring(u.lastIndexOf('/'), u.length() - 1), "//", "*"})
            check(ask(u, "GET " + p + " HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 404"), "nothing else: " + p);
        check(ask(u, "POST $ HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 405"), "no POST");
        check(ask(u, "hello\r\n\r\n").startsWith("HTTP/1.1 400"), "no HTTP");
        char[] big = new char[40000];
        Arrays.fill(big, 'x');
        check(!ask(u, "GET $ HTTP/1.1\r\nX: " + new String(big)).contains("0123"), "endless headers");
        m.only(other);
        check(ask(u, "GET $ HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 404"), "the last song is gone");
        check(ask(other, "GET $ HTTP/1.1\r\n\r\n").endsWith("x"), "the other one isn't");
        m.close();
        try {
            ask(other, "GET $ HTTP/1.1\r\n\r\n");
            check(false, "closed");
        } catch (IOException e) {
            check(true, "closed");
        }
    }

    // ------------------------------------------------------------------ playing

    /** A player on a pretend device, and what it told. */
    private static final class Party implements CastPlayer.Listener {
        final FakeRenderer d;
        final CastPlayer p;
        final List<String> heard = Collections.synchronizedList(new ArrayList<String>());
        final ExecutorService ex = Executors.newSingleThreadExecutor();

        Party(FakeRenderer d) throws Exception {
            this.d = d;
            CastPlayer.Timing t = new CastPlayer.Timing();
            t.poll = 200;
            t.quick = 50;
            t.paused = t.idle = 150;
            t.settle = 500;
            t.startIdle = 900;
            t.startBusy = 2000;
            t.lostAfter = 500;
            t.endSlack = 500;
            t.blindAfter = 700;
            t.connect = t.read = 800;
            p = new CastPlayer(d, d.renderer(), this, ex, t);
            p.connect();
        }

        int count(String s) {
            int n = 0;
            synchronized (heard) {
                for (String h : heard) if (h.startsWith(s)) n++;
            }
            return n;
        }

        boolean waitFor(final String s, int ms) throws Exception {
            return until("told: " + s + " (so far " + heard + ", device " + d.log + ")", ms, new Cond() {
                @Override
                public boolean ok() {
                    return count(s) > 0;
                }
            });
        }

        void state(final String s, int ms) throws Exception {
            until("device " + s + " (was " + d.state() + ", " + d.log + ")", ms, new Cond() {
                @Override
                public boolean ok() {
                    return d.state().equals(s);
                }
            });
        }

        void end() {
            p.close(true);
            ex.shutdown();
            d.die();
        }

        @Override
        public void onMoved() {
            heard.add("moved");
        }

        @Override
        public void onRemote(boolean playing) {
            heard.add("remote " + playing);
        }

        @Override
        public void onEnded() {
            heard.add("ended");
        }

        @Override
        public void onFailed(String why) {
            heard.add("failed " + why);
        }

        @Override
        public void onLost(long posMs, String why) {
            heard.add("lost " + posMs + " " + why);
        }

        @Override
        public void onVolume(int v) {
            heard.add("volume " + v);
        }

        @Override
        public void onNotice(String s) {
            heard.add("notice " + s);
        }
    }

    private static Tune flac(String title, long ms) {
        return new Tune(title, ms, info("FLAC", 44100, 16, true), "FLAC", "flac");
    }

    static void playing() throws Exception {
        final Party a = new Party(new FakeRenderer());
        eq(50, a.p.maxVolume(), "its highest volume");
        eq(20, a.p.volume(), "its volume, left as it was");
        a.p.open(flac("一", 60000), 0, false);
        Thread.sleep(300);
        eq(0, a.d.count("uri"), "a paused song isn't sent yet");
        a.p.play();
        a.waitFor("moved", 3000);
        eq("this is the file itself", new String(a.d.fetched), "the file as it is");
        eq("audio/flac", a.d.fetchedType, "its type");
        check(a.d.features.startsWith("DLNA.ORG_OP=01"), "DLNA line");
        eq("原始檔案，沒有轉換", a.p.sentAs(), "said so");
        check(Xml.parse(a.d.meta).find("title").text().equals("一"), "title on the device");
        Thread.sleep(2200);
        near(a.d.place(), a.p.position(), 450, "position");
        a.p.pause();
        a.state("PAUSED_PLAYBACK", 1000);
        long at = a.p.position();
        Thread.sleep(700);
        eq(at, a.p.position(), "stands still");
        near(a.d.place(), at, 600, "where the device stopped");
        a.p.play();
        a.state("PLAYING", 1000);
        eq(1, a.d.count("uri"), "goes on without loading again");
        a.p.setVolume(99);
        until("volume", 1000, new Cond() {
            @Override
            public boolean ok() {
                return a.d.volume == 50;
            }
        });
        a.d.volume = 7;
        a.waitFor("volume 7", 2000);
        eq(7, a.p.volume(), "turned at the device");
        // ten songs in a hurry
        for (int i = 0; i < 10; i++) a.p.open(flac("s" + i, 60000), 0, true);
        until("the last one plays", 3000, new Cond() {
            @Override
            public boolean ok() {
                return a.d.meta.contains("s9") && a.d.state().equals("PLAYING");
            }
        });
        check(a.d.count("uri") <= 3, "the ones in between were left out: " + a.d.count("uri"));
        eq(0, a.count("remote") + a.count("ended") + a.count("failed") + a.count("lost"), "nothing else was told: " + a.heard);
        a.p.close(true);
        a.state("STOPPED", 1500);
        a.end();
    }

    static void seeking() throws Exception {
        Party a = new Party(new FakeRenderer());
        a.p.open(flac("x", 300000), 83600, true);
        eq(83600L, a.p.position(), "on its way");
        a.waitFor("moved", 3000);
        near(83500, a.d.place(), 900, "started where the phone was");
        near(a.d.place(), a.p.position(), 1100, "and shows it");
        a.p.seekTo(10000);
        eq(10000L, a.p.position(), "at once");
        Thread.sleep(900);
        near(a.d.place(), a.p.position(), 1100, "backwards");
        check(a.d.place() < 12000, "really went there");
        for (int i = 0; i < 30; i++) a.p.seekTo(100000 + i * 1000);
        Thread.sleep(900);
        near(129500, a.d.place(), 1500, "dragging ends at the last place");
        check(a.d.count("seek") < 20, "without asking for each: " + a.d.count("seek"));
        a.p.pause();
        a.state("PAUSED_PLAYBACK", 1000);
        a.d.startsAfterSeek = true;
        a.p.seekTo(50000);
        Thread.sleep(300);
        a.state("PAUSED_PLAYBACK", 2000);
        eq(50000L, a.p.position(), "paused somewhere else");
        eq(0, a.count("remote"), "a device that starts after a seek is paused again");
        a.end();

        a = new Party(new FakeRenderer());
        a.d.canSeek = false;
        a.p.open(flac("x", 300000), 83600, true);
        a.waitFor("notice 這個裝置不能跳到指定的位置", 3000);
        Thread.sleep(1700);
        near(a.d.place(), a.p.position(), 1100, "shows where the song really is");
        a.end();
    }

    static void ending() throws Exception {
        Party a = new Party(new FakeRenderer());
        a.p.open(flac("a", 3000), 0, true);
        a.waitFor("ended", 6000);
        eq(1, a.count("ended"), "once");
        String before = a.d.uri;
        a.p.open(flac("b", 60000), 0, true);
        a.state("PLAYING", 3000);
        check(a.d.meta.contains(">b<"), "the next song");
        check(ask(a.d.uri, "HEAD $ HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 200"), "this one can be had");
        check(ask(before, "HEAD $ HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 404"), "the one before can't any more");
        eq(0, a.count("remote"), "the end is not someone stopping it");
        a.end();

        a = new Party(new FakeRenderer());           // the length isn't known anywhere
        a.d.lengthMs = 0;
        a.p.open(flac("a", 0), 0, true);
        a.waitFor("moved", 3000);
        Thread.sleep(300);
        a.d.userStop();
        a.waitFor("ended", 2000);
        a.end();
    }

    static void remoteControl() throws Exception {
        Party a = new Party(new FakeRenderer());
        a.p.open(flac("a", 60000), 20000, true);
        a.waitFor("moved", 3000);
        Thread.sleep(700);
        a.d.userPause();
        a.waitFor("remote false", 2000);
        check(!a.p.wantsPlaying(), "paused here too");
        a.d.userPlay();
        a.waitFor("remote true", 2000);
        check(a.p.wantsPlaying(), "plays here too");
        Thread.sleep(600);
        long at = a.d.place();
        a.d.userStop();
        Thread.sleep(800);
        eq(2, a.count("remote false"), "stopped there");
        eq(0, a.count("ended"), "which is not the end of the song");
        near(at, a.p.position(), 1200, "the place is kept");
        a.p.play();
        a.state("PLAYING", 2000);
        Thread.sleep(500);
        near(at, a.d.place(), 2500, "and goes on from it");
        a.d.userPlaysElsewhere();
        a.waitFor("lost", 3000);
        int stops = a.d.count("stop");
        a.p.close(true);
        Thread.sleep(200);
        eq("PLAYING", a.d.state(), "someone else's song is left alone");
        eq(stops, a.d.count("stop"), "no stop sent");
        a.end();
    }

    static void formats() throws Exception {
        Party a = new Party(new FakeRenderer());
        Tune alac = new Tune("alac", 3000, info("ALAC", 44100, 16, true), "AAC", "m4a");
        a.p.open(alac, 0, true);
        a.waitFor("moved", 3000);
        eq("audio/wav", a.d.fetchedType, "converted");
        eq(44 + 3L * 44100 * 4, (long) a.d.fetched.length, "all of it");
        check(a.p.converted() && a.p.sentAs().contains("44.1 kHz / 16 bit"), "said so: " + a.p.sentAs());
        a.waitFor("ended", 6000);
        a.end();

        a = new Party(new FakeRenderer());               // says it takes FLAC, but not this one
        a.d.refuses = "audio/flac";
        a.p.open(new Tune("hi", 60000, info("FLAC", 96000, 24, true), "FLAC", "flac"), 0, true);
        a.waitFor("moved", 4000);
        eq("轉成 WAV（48 kHz / 16 bit）送出", a.p.sentAs(), "next try after a no");
        a.p.open(new Tune("hi2", 60000, info("FLAC", 96000, 24, true), "FLAC", "flac"), 0, true);
        Thread.sleep(900);
        int flacs = a.d.count("uri audio/flac");
        check(flacs <= 2, "it isn't asked again for the next one: " + flacs);
        a.d.chokesOn = "audio/mpeg";
        a.p.open(new Tune("mp3", 60000, info("MP3", 44100, 0, false), "MP3", "mp3"), 5000, true);
        final Party b = a;
        until("takes it and then fails: converted", 5000, new Cond() {
            @Override
            public boolean ok() {
                return b.d.state().equals("PLAYING") && b.d.fetchedType.equals("audio/wav") && b.p.converted();
            }
        });
        eq(0, a.count("failed"), "the listener needn't know");
        a.d.refuses = "audio/flac audio/wav";
        a.p.open(flac("no", 60000), 0, true);
        a.waitFor("failed 裝置不支援這個檔案", 5000);
        Tune gone = flac("gone", 60000);
        gone.file = null;
        a.d.refuses = "";
        a.p.open(gone, 0, true);
        a.waitFor("failed 讀不到檔案", 5000);
        a.end();
    }

    static void difficultDevices() throws Exception {
        Party a = new Party(new FakeRenderer());
        a.d.knowsPosition = false;
        a.p.open(flac("a", 4000), 0, true);
        a.waitFor("moved", 4000);
        near(a.d.place(), a.p.position(), 500, "a device without a position: counted here");
        a.waitFor("ended", 6000);
        a.end();

        a = new Party(new FakeRenderer());
        a.d.canPause = false;
        a.p.open(flac("a", 60000), 30000, true);
        a.waitFor("moved", 3000);
        a.p.pause();
        a.state("STOPPED", 1500);
        a.p.play();
        a.state("PLAYING", 2000);
        Thread.sleep(400);
        near(31000, a.d.place(), 2500, "a device that can't pause goes on from there");
        a.end();

        a = new Party(new FakeRenderer());
        a.d.fetches = false;
        a.p.open(flac("a", 60000), 30000, true);
        a.waitFor("lost 30000 裝置連不到這支手機", 5000);
        a.end();
    }

    static void goingAway() throws Exception {
        final Party a = new Party(new FakeRenderer());
        a.p.open(flac("a", 60000), 20000, true);
        a.waitFor("moved", 3000);
        Thread.sleep(1500);
        long at = a.d.place();
        a.d.die();
        a.waitFor("lost", 6000);
        String l = "";
        synchronized (a.heard) {
            for (String h : a.heard) if (h.startsWith("lost")) l = h;
        }
        near(at, Long.parseLong(l.split(" ")[1]), 1500, "where it was last heard of");
        eq(0, a.count("ended") + a.count("failed") + a.count("remote"), "and nothing else: " + a.heard);
        a.end();

        FakeRenderer d = new FakeRenderer();
        Renderer r = d.renderer();
        d.die();
        try {
            new CastPlayer(d, r, a, a.ex).connect();
            check(false, "not there");
        } catch (IOException e) {
            check(true, "not there");
        }
    }
}
