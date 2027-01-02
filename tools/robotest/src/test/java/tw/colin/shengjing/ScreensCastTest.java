package tw.colin.shengjing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Dialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import tw.colin.shengjing.cast.FakeRenderer;

/** The cast button, the list of devices, and what the pages look like while a device plays. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w390dp-h858dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ScreensCastTest {
    private FakeRenderer tv;
    private DatagramSocket nobody;

    @Before
    public void device() throws Exception {
        tv = new FakeRenderer();
        nobody = new DatagramSocket(0, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
        CastLan.fixed = tv;
    }

    @After
    public void off() {
        tv.die();
        nobody.close();
        CastLan.fixed = null;
        CastFinder.fixed = null;
    }

    private static TextView text(View v, String s) {
        if (v instanceof TextView && v.getVisibility() == View.VISIBLE && ((TextView) v).getText().toString().startsWith(s)) return (TextView) v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            TextView t = text(((ViewGroup) v).getChildAt(i), s);
            if (t != null) return t;
        }
        return null;
    }

    private static TextView inList(String s) {
        Dialog d = ShadowDialog.getLatestDialog();
        return d == null || !d.isShowing() ? null : text(d.getWindow().getDecorView(), s);
    }

    private static TextView waitFor(String s) throws Exception {
        for (int i = 0; i < 1200; i++) {
            Rig.idle();
            TextView t = inList(s);
            if (t != null) return t;
            Thread.sleep(10);
        }
        throw new AssertionError("never shown: " + s);
    }

    private static void tap(View v) {
        while (v != null && !v.performClick()) v = v.getParent() instanceof View ? (View) v.getParent() : null;
        Rig.idle();
    }

    private static void typeIn(Rig r, View button, String s) throws Exception {
        button.performClick();
        tap(inList("用位址加入電腦"));
        Rig.idle();
        android.app.AlertDialog d = (android.app.AlertDialog) ShadowDialog.getLatestDialog();
        View ok = d.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        field(d.getWindow().getDecorView()).setText("not an address");
        ok.performClick();
        assertTrue("stays open", d.isShowing());
        field(d.getWindow().getDecorView()).setText(s);
        if (s.startsWith("8")) r.shotDialog("typed");
        ok.performClick();
        Rig.idle();
    }

    private static android.widget.EditText field(View v) {
        if (v instanceof android.widget.EditText) return (android.widget.EditText) v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            android.widget.EditText t = field(((ViewGroup) v).getChildAt(i));
            if (t != null) return t;
        }
        return null;
    }

    private void go(String prefix) throws Exception {
        final Rig r = new Rig().library(true);
        r.prefix = prefix;
        r.start(true);
        r.play(r.songs.get(0), Rig.art(1));
        r.lyrics(Rig.sampleLyrics(), LyricsController.ST_FOUND);
        r.page(1);
        r.shot("play");
        View button = (View) Rig.get(Rig.get(r.a, "now"), "cast");
        assertTrue(button.getWidth() > 0);

        CastFinder.fixed = (InetSocketAddress) nobody.getLocalSocketAddress();
        button.performClick();
        assertNotNull(inList("這支手機"));
        assertNotNull(inList("正在尋找裝置"));
        r.shotDialog("list_searching");
        waitFor("沒有找到裝置");
        r.shotDialog("list_none");

        CastFinder.fixed = tv.search();
        tap(inList("重新尋找"));
        TextView found = waitFor("客廳 & 電視");
        r.shotDialog("list_found");
        // there is no file behind the made-up songs, so nothing is played: only the connection is looked at
        Rig.set(r.svc, "wantPlaying", false);
        tap(found);
        for (int i = 0; i < 500 && r.svc.castName() == null; i++) {
            Rig.idle();
            Thread.sleep(10);
        }
        assertEquals("客廳 & 電視", r.svc.castName());
        Rig.closeDialogs();
        r.a.onPlayerChanged();
        r.shot("play_casting");
        assertNotNull(text(r.root, "投放到 客廳 & 電視"));
        assertNotNull("the volume keys go to the device", r.a.getMediaController());
        button.performClick();
        waitFor("客廳 & 電視");
        r.shotDialog("list_casting");
        Rig.closeDialogs();
        r.a.nowMenu();
        assertNotNull(inList("裝置音量"));
        r.shotDialog("menu_casting");
        Rig.closeDialogs();
        r.page(2);
        Rig.call(r.a, "onTick");
        r.shot("analysis_casting");
        assertNotNull(text(r.root, "投放時不顯示即時頻譜"));

        r.page(1);
        button.performClick();
        tap(inList("這支手機"));
        assertNull(r.svc.castName());
        assertNull(r.a.getMediaController());
        assertNull(text(r.root, "投放到 客廳"));

        // by address
        CastFinder.fixed = (InetSocketAddress) nobody.getLocalSocketAddress();
        typeIn(r, button, "8.8.8.8");
        waitFor("找不到「8.8.8.8」");
        r.shotDialog("typed_wrong");
        Rig.closeDialogs();
        typeIn(r, button, "127.0.0.1:" + nobody.getLocalPort());
        waitFor("連不到「127.0.0.1");
        Rig.closeDialogs();
        assertEquals(0, CastTyped.all(r.a).size());
        typeIn(r, button, tv.typed());
        for (int i = 0; i < 500 && r.svc.castName() == null; i++) {
            Rig.idle();
            Thread.sleep(10);
        }
        assertEquals("客廳 & 電視", r.svc.castName());
        r.svc.castToPhone();
        Rig.closeDialogs();
        button.performClick();
        assertNotNull("remembered", inList(tv.typed()));
        waitFor("重新尋找");
        r.shotDialog("list_typed");
        CastTyped.forget(r.a, tv.typed());
        assertEquals(0, CastTyped.all(r.a).size());
        Rig.closeDialogs();
        r.end();
    }

    @Test
    public void normal() throws Exception {
        go("cast_");
    }

    @Test
    @Config(sdk = 35, qualifiers = "w320dp-h568dp-xhdpi", fontScale = 1.3f)
    public void small() throws Exception {
        go("cast_small_");
    }
}
