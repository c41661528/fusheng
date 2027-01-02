package tw.colin.shengjing;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import tw.colin.shengjing.cast.Renderer;
import tw.colin.shengjing.cast.Typed;
import tw.colin.shengjing.ui.Sheet;
import tw.colin.shengjing.ui.Ui;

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
        sheet = new Sheet(host).title("播放到", "同一個 Wi-Fi 上的 DLNA 電視、喇叭和電腦", null);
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

    /** For a PC that no search reaches: on Tailscale, also away from home. */
    private static void ask(final MainActivity host, String text) {
        final EditText et = new EditText(host);
        et.setHint("100.101.102.103");
        et.setText(text);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setSingleLine(true);
        Dialogs.tint(et);
        FrameLayout f = new FrameLayout(host);
        f.setPadding(Ui.dp(host, 20), Ui.dp(host, 8), Ui.dp(host, 20), 0);
        f.addView(et);
        final AlertDialog d = Dialogs.tint(new AlertDialog.Builder(host)
                .setTitle("用位址加入電腦")
                .setMessage("電腦上的 Florics 要開著，手機和電腦的 Tailscale 都要連上。輸入電腦的 Tailscale 位址（在電腦版右上角的選單）或電腦名稱。\n\n不在家時，歌會用手機的行動數據傳，無損檔一首可能有幾十 MB。")
                .setView(f)
                .setPositiveButton("連線", null)
                .setNegativeButton("取消", null).show());
        d.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {        // stays open if it is wrong
            @Override
            public void onClick(View v) {
                Typed t = Typed.parse(et.getText().toString());
                if (t == null) {
                    et.setError("請輸入像 100.101.102.103 的位址，或電腦名稱");
                    return;
                }
                d.dismiss();
                connect(host, t.toString(), null);
            }
        });
    }

    /** saved: null for one just typed in. */
    private static void connect(final MainActivity host, final String address, final CastTyped.Saved saved) {
        Toast.makeText(host, "正在連線到「" + (saved == null ? address : saved.name) + "」…", Toast.LENGTH_SHORT).show();
        CastTyped.look(host, address, new CastTyped.Listener() {
            @Override
            public void onFound(Renderer r) {
                if (host.svc != null) host.svc.castTo(r);
            }

            @Override
            public void onProblem(String why) {
                if (host.isFinishing() || host.isDestroyed()) return;
                AlertDialog.Builder b = new AlertDialog.Builder(host).setTitle("連不上").setMessage(why).setPositiveButton("好", null);
                if (saved == null) b.setNegativeButton("修改位址", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ask(host, address);
                    }
                });
                else b.setNeutralButton("從清單移除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        CastTyped.forget(host, address);
                    }
                });
                Dialogs.tint(b.show());
            }
        });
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
                for (final CastTyped.Saved s : CastTyped.all(host)) {
                    boolean here = s.id.equals(on), known = false;
                    for (Renderer r : found) known |= r.id.equals(s.id);
                    if (known) continue;                            // found on this Wi-Fi: no need for the long way
                    listed |= here;
                    sheet.choice(R.drawable.ic_globe, s.name, here && svc.castJoining() ? "連線中…" : s.address, here, new Runnable() {
                        @Override
                        public void run() {
                            if (!s.id.equals(svc.castId())) connect(host, s.address, s);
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
                sheet.item(R.drawable.ic_plus, "用位址加入電腦…", new Runnable() {
                    @Override
                    public void run() {
                        ask(host, "");
                    }
                });
            }
        });
    }
}
