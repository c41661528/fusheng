package tw.colin.shengjing;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.Executor;

import tw.colin.shengjing.audio.SongPcm;
import tw.colin.shengjing.cast.CastPlayer;
import tw.colin.shengjing.cast.CastSong;
import tw.colin.shengjing.cast.MediaServer;
import tw.colin.shengjing.cast.PcmSource;
import tw.colin.shengjing.cast.Renderer;
import tw.colin.shengjing.cast.Route;
import tw.colin.shengjing.cast.Typed;
import tw.colin.shengjing.meta.AudioFileInfo;

/** The connection to one device, with what Android needs around it: the phone stays awake, and losing the Wi-Fi is noticed. */
final class Caster {
    final Renderer device;
    final CastPlayer player;
    private final Context ctx;
    private final ConnectivityManager cm;
    private final PowerManager.WakeLock cpu;
    private final WifiManager.WifiLock wifi;
    private ConnectivityManager.NetworkCallback watch;

    /** Blocking; throws when the device doesn't answer. The listener is called on the main thread. */
    @SuppressWarnings("deprecation")        // since Android 14 the system uses what it has instead of FULL_HIGH_PERF
    Caster(Context c, Renderer r, CastPlayer.Listener l) throws IOException {
        ctx = c.getApplicationContext();
        device = r;
        Route lan = CastLan.towards(ctx, r.host());
        if (lan == null) throw new IOException("no way there");
        boolean far = Typed.tailnet(r.host());
        final Handler main = new Handler(Looper.getMainLooper());
        player = new CastPlayer(lan, r, l, new Executor() {
            @Override
            public void execute(Runnable x) {
                main.post(x);
            }
        }, far);
        player.connect();
        cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "florics:cast");
        cpu.setReferenceCounted(false);
        WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
        wifi = wm == null ? null : wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "florics:cast");
        if (wifi != null) wifi.setReferenceCounted(false);
        if (lan instanceof CastLan) watch((CastLan) lan);
    }

    private void watch(final CastLan lan) {
        watch = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onLost(Network n) {
                if (n.equals(lan.network)) player.networkLost(lan.tailnet ? "Tailscale 關掉了" : "Wi-Fi 中斷了");
            }

            @Override
            public void onLinkPropertiesChanged(Network n, LinkProperties lp) {
                // with another address, the device can't reach the song any more
                if (n.equals(lan.network) && !lan.still(lp)) player.networkLost(lan.tailnet ? "Tailscale 換了位址" : "Wi-Fi 換了位址");
            }
        };
        try {
            NetworkRequest.Builder b = new NetworkRequest.Builder();
            if (lan.tailnet) b.addTransportType(NetworkCapabilities.TRANSPORT_VPN).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
            else b.addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET);
            cm.registerNetworkCallback(b.build(), watch);
        } catch (RuntimeException e) {          // the device not answering any more is noticed anyway
            watch = null;
        }
    }

    /** Keeps the processor and the Wi-Fi going, or lets them sleep again. */
    @SuppressWarnings("WakelockTimeout")
    void awake(boolean on) {
        if (on) {
            cpu.acquire();
            if (wifi != null) wifi.acquire();
        } else {
            if (cpu.isHeld()) cpu.release();
            if (wifi != null && wifi.isHeld()) wifi.release();
        }
    }

    boolean isAwake() {
        return cpu.isHeld();
    }

    void close(boolean stop) {
        player.close(stop);
        awake(false);
        if (watch != null) {
            try {
                cm.unregisterNetworkCallback(watch);
            } catch (RuntimeException ignored) {
            }
            watch = null;
        }
    }

    void open(Song s, long posMs, boolean play) {
        player.open(new File(ctx, s), posMs, play);
    }

    /** A song of the library for the device. */
    private static final class File extends CastSong {
        private final Context c;
        private final Song s;
        private AudioFileInfo info;
        private boolean read;

        File(Context c, Song s) {
            super(s.title, s.artist, s.album, s.durationMs);
            this.c = c;
            this.s = s;
        }

        @Override
        protected AudioFileInfo info() {
            if (!read) info = PlayerService.readInfo(c, s);
            read = true;
            return info;
        }

        @Override
        protected String badge() {
            return s.formatBadge();
        }

        @Override
        protected String ext() {
            return s.fileName.substring(s.fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        }

        @Override
        protected MediaServer.Content file() throws IOException {
            return new FileContent(c, s.uri);
        }

        @Override
        protected PcmSource.Opener decoded() {
            final AudioFileInfo i = info();
            return new PcmSource.Opener() {
                @Override
                public PcmSource open() throws IOException {
                    return new SongPcm(c, s.uri, i == null ? 0 : i.sampleRate, i == null || !i.lossless ? 0 : i.totalFrames);
                }
            };
        }

        @Override
        protected byte[] cover() {
            try {
                Bitmap b = PlayerService.readCover(c, s);
                if (b == null) return null;
                int side = Math.max(b.getWidth(), b.getHeight());
                if (side > 640) b = Bitmap.createScaledBitmap(b, Math.max(1, b.getWidth() * 640 / side), Math.max(1, b.getHeight() * 640 / side), true);
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                return b.compress(Bitmap.CompressFormat.JPEG, 88, o) ? o.toByteArray() : null;
            } catch (RuntimeException | OutOfMemoryError e) {
                return null;
            }
        }
    }

    /** This one file, opened anew for every request. */
    private static final class FileContent implements MediaServer.Content {
        private final Context c;
        private final Uri uri;
        private final long length;

        FileContent(Context c, Uri uri) throws IOException {
            this.c = c;
            this.uri = uri;
            try (ParcelFileDescriptor p = open()) {
                length = p.getStatSize();
            }
        }

        private ParcelFileDescriptor open() throws IOException {
            try {
                ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(uri, "r");
                if (p != null) return p;
            } catch (RuntimeException e) {
                throw new IOException(e);
            }
            throw new IOException("no file");
        }

        @Override
        public long length() {
            return length;
        }

        @Override
        public void send(OutputStream out, long from, long count) throws IOException {
            try (ParcelFileDescriptor p = open(); FileInputStream in = new FileInputStream(p.getFileDescriptor())) {
                in.getChannel().position(from);
                byte[] b = new byte[64 * 1024];
                while (count > 0) {
                    int n = in.read(b, 0, (int) Math.min(b.length, count));
                    if (n < 0) throw new IOException("file got shorter");
                    out.write(b, 0, n);
                    count -= n;
                }
            }
        }
    }
}
