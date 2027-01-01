package tw.colin.shengjing.win;

import com.sun.jna.Callback;
import com.sun.jna.CallbackReference;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;

import java.io.File;
import java.util.Arrays;

/**
 * Windows' media controls (SystemMediaTransportControls): media keys and headset buttons reach the player whichever window is
 * in front, and the song shows in the volume flyout, on the lock screen and in the quick settings.
 */
public final class MediaControls {
    public interface Listener {
        /** Comes on a thread of Windows'. */
        void onButton(int button);

        void onSeek(long ms);
    }

    public static final int PLAY = 0, PAUSE = 1, STOP = 2, NEXT = 6, PREVIOUS = 7;
    private static final int PLAYING = 3, PAUSED = 4, MUSIC = 1;

    private final Listener listener;
    private Pointer smtc, smtc2, updater, music, music2, streams;
    private final Handler buttons, seeks;         // kept: Windows calls into them

    /** Throws when this Windows doesn't have them; the player works without. */
    public MediaControls(long hwnd, Listener l) {
        listener = l;
        Pointer interop = Com.factory("Windows.Media.SystemMediaTransportControls", "ddb0472d-c911-4a1f-86d9-dc3d71a95f5a");
        smtc = Com.get(interop, 6, "media controls", new Pointer(hwnd), Com.guid("99fa3ff4-1742-42a6-902e-087d41f965ec"));
        Com.release(interop);
        smtc2 = Com.query(smtc, Com.guid("ea98d2f6-7f3c-4af2-a586-72889808efb1"), "media controls 2");
        buttons = new Handler("0557e996-7b23-5bae-aa81-ea0d671143a4", args -> {
            IntByReference b = new IntByReference();
            if (Com.call(args, 6, b) >= 0) listener.onButton(b.getValue());
        });
        seeks = new Handler("44e34f15-bdc0-50a7-ace4-39e91fb753f1", args -> {
            LongByReference t = new LongByReference();
            if (Com.call(args, 6, t) >= 0) listener.onSeek(t.getValue() / 10000);
        });
        Com.must(smtc, 32, "media buttons", buttons.object, new LongByReference());
        Com.must(smtc2, 13, "media seeking", seeks.object, new LongByReference());
        for (int put : new int[]{11, 13, 15, 17, 25, 27}) Com.must(smtc, put, "media buttons", (byte) 1);
        updater = Com.get(smtc, 8, "media info");
        Com.must(updater, 7, "media type", MUSIC);
        music = Com.get(updater, 12, "media info");
        music2 = Com.query(music, Com.guid("00368462-97d3-44b9-b00f-008afcefaf18"), "media info 2");
        streams = Com.factory("Windows.Storage.Streams.RandomAccessStreamReference", "857309dc-3fbf-4e7d-986f-ef3b1a07a964");
    }

    /** cover: a picture file, or null. */
    public void song(String title, String artist, String album, File cover) {
        Com.must(updater, 7, "media type", MUSIC);
        text(music, 7, title);
        text(music, 11, artist);
        text(music2, 7, album);
        Pointer stream = null, ref = null;
        try {
            if (cover != null && cover.isFile()) {
                com.sun.jna.ptr.PointerByReference r = new com.sun.jna.ptr.PointerByReference();
                Com.check(NativeLibrary.getInstance("shcore").getFunction("CreateRandomAccessStreamOnFile").invokeInt(new Object[]{
                        new WString(cover.getPath()), 0, Com.guid("905a0fe1-bc53-11df-8c49-001e4fc686da"), r}), "cover");
                stream = r.getValue();
                ref = Com.get(streams, 8, "cover", stream);
            }
            Com.call(updater, 11, ref);
        } catch (Com.ComException e) {
            Com.call(updater, 11, (Object) null);
        } finally {
            Com.release(ref);
            Com.release(stream);
        }
        Com.must(updater, 17, "media info");
    }

    private static void text(Pointer o, int put, String s) {
        Pointer h = s.isEmpty() ? null : Com.hstring(s);           // null is WinRT's empty string
        Com.call(o, put, h);
        Com.freeHstring(h);
    }

    public void state(boolean playing, long posMs, long durMs) {
        Com.call(smtc, 7, playing ? PLAYING : PAUSED);
        Pointer i = Com.activate("Windows.Media.SystemMediaTransportControlsTimelineProperties"), t = null;
        try {
            t = Com.query(i, Com.guid("5125316a-c3a2-475b-8507-93534dc88f15"), "timeline");
            Com.call(t, 7, 0L);
            Com.call(t, 9, durMs * 10000);
            Com.call(t, 11, 0L);
            Com.call(t, 13, durMs * 10000);
            Com.call(t, 15, Math.min(posMs, durMs) * 10000);
            Com.call(smtc2, 12, t);
        } finally {
            Com.release(t);
            Com.release(i);
        }
    }

    public void close() {
        Com.call(updater, 16);
        Com.call(updater, 17);
        Com.call(smtc, 11, (byte) 0);
    }

    // ------------------------------------------------------------------ an event handler Windows can call

    private interface Event {
        void on(Pointer args);
    }

    private interface Query extends Callback {
        int call(Pointer self, Pointer iid, Pointer out);
    }

    private interface Count extends Callback {
        int call(Pointer self);
    }

    private interface Invoke extends Callback {
        int call(Pointer self, Pointer sender, Pointer args);
    }

    private static final class Handler {
        private static final byte[] UNKNOWN = id("00000000-0000-0000-c000-000000000046"), AGILE = id("94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90");
        final Memory object = new Memory(Native.POINTER_SIZE), table = new Memory(4L * Native.POINTER_SIZE);
        private final Query query;
        private final Count count = self -> 1;                      // lives as long as the program
        private final Invoke invoke;

        Handler(String iid, Event e) {
            byte[] own = id(iid);
            query = (self, want, out) -> {
                byte[] w = want.getByteArray(0, 16);
                boolean yes = Arrays.equals(w, UNKNOWN) || Arrays.equals(w, AGILE) || Arrays.equals(w, own);
                out.setPointer(0, yes ? self : null);
                return yes ? 0 : 0x80004002;
            };
            invoke = (self, sender, args) -> {
                try {
                    e.on(args);
                } catch (RuntimeException ignored) {
                }
                return 0;
            };
            Callback[] m = {query, count, count, invoke};
            for (int i = 0; i < 4; i++) table.setPointer((long) i * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(m[i]));
            object.setPointer(0, table);
        }

        private static byte[] id(String s) {
            return Com.guid(s).getByteArray(0, 16);
        }
    }
}
