package tw.colin.shengjing.win;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.ptr.PointerByReference;

/**
 * The default output device through WASAPI in shared mode: takes 32-bit float stereo at the song's own rate, and Windows
 * resamples it when the device runs at another one. All methods belong to one thread, which has called {@link #enter}.
 */
public final class AudioOut {
    private static final Memory CLSID_ENUMERATOR = Com.guid("bcde0395-e52f-467c-8e3d-c4579291692e"),
            IID_ENUMERATOR = Com.guid("a95664d2-9614-4f35-a746-de8db63617e6"),
            IID_CLIENT = Com.guid("1cb9ad4c-dbfa-4c32-b178-c2f568a703b2"),
            IID_RENDER = Com.guid("f294acfc-3146-4483-a7bf-addca7c260e2"),
            IID_CLOCK = Com.guid("cd63314f-3fba-4a1b-812c-ef96358728e7"),
            IID_STREAM_VOLUME = Com.guid("93014887-242d-4068-8a15-cf5e93b90fe3");
    private static final int CLSCTX_ALL = 23, AUTOCONVERT = 0x80000000, GOOD_SRC = 0x08000000;
    private static final long BUFFER_HNS = 2_500_000;            // 250 ms

    private Pointer device, client, render, clock, volume;
    private long freq;
    private int bufferFrames;
    private boolean started;
    public String id = "", name = "";
    /** What Windows mixes at for this device. */
    public int mixRate, mixChannels;

    public static void enter() {
        Com.init();
    }

    public static void leave() {
        Com.uninit();
    }

    private static Pointer enumerator() {
        PointerByReference r = new PointerByReference();
        Com.check(Com.OLE32.getFunction("CoCreateInstance").invokeInt(
                new Object[]{CLSID_ENUMERATOR, null, CLSCTX_ALL, IID_ENUMERATOR, r}), "audio devices");
        return r.getValue();
    }

    private static Pointer defaultDevice() {
        Pointer e = enumerator();
        try {
            return Com.get(e, 4, "no output device", 0, 1);           // eRender, eMultimedia
        } finally {
            Com.release(e);
        }
    }

    private static String idOf(Pointer dev) {
        Pointer s = Com.get(dev, 5, "device id");
        String r = s.getWideString(0);
        Com.free(s);
        return r;
    }

    /** The id of the device Windows plays to now, or "" when there is none. */
    public static String defaultId() {
        Pointer d = null;
        try {
            d = defaultDevice();
            return idOf(d);
        } catch (Com.ComException e) {
            return "";
        } finally {
            Com.release(d);
        }
    }

    /** False once it is unplugged or switched off. */
    public boolean present() {
        IntByReference st = new IntByReference();
        return device != null && Com.call(device, 6, st) >= 0 && st.getValue() == 1;
    }

    public void open(int rate) {
        close();
        try {
            device = defaultDevice();
            id = idOf(device);
            name = friendlyName(device);
            client = Com.get(device, 3, "audio client", IID_CLIENT, CLSCTX_ALL, null);
            Pointer mix = Com.get(client, 8, "mix format");
            mixChannels = mix.getShort(2);
            mixRate = mix.getInt(4);
            Com.free(mix);
            Com.must(client, 3, "audio format", 0, AUTOCONVERT | GOOD_SRC, BUFFER_HNS, 0L, floatStereo(rate), null);
            IntByReference n = new IntByReference();
            Com.must(client, 4, "buffer", n);
            bufferFrames = n.getValue();
            render = Com.get(client, 14, "render", IID_RENDER);
            clock = Com.get(client, 14, "clock", IID_CLOCK);
            volume = Com.get(client, 14, "volume", IID_STREAM_VOLUME);
            LongByReference f = new LongByReference();
            Com.must(clock, 3, "clock", f);
            freq = f.getValue();
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    private static Memory floatStereo(int rate) {
        Memory m = new Memory(40);
        m.clear();
        m.setShort(0, (short) 0xFFFE);
        m.setShort(2, (short) 2);
        m.setInt(4, rate);
        m.setInt(8, rate * 8);
        m.setShort(12, (short) 8);
        m.setShort(14, (short) 32);
        m.setShort(16, (short) 22);
        m.setShort(18, (short) 32);
        m.setInt(20, 3);                                                // front left and right
        m.write(24, Com.guid("00000003-0000-0010-8000-00aa00389b71").getByteArray(0, 16), 0, 16);
        return m;
    }

    private static String friendlyName(Pointer dev) {
        Pointer store = null;
        try {
            store = Com.get(dev, 4, "device properties", 0);
            Memory key = new Memory(20), v = new Memory(24);
            key.write(0, Com.guid("a45c254e-df1c-4efd-8020-67d146a850e0").getByteArray(0, 16), 0, 16);
            key.setInt(16, 14);
            v.clear();
            if (Com.call(store, 5, key, v) < 0 || v.getShort(0) != 31) return "";
            String s = v.getPointer(8).getWideString(0);
            Com.OLE32.getFunction("PropVariantClear").invokeInt(new Object[]{v});
            return s;
        } catch (RuntimeException e) {
            return "";
        } finally {
            Com.release(store);
        }
    }

    /** Frames that fit in now. */
    public int space() {
        IntByReference n = new IntByReference();
        Com.must(client, 6, "device", n);
        return bufferFrames - n.getValue();
    }

    /** Interleaved stereo; frames must not be more than {@link #space}. */
    public void write(float[] lr, int frameOff, int frames) {
        if (frames <= 0) return;
        Pointer b = Com.get(render, 3, "device", frames);
        b.write(0, lr, frameOff * 2, frames * 2);
        Com.must(render, 4, "device", frames, 0);
    }

    public void start() {
        if (started) return;
        Com.must(client, 10, "start");
        started = true;
    }

    public void pause() {
        if (!started) return;
        started = false;
        Com.call(client, 11);
    }

    /** Throws away what is waiting to be heard and starts counting from 0 again. */
    public void flush() {
        pause();
        Com.must(client, 12, "device");
    }

    /** Seconds heard since the last flush. */
    public double heard() {
        LongByReference p = new LongByReference();
        Com.must(clock, 4, "clock", p, null);
        return freq == 0 ? 0 : p.getValue() / (double) freq;
    }

    /** For this stream only: Windows' own volume mixer keeps the user's setting. */
    public void setVolume(float v) {
        if (volume == null) return;
        for (int ch = 0; ch < 2; ch++) Com.call(volume, 4, ch, v);
    }

    public void close() {
        if (client != null && started) Com.call(client, 11);
        started = false;
        for (Pointer p : new Pointer[]{volume, clock, render, client, device}) Com.release(p);
        volume = clock = render = client = device = null;
    }
}
