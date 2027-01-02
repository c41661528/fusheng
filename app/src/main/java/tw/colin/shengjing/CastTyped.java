package tw.colin.shengjing;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

import tw.colin.shengjing.cast.Renderer;
import tw.colin.shengjing.cast.Route;
import tw.colin.shengjing.cast.Typed;

/** The devices that were added by address, and the way to one of them. */
final class CastTyped {
    static final class Saved {
        final String address, id, name;

        Saved(String address, String id, String name) {
            this.address = address;
            this.id = id;
            this.name = name;
        }
    }

    /** On the main thread. */
    interface Listener {
        void onFound(Renderer r);

        void onProblem(String why);
    }

    private static final int MAX = 8;

    private CastTyped() {}

    static List<Saved> all(Context c) {
        List<Saved> l = new ArrayList<Saved>();
        for (String s : Settings.get(c).getString(Settings.CAST_TYPED, "").split("\n")) {
            String[] p = s.split("\t", 3);
            if (p.length == 3 && Typed.parse(p[0]) != null) l.add(new Saved(p[0], p[1], p[2]));
        }
        return l;
    }

    /** The newest first; the same device or address only once. name null: forgets that address. */
    private static void put(Context c, String address, String id, String name) {
        StringBuilder b = new StringBuilder();
        int n = 0;
        if (name != null) {
            b.append(address).append('\t').append(id.replaceAll("\\s", "")).append('\t').append(name);
            n++;
        }
        for (Saved s : all(c)) {
            if (s.address.equals(address) || name != null && s.id.equals(id) || n++ >= MAX) continue;
            b.append(b.length() > 0 ? "\n" : "").append(s.address).append('\t').append(s.id).append('\t').append(s.name);
        }
        SharedPreferences.Editor e = Settings.get(c).edit();
        e.putString(Settings.CAST_TYPED, b.toString()).apply();
    }

    static void forget(Context c, String address) {
        put(c, address, "", null);
    }

    /** Looks the device up in the background, and remembers it if it is there. */
    static void look(Context ctx, final String text, final Listener l) {
        final Context c = ctx.getApplicationContext();
        final Typed t = Typed.parse(text);
        if (t == null) {
            l.onProblem("這不是位址。請輸入像 100.101.102.103 的數字，或 Tailscale 裡的電腦名稱");
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread("cast-typed") {
            @Override
            public void run() {
                Renderer r = null;
                String why = "連不到「" + t + "」。請確認那台電腦開著 Florics，兩邊的 Tailscale 都連上了";
                try {
                    InetAddress a = null;
                    try {
                        a = t.resolve();
                    } catch (IOException e) {
                        why = "找不到「" + t + "」，或它不是家裡或 Tailscale 的位址";
                    }
                    if (a != null) {
                        Route way = CastLan.towards(c, a);
                        if (way == null) why = Typed.tailnet(a) ? "手機上的 Tailscale 沒有連上" : "手機沒有連上 Wi-Fi";
                        else r = t.load(way, a);
                    }
                } catch (IOException | RuntimeException ignored) {
                }
                final Renderer got = r;
                final String problem = why;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (got == null) l.onProblem(problem);
                        else {
                            put(c, t.toString(), got.id, got.name);
                            l.onFound(got);
                        }
                    }
                });
            }
        }.start();
    }
}
