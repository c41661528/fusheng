package tw.colin.shengjing;

import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

import tw.colin.shengjing.cast.Renderer;
import tw.colin.shengjing.ui.Sheet;

/** 播放到: this phone, and the DLNA devices on the Wi-Fi as they are found. Searches as long as it is open. */
final class CastSheet {
    private final MainActivity host;
    private final Sheet sheet;
    private final LinearLayout list;
    private final List<Renderer> found = new ArrayList<Renderer>();
    private CastFinder finder;
    private boolean done;
    private String problem;

    static void show(MainActivity host) {
        if (host.svc != null) new CastSheet(host);
    }

    private CastSheet(MainActivity host) {
        this.host = host;
        sheet = new Sheet(host).title("播放到", "同一個 Wi-Fi 上的 DLNA 電視和喇叭", null);
        sheet.onClose(new Runnable() {
            @Override
            public void run() {
                finder.stop();
            }
        });
        final PlayerService svc = host.svc;
        sheet.choice(R.drawable.ic_phone, "這支手機", null, svc.castId() == null, new Runnable() {
            @Override
            public void run() {
                if (svc.castId() != null) svc.castToPhone();
            }
        });
        list = sheet.part();
        search();
        sheet.show();
    }

    private void search() {
        done = false;
        problem = null;
        finder = new CastFinder(host, new CastFinder.Listener() {
            @Override
            public void onFound(Renderer r) {
                for (Renderer f : found) if (f.id.equals(r.id)) return;
                found.add(r);
                fill();
            }

            @Override
            public void onDone(String p) {
                done = true;
                problem = p;
                fill();
            }
        });
        fill();
    }

    private void fill() {
        final PlayerService svc = host.svc;
        sheet.fill(list, new Runnable() {
            @Override
            public void run() {
                String on = svc.castId();
                boolean listed = on == null;
                for (final Renderer r : found) {
                    boolean here = r.id.equals(on);
                    listed |= here;
                    sheet.choice(R.drawable.ic_cast, r.name, here && svc.castJoining() ? "連線中…" : r.model, here, new Runnable() {
                        @Override
                        public void run() {
                            svc.castTo(r);
                        }
                    });
                }
                // a device that is busy playing may take its time to answer a search
                if (!listed && svc.castName() != null) sheet.choice(R.drawable.ic_cast, svc.castName(), null, true, null);
                if (!done) sheet.note(found.isEmpty() ? "正在尋找裝置…" : "還在尋找其他裝置…");
                else {
                    if (problem != null) sheet.note(problem);
                    else if (found.isEmpty() && listed) sheet.note("沒有找到裝置。請確認電視或喇叭已開機、連到同一個 Wi-Fi，並開啟 DLNA（有些電視叫「媒體分享」或「多媒體播放」）。");
                    sheet.stay(R.drawable.ic_refresh, "重新尋找", new Runnable() {
                        @Override
                        public void run() {
                            found.clear();
                            search();
                        }
                    });
                }
            }
        });
    }
}
