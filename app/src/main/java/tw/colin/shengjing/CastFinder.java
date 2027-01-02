package tw.colin.shengjing;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.net.InetSocketAddress;

import tw.colin.shengjing.cast.Renderer;
import tw.colin.shengjing.cast.Route;
import tw.colin.shengjing.cast.Ssdp;

/** One search for devices, for as long as the list is open. */
final class CastFinder {
    /** On the main thread, and not after stop(). */
    interface Listener {
        void onFound(Renderer r);

        /** problem: null if the search itself went well, whatever it found. */
        void onDone(String problem);
    }

    /** For the tests: asks here instead of everyone. */
    static InetSocketAddress fixed;
    private static final int SEARCH_MS = 6000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Ssdp ssdp = new Ssdp();
    private boolean stopped;

    CastFinder(Context c, final Listener l) {
        final Context app = c.getApplicationContext();
        new Thread("cast-search") {
            @Override
            public void run() {
                String problem = null;
                WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
                WifiManager.MulticastLock lock = wm == null ? null : wm.createMulticastLock("florics:cast-search");
                try {
                    Route lan = CastLan.find(app);
                    if (lan == null) problem = "手機沒有連上 Wi-Fi";
                    else {
                        if (lock != null) lock.acquire();
                        ssdp.search(lan, fixed != null ? fixed : Ssdp.everyone(), SEARCH_MS, new Ssdp.Found() {
                            @Override
                            public void onFound(final Renderer r) {
                                post(new Runnable() {
                                    @Override
                                    public void run() {
                                        l.onFound(r);
                                    }
                                });
                            }
                        });
                    }
                } catch (IOException | RuntimeException e) {
                    problem = "搜尋不了這個 Wi-Fi";
                } finally {
                    if (lock != null && lock.isHeld()) lock.release();
                }
                final String p = problem;
                post(new Runnable() {
                    @Override
                    public void run() {
                        l.onDone(p);
                    }
                });
            }
        }.start();
    }

    private void post(final Runnable r) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!stopped) r.run();
            }
        });
    }

    void stop() {
        stopped = true;
        ssdp.stop();
    }
}
