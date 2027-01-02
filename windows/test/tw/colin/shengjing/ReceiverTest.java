package tw.colin.shengjing;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import javax.xml.parsers.DocumentBuilderFactory;

import tw.colin.shengjing.cast.CastPlayer;
import tw.colin.shengjing.cast.CastSong;
import tw.colin.shengjing.cast.Fetch;
import tw.colin.shengjing.cast.MediaServer;
import tw.colin.shengjing.cast.PcmSource;
import tw.colin.shengjing.cast.Renderer;
import tw.colin.shengjing.cast.Receiver;
import tw.colin.shengjing.cast.Ssdp;
import tw.colin.shengjing.cast.Typed;
import tw.colin.shengjing.meta.AudioFileInfo;

/**
 * The phone's own sending code against the real player of the Windows version, on this computer only (-Dflorics.lan=127.0.0.1)
 * and without a sound (volume 0). Needs a playback device. args: an empty folder to work in.
 */
public final class ReceiverTest {
    private static int ok, bad;
    private static Player player;
    private static RemoteIn in;
    private static Lan lan;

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

    private static void near(double want, double got, double tol, String what) {
        check(Math.abs(want - got) <= tol, what + ": wanted " + want + " ± " + tol + ", got " + got);
    }

    private static boolean until(String what, int ms, Callable<Boolean> c) throws Exception {
        long end = System.nanoTime() + ms * 1000000L;
        boolean good = c.call();
        while (!good && System.nanoTime() < end) {
            Thread.sleep(10);
            good = c.call();
        }
        check(good, what);
        return good;
    }

    private static <T> T ui(Callable<T> c) throws Exception {
        FutureTask<T> t = new FutureTask<>(c);
        SwingUtilities.invokeLater(t);
        return t.get();
    }

    private static void run(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0], "投放");
        fetching(dir);
        Player.returnMs = 1500;
        Settings.get().put(Settings.DISCORD, false);
        Settings.get().put(Settings.MT_MODE, "off");
        Settings.get().put(Settings.VOLUME, 0f);
        lan = Lan.find();
        eq("127.0.0.1", lan.address().getHostAddress(), "stays on this computer");
        player = ui(Player::new);
        in = new RemoteIn(player);
        until("receiver is up: " + in.about(), 8000, () -> in.receiver() != null);
        try {
            Renderer r = found(6000);
            check(r != null, "found by searching");
            if (r != null) {
                eq(RemoteIn.name(), r.name, "its name");
                casting(dir, r);
            }
            if (r != null) byAddress(dir, r);
            papers();
            hostile(dir);
            telling();
            switchedOff();
        } finally {
            in.close();
            run(player::quit);
        }
        File[] left = AppDirs.sub("cast").listFiles();
        for (int i = 0; i < 100 && left.length > 0; i++) {
            Thread.sleep(50);
            left = AppDirs.sub("cast").listFiles();
        }
        eq(0, left.length, "no songs left behind");
        System.out.println("ReceiverTest: " + ok + " ok, " + bad + " failed");
        System.exit(bad == 0 ? 0 : 1);
    }

    private static Renderer found(int ms) throws Exception {
        List<Renderer> l = Collections.synchronizedList(new ArrayList<>());
        Ssdp s = new Ssdp();
        s.search(lan, Ssdp.everyone(), ms, r -> {
            if (r.id.equals("uuid:" + Settings.get().get(Settings.RECEIVE_ID, ""))) {
                l.add(r);
                s.stop();
            }
        });
        return l.isEmpty() ? null : l.get(0);
    }

    // ------------------------------------------------------------------ a phone

    private static final class FileSong extends CastSong {
        final File f;
        final String badge;
        final AudioFileInfo info;
        byte[] cover;

        FileSong(File f, String title, String badge, long ms, AudioFileInfo info) {
            super(title, "歌手 & 團", "專輯 <1>", ms);
            this.f = f;
            this.badge = badge;
            this.info = info;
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
            return f.getName().substring(f.getName().lastIndexOf('.') + 1);
        }

        @Override
        protected MediaServer.Content file() {
            return new MediaServer.Content() {
                @Override
                public long length() {
                    return f.length();
                }

                @Override
                public void send(OutputStream out, long from, long count) throws IOException {
                    byte[] b = Files.readAllBytes(f.toPath());
                    out.write(b, (int) from, (int) count);
                }
            };
        }

        /** As the phone would after decoding. */
        @Override
        protected PcmSource.Opener decoded() {
            return () -> tone(durationMs);
        }

        @Override
        protected byte[] cover() {
            return cover;
        }
    }

    private static PcmSource tone(long ms) {
        return new PcmSource() {
            long at;

            @Override
            public int rate() {
                return 44100;
            }

            @Override
            public long frames() {
                return ms * 441 / 10;
            }

            @Override
            public void seek(long frame) {
                at = frame;
            }

            @Override
            public int read(float[] lr, int off, int n) {
                n = (int) Math.min(n, frames() - at);
                if (n <= 0) return -1;
                for (int i = 0; i < n * 2; i++) lr[off * 2 + i] = (float) Math.sin((at + i / 2) * 0.1) * 0.3f;
                at += n;
                return n;
            }

            @Override
            public void close() {
            }
        };
    }

    private static final class Phone implements CastPlayer.Listener {
        final List<String> log = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void onMoved() {
        }

        @Override
        public void onRemote(boolean playing) {
            log.add(playing ? "remote play" : "remote pause");
        }

        @Override
        public void onEnded() {
            log.add("ended");
        }

        @Override
        public void onFailed(String why) {
            log.add("failed");
        }

        @Override
        public void onLost(long posMs, String why) {
            log.add("lost " + why);
        }

        @Override
        public void onVolume(int v) {
            log.add("volume " + v);
        }

        @Override
        public void onNotice(String text) {
            log.add("notice " + text);
        }
    }

    private static FileSong song(File dir, String name, String badge, String how) throws Exception {
        File f = new File(dir, name);
        WindowsTest.make(f, 44100, how.split(" "));
        AudioFileInfo i;
        try (RandomAccessFile x = new RandomAccessFile(f, "r")) {
            i = AudioFileInfo.read(tw.colin.shengjing.meta.ByteSource.of(x));
        }
        return new FileSong(f, "投放 " + name, badge, 6000, i);
    }

    private static boolean playing() {
        return player.guest() != null && !player.guest().stopped && player.wantsPlaying() && player.sounding();
    }

    private static String title() {
        Song s = player.current();
        return s == null ? "" : s.title;
    }

    private static void casting(File dir, Renderer r) throws Exception {
        FileSong flac = song(dir, "a.flac", "FLAC", "-c:a flac -sample_fmt s16"), mp3 = song(dir, "b.mp3", "MP3", "-c:a libmp3lame -b:a 192k"),
                m4a = song(dir, "c.m4a", "AAC", "-c:a aac -b:a 192k"), ogg = song(dir, "d.ogg", "OGG", "-c:a libvorbis -q:a 6"),
                opus = song(dir, "e.opus", "OPUS", "-c:a libopus -b:a 128k");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB), "jpg", o);
        flac.cover = o.toByteArray();

        // the PC's own song, standing at 2 s
        Song own = Song.of(flac.f);
        own.fill(Ffmpeg.probe(own.path));
        own.title = "自己的歌";
        Song other = Song.of(mp3.f);
        other.fill(Ffmpeg.probe(other.path));
        run(() -> {
            player.playList(List.of(own, other), 0);
            player.seekTo(2000);
        });
        until("the PC's own song plays", 5000, () -> player.sounding());

        Phone phone = new Phone();
        CastPlayer c = new CastPlayer(lan, r, phone, SwingUtilities::invokeLater);
        c.connect();
        eq(100, c.maxVolume(), "volume range");
        eq(0, c.volume(), "volume");

        c.open(flac, 0, true);
        until("the song starts here", 10000, () -> ui(ReceiverTest::playing));
        eq("投放 a.flac", ui(ReceiverTest::title), "title");
        eq("歌手 & 團", player.current().artist, "artist");
        eq("專輯 <1>", player.current().album, "album");
        check(!c.converted() && c.sentAs() != null, "sent as it is: " + c.sentAs());
        until("cover", 5000, () -> ui(() -> player.cover() != null && player.cover().getWidth() == 320));
        near(6000, player.duration(), 30, "length");
        until("the phone sees it running", 5000, c::running);
        Thread.sleep(1200);
        near(ui(player::position), c.position(), 150, "phone and PC agree on the position");
        check(Settings.get().get(Settings.LAST_SONG, -1L) == own.id, "the PC still remembers its own song");

        c.pause();
        until("pause", 4000, () -> !player.wantsPlaying());
        long at = ui(player::position);
        Thread.sleep(600);
        near(at, ui(player::position), 30, "stands still");
        c.setVolume(7);
        until("volume", 4000, () -> Math.round(player.volume() * 100) == 7);
        c.setVolume(0);
        until("and back", 4000, () -> player.volume() == 0);
        c.seekTo(1000);
        until("seek while paused", 4000, () -> Math.abs(ui(player::position) - 1000) < 60);
        check(!player.wantsPlaying(), "still paused after that");
        c.play();
        until("goes on", 4000, () -> ui(ReceiverTest::playing));

        run(() -> player.next(true));
        run(player::prev);
        eq("投放 a.flac", ui(ReceiverTest::title), "next and previous here don't change a song that was sent");
        until("the phone knows", 5000, c::running);
        run(player::pause);
        until("paused on the PC: the phone notices", 5000, () -> phone.log.contains("remote pause"));
        run(player::play);
        until("played on the PC: the phone notices", 6000, () -> phone.log.contains("remote play"));
        until("end of the song", 12000, () -> phone.log.contains("ended"));
        check(phone.log.stream().noneMatch(x -> x.startsWith("failed") || x.startsWith("lost")), "no trouble so far: " + phone.log);

        for (FileSong s : new FileSong[]{mp3, m4a, ogg, opus}) {
            phone.log.clear();
            c.open(s, 3000, true);
            until(s.title + " starts", 12000, () -> ui(ReceiverTest::title).equals(s.title) && ui(ReceiverTest::playing));
            until(s.title + " jumps to where the phone was", 5000, () -> ui(player::position) >= 2900);
            check(!c.converted(), s.title + " isn't converted");
            until(s.title + " ends", 9000, () -> phone.log.contains("ended"));
        }

        // something Android plays, and the list of formats doesn't have
        phone.log.clear();
        AudioFileInfo hi = new AudioFileInfo();
        hi.format = "APE";
        hi.lossless = true;
        hi.bits = 24;
        hi.sampleRate = 44100;
        hi.channels = 2;
        FileSong ape = new FileSong(new File(dir, "x.ape"), "轉換", "APE", 4000, hi);
        c.open(ape, 0, true);
        until("a converted song starts", 10000, () -> ui(ReceiverTest::title).equals("轉換") && ui(ReceiverTest::playing));
        check(c.converted(), "converted");
        eq(24, player.current().bits, "with all its bits");
        until("and ends", 9000, () -> phone.log.contains("ended"));

        // a file that isn't what it says
        phone.log.clear();
        File junk = new File(dir, "junk.mp3");
        Files.write(junk.toPath(), new byte[50000]);
        c.open(new FileSong(junk, "壞檔", "MP3", 4000, null), 0, true);
        until("a broken file: the next way of sending it is tried", 20000, () -> c.converted() && ui(ReceiverTest::title).equals("壞檔") && ui(ReceiverTest::playing));

        // someone at the PC picks a song of their own
        until("the phone knows that, too", 5000, c::running);
        phone.log.clear();
        run(() -> player.playAt(1));
        until("the phone gives way to a song chosen on the PC", 6000, () -> phone.log.contains("remote pause"));
        check(player.guest() == null && player.current() == other, "the PC plays its own song");
        Thread.sleep(1500);
        eq("[remote pause]", phone.log.toString(), "and the phone leaves it alone");
        c.open(flac, 2000, true);
        until("the phone sends something longer", 10000, () -> ui(ReceiverTest::title).equals("投放 a.flac") && ui(ReceiverTest::playing) && player.position() >= 2000 && c.running());
        phone.log.clear();
        run(() -> player.playAt(1));
        long then = c.position();
        until("gives way again", 6000, () -> phone.log.contains("remote pause"));
        c.play();
        until("play on the phone brings it back", 10000, () -> ui(ReceiverTest::title).equals("投放 a.flac") && ui(ReceiverTest::playing));
        near(then, player.position(), 900, "from where it was");
        run(() -> {
            player.playAt(0);
            player.seekTo(2000);
            player.pause();
        });
        until("its own, paused at 2 s", 4000, () -> Math.abs(ui(player::position) - 2000) < 400);

        // and the phone comes back, then goes back to playing by itself
        c.open(flac, 0, true);
        until("the phone takes over again", 10000, () -> ui(ReceiverTest::playing));
        c.close(true);
        until("leaving stops it", 4000, () -> !player.wantsPlaying());
        until("the PC's own song is back", 5000, () -> player.guest() == null && player.current() == own);
        near(2000, ui(player::position), 500, "where it was");
        Thread.sleep(500);
        check(!player.wantsPlaying() && !player.sounding(), "and silent");
        eq(0, phone.log.stream().filter(x -> x.startsWith("lost")).count() > 0 ? 1 : 0, "never lost: " + phone.log);
    }

    /** As over Tailscale: nothing to search, only an address; 127.0.0.2 stands for it here. */
    private static void byAddress(File dir, Renderer r) throws Exception {
        until("the second network", 6000, () -> in.tailnetReceiver() != null);
        check(in.tailnetReceiver().location().equals("http://127.0.0.2:" + Receiver.PORT + "/device.xml"), "always the same port: " + in.tailnetReceiver().location());
        check(in.about().endsWith("Tailscale 位址：127.0.0.2"), "the menu says what to type: " + in.about());
        Typed t = Typed.parse("127.0.0.2");
        Lan way = new Lan(t.resolve());
        Renderer far = t.load(way, t.resolve());
        eq(r.id, far.id, "the same device, whichever way");
        FileSong a = song(dir, "a2.flac", "FLAC", "-c:a flac -sample_fmt s16"), b = song(dir, "b2.mp3", "MP3", "-c:a libmp3lame -b:a 192k");
        Phone one = new Phone(), two = new Phone();
        CastPlayer c1 = new CastPlayer(lan, r, one, SwingUtilities::invokeLater), c2 = new CastPlayer(way, far, two, SwingUtilities::invokeLater, true);
        c1.connect();
        c2.connect();
        c1.open(a, 0, true);
        until("one phone at home", 10000, () -> ui(ReceiverTest::title).equals(a.title) && ui(ReceiverTest::playing) && c1.running());
        c2.open(b, 0, true);
        until("another one by address takes over", 10000, () -> ui(ReceiverTest::title).equals(b.title) && ui(ReceiverTest::playing) && c2.running());
        until("the first one sees a pause", 6000, () -> one.log.contains("remote pause"));
        Thread.sleep(1200);
        eq("[remote pause]", one.log.toString(), "and nothing else");
        near(ui(player::position), c2.position(), 150, "the position by address");
        c1.close(true);
        Thread.sleep(700);
        check(ui(ReceiverTest::playing), "the first one leaving doesn't stop the second one's song");
        until("the song by address ends", 9000, () -> two.log.contains("ended"));

        // the connection is gone in the middle of a song
        two.log.clear();
        c2.open(a, 0, true);
        until("once more", 10000, () -> ui(ReceiverTest::playing) && c2.running());
        in.enable(false);
        Thread.sleep(8000);
        check(two.log.isEmpty(), "a few seconds without an answer are not the end: " + two.log);
        until("but at some time they are", 50000, () -> two.log.toString().contains("lost"));
        in.enable(true);
        until("back", 6000, () -> in.receiver() != null && in.tailnetReceiver() != null);
    }

    // ------------------------------------------------------------------ strangers

    private static String base() throws Exception {
        String l = in.receiver().location();
        return l.substring(7, l.indexOf('/', 7));
    }

    private static String ask(String request) throws Exception {
        String host = base();
        try (Socket s = new Socket("127.0.0.1", Integer.parseInt(host.substring(host.indexOf(':') + 1)))) {
            s.setSoTimeout(12000);
            s.getOutputStream().write(request.replace("%HOST%", host).getBytes(StandardCharsets.UTF_8));
            s.getOutputStream().flush();
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "cut off";
        }
    }

    private static String soap(String service, String action, String args, String more) throws Exception {
        String t = "urn:schemas-upnp-org:service:" + (service.equals("avt") ? "AVTransport" : service.equals("rc") ? "RenderingControl" : "ConnectionManager") + ":1";
        String b = "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:" + action + " xmlns:u=\"" + t + "\">" + args + "</u:" + action + "></s:Body></s:Envelope>";
        return ask("POST /" + service + " HTTP/1.1\r\nHost: %HOST%\r\nSOAPACTION: \"" + t + "#" + action + "\"\r\n" + more + "Content-Length: " + b.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + b);
    }

    private static String uri(String u) throws Exception {
        return soap("avt", "SetAVTransportURI", "<InstanceID>0</InstanceID><CurrentURI>" + u + "</CurrentURI><CurrentURIMetaData></CurrentURIMetaData>", "");
    }

    /** What other DLNA apps read before they use a device. */
    private static void papers() throws Exception {
        for (String p : new String[]{"device", "avt", "rc", "cm"}) {
            String x = ask("GET /" + p + ".xml HTTP/1.1\r\nHost: %HOST%\r\n\r\n");
            check(x.startsWith("HTTP/1.1 200"), p + ".xml");
            org.w3c.dom.Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new java.io.ByteArrayInputStream(x.substring(x.indexOf("\r\n\r\n") + 4).getBytes(StandardCharsets.UTF_8)));
            org.w3c.dom.NodeList used = d.getElementsByTagName("relatedStateVariable"), vars = d.getElementsByTagName("stateVariable");
            List<String> names = new ArrayList<>();
            for (int i = 0; i < vars.getLength(); i++) names.add(((org.w3c.dom.Element) vars.item(i)).getElementsByTagName("name").item(0).getTextContent());
            for (int i = 0; i < used.getLength(); i++) check(names.contains(used.item(i).getTextContent()), p + " explains " + used.item(i).getTextContent());
        }
        check(soap("cm", "GetProtocolInfo", "", "").contains("http-get:*:audio/flac:*"), "formats");
        check(soap("avt", "GetTransportInfo", "<InstanceID>1</InstanceID>", "").contains("<errorCode>718<"), "only one instance");
        check(soap("avt", "Record", "<InstanceID>0</InstanceID>", "").contains("<errorCode>401<"), "unknown action");
        check(soap("avt", "Play", "", "").contains("<errorCode>402<"), "missing argument");
        soap("rc", "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>5</DesiredVolume>", "");
        soap("rc", "SetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>1</DesiredMute>", "");
        check(soap("rc", "GetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel>", "").contains("<CurrentMute>1<") && player.volume() == 0, "mute");
        soap("rc", "SetMute", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>0</DesiredMute>", "");
        eq(5, Math.round(player.volume() * 100), "and back to the volume before");
        check(soap("rc", "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>101</DesiredVolume>", "").contains("<errorCode>601<"), "too loud");
        soap("rc", "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>0</DesiredVolume>", "");
    }

    private static void hostile(File dir) throws Exception {
        for (String u : new String[]{"file:///C:/Windows/win.ini", "C:\\Windows\\win.ini", "\\\\server\\share\\a.mp3", "https://192.168.1.2/a.mp3", "http://example.com/a.mp3", "http://8.8.8.8/a.mp3",
                "http://localhost/a.mp3", "http://user:x@127.0.0.1/a.mp3", "ftp://127.0.0.1/a.mp3", "http://127.0.0.1/a b.mp3", "http://[::1]/a.mp3", "http://2130706433/a.mp3", "concat:a|b"})
            check(uri(u).contains("<errorCode>716<"), "won't fetch " + u);
        check(soap("avt", "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>", "Origin: http://example.com\r\n").startsWith("HTTP/1.1 400"), "not from a web page");
        check(ask("GET /device.xml HTTP/1.1\r\nHost: evil.example:80\r\n\r\n").startsWith("HTTP/1.1 400"), "not under another name");
        check(ask("GET /../settings.json HTTP/1.1\r\nHost: %HOST%\r\n\r\n").startsWith("HTTP/1.1 404"), "no files");
        check(ask("POST /avt HTTP/1.1\r\nHost: %HOST%\r\nSOAPACTION: x\r\nContent-Length: 999999\r\n\r\n").startsWith("HTTP/1.1 400"), "too long");
        String dtd = "<!DOCTYPE x [<!ENTITY a SYSTEM \"file:///C:/Windows/win.ini\">]><x>&a;</x>";
        check(ask("POST /avt HTTP/1.1\r\nHost: %HOST%\r\nSOAPACTION: \"urn:schemas-upnp-org:service:AVTransport:1#Play\"\r\nContent-Length: " + dtd.length() + "\r\n\r\n" + dtd).contains("<errorCode>402<"), "no document types");
        check(ask("nonsense\r\n\r\n").startsWith("HTTP/1.1 400"), "nonsense");

        // playlists that lead elsewhere: FFmpeg must not follow them
        File real = new File(dir, "a.flac");
        int[] visits = {0};
        ServerSocket trap = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    trap.accept().close();
                    visits[0]++;
                }
            } catch (IOException ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        String path = real.getPath().replace('\\', '/'), there = "http://127.0.0.1:" + trap.getLocalPort() + "/x.ts";
        for (String list : new String[]{"ffconcat version 1.0\nfile '" + path + "'\n", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nfile:" + path + "\n#EXT-X-ENDLIST\n",
                "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n" + there + "\n#EXT-X-ENDLIST\n", "v=0\no=- 0 0 IN IP4 127.0.0.1\ns=x\nc=IN IP4 127.0.0.1\nt=0 0\nm=audio 5004 RTP/AVP 0\n"}) {
            URL u = serve(list.getBytes(StandardCharsets.UTF_8), 0);
            check(uri(u.toString()).startsWith("HTTP/1.1 200"), "takes an address nearby");
            soap("avt", "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>", "");
            until("refuses " + list.substring(0, 12).trim(), 15000, () -> soap("avt", "GetTransportInfo", "<InstanceID>0</InstanceID>", "").contains("ERROR_OCCURRED"));
            check(player.guest() == null || player.guest().failed, "nothing was played");
        }
        eq(0, visits[0], "and goes nowhere else");
        trap.close();
        check(Guest.decode("not a picture".getBytes()) == null, "a cover that isn't one");
        byte[] bomb = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 'I', 'H', 'D', 'R', 0, 1, 0, 0, 0, 1, 0, 0, 8, 2, 0, 0, 0, 0, 0, 0, 0};
        check(Guest.decode(bomb) == null, "a cover of 65536 × 65536");
        uri("");
    }

    private static void telling() throws Exception {
        ServerSocket s = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        StringBuffer got = new StringBuffer();
        Thread t = new Thread(() -> {
            try {
                while (true) try (Socket c = s.accept()) {
                    byte[] b = new byte[20000];
                    int n = c.getInputStream().read(b);
                    if (n > 0) got.append(new String(b, 0, n, StandardCharsets.UTF_8));
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes());
                }
            } catch (IOException ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        String a = ask("SUBSCRIBE /rc HTTP/1.1\r\nHost: %HOST%\r\nCALLBACK: <http://127.0.0.1:" + s.getLocalPort() + "/cb>\r\nNT: upnp:event\r\nTIMEOUT: Second-300\r\n\r\n");
        check(a.contains("SID: uuid:") && a.contains("Second-300"), "subscribed");
        until("told at once", 3000, () -> got.indexOf("SEQ: 0") >= 0 && got.indexOf("LastChange") >= 0);
        run(() -> player.setVolume(0.03f));
        until("and about a change", 3000, () -> got.indexOf("SEQ: 1") >= 0 && got.indexOf("val=&quot;3&quot;") >= 0);
        run(() -> player.setVolume(0));
        check(ask("SUBSCRIBE /rc HTTP/1.1\r\nHost: %HOST%\r\nCALLBACK: <http://192.168.77.77/cb>\r\nNT: upnp:event\r\n\r\n").startsWith("HTTP/1.1 412"), "not on behalf of others");
        String sid = a.substring(a.indexOf("SID: ") + 5, a.indexOf("\r\n", a.indexOf("SID: ")));
        check(ask("UNSUBSCRIBE /rc HTTP/1.1\r\nHost: %HOST%\r\nSID: " + sid + "\r\n\r\n").startsWith("HTTP/1.1 200"), "unsubscribed");
        s.close();
    }

    private static void switchedOff() throws Exception {
        int port = new URL(in.receiver().location()).getPort();
        in.enable(false);
        until("off", 3000, () -> in.receiver() == null);
        Thread.sleep(200);
        try (Socket s = new Socket("127.0.0.1", port)) {
            check(false, "the door is closed");
        } catch (IOException e) {
            check(true, "the door is closed");
        }
        check(found(2500) == null, "and it isn't found any more");
        in.enable(true);
        until("on again", 3000, () -> in.receiver() != null);
        check(found(6000) != null, "and found again");
    }

    // ------------------------------------------------------------------ bringing a song here

    /** cutAt > 0: hangs up after so many bytes of each answer. */
    private static URL serve(byte[] b, int cutAt, String... raw) throws Exception {
        ServerSocket s = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            try {
                while (true) try (Socket c = s.accept()) {
                    byte[] q = new byte[4096];
                    String r = new String(q, 0, Math.max(0, c.getInputStream().read(q)), StandardCharsets.UTF_8);
                    OutputStream o = c.getOutputStream();
                    if (raw.length > 0) {
                        o.write(raw[0].getBytes(StandardCharsets.UTF_8));
                        c.shutdownOutput();
                        continue;
                    }
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("Range: bytes=(\\d+)-").matcher(r);
                    int from = m.find() ? Integer.parseInt(m.group(1)) : 0;
                    o.write(("HTTP/1.1 " + (from > 0 ? "206 Partial Content\r\nContent-Range: bytes " + from + "-" + (b.length - 1) + "/" + b.length : "200 OK") + "\r\nContent-Length: " + (b.length - from) + "\r\n\r\n").getBytes());
                    o.write(b, from, cutAt > 0 ? Math.min(cutAt, b.length - from) : b.length - from);
                    o.flush();
                    c.shutdownOutput();
                } catch (IOException e) {
                    if (s.isClosed()) return;
                }
            } catch (RuntimeException ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        return new URL("http://127.0.0.1:" + s.getLocalPort() + "/song");
    }

    private static byte[] fetch(File dir, URL u, long max) throws Exception {
        File f = new File(dir, "fetch.tmp");
        Fetch x = new Fetch(new Lan(InetAddress.getByName("127.0.0.1")), u, f, max);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            x.send(o, 0, x.length());
            return o.toByteArray();
        } catch (IOException e) {
            return null;
        } finally {
            x.close();
            for (int i = 0; i < 100 && f.exists(); i++) Thread.sleep(20);
            check(!f.exists(), "the file is gone afterwards");
        }
    }

    private static void fetching(File dir) throws Exception {
        dir.mkdirs();
        byte[] b = new byte[700000];
        new java.util.Random(5).nextBytes(b);
        check(java.util.Arrays.equals(b, fetch(dir, serve(b, 0), 1 << 20)), "a song comes over as it is");
        check(java.util.Arrays.equals(b, fetch(dir, serve(b, 200000), 1 << 20)), "also over a connection that keeps breaking");
        check(fetch(dir, serve(b, 0), 600000) == null, "not if it is too big");
        check(fetch(dir, serve(b, 0, "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:9/\r\n\r\n"), 1 << 20) == null, "no redirects");
        check(fetch(dir, serve(b, 0, "HTTP/1.1 404 Not Found\r\nContent-Length: 3\r\n\r\nabc"), 1 << 20) == null, "not there");
        byte[] c = fetch(dir, serve(b, 0, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n2;x\r\nde\r\n0\r\n\r\n"), 1 << 20);
        eq("abcde", c == null ? "nothing" : new String(c), "in pieces");
        check(fetch(dir, serve(b, 0, "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nFFFFFFFFFF\r\nabc"), 1 << 20) == null, "broken pieces");
    }
}
