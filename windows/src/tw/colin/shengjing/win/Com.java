package tw.colin.shengjing.win;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.PointerByReference;

import java.util.UUID;

/** The little bit of COM / WinRT that the player needs: calls a method by its place in the object's method table. */
public final class Com {
    static final NativeLibrary OLE32 = NativeLibrary.getInstance("ole32"), COMBASE = NativeLibrary.getInstance("combase");

    private Com() {}

    public static final class ComException extends RuntimeException {
        public final int hr;

        ComException(int hr, String what) {
            super(what + " 0x" + Integer.toHexString(hr));
            this.hr = hr;
        }
    }

    static int check(int hr, String what) {
        if (hr < 0) throw new ComException(hr, what);
        return hr;
    }

    /** Method number index (QueryInterface = 0) of a COM object; returns the HRESULT. */
    static int call(Pointer o, int index, Object... args) {
        Object[] a = new Object[args.length + 1];
        a[0] = o;
        System.arraycopy(args, 0, a, 1, args.length);
        return Function.getFunction(o.getPointer(0).getPointer((long) index * Native.POINTER_SIZE)).invokeInt(a);
    }

    static void must(Pointer o, int index, String what, Object... args) {
        check(call(o, index, args), what);
    }

    /** A method whose last argument hands back a pointer. */
    static Pointer get(Pointer o, int index, String what, Object... args) {
        PointerByReference r = new PointerByReference();
        Object[] a = java.util.Arrays.copyOf(args, args.length + 1);
        a[args.length] = r;
        must(o, index, what, a);
        return r.getValue();
    }

    static Pointer query(Pointer o, Pointer iid, String what) {
        return get(o, 0, what, iid);
    }

    static void release(Pointer o) {
        if (o != null) call(o, 2);
    }

    static Memory guid(String s) {
        UUID u = UUID.fromString(s);
        long m = u.getMostSignificantBits(), l = u.getLeastSignificantBits();
        Memory g = new Memory(16);
        g.setInt(0, (int) (m >>> 32));
        g.setShort(4, (short) (m >>> 16));
        g.setShort(6, (short) m);
        for (int i = 0; i < 8; i++) g.setByte(8 + i, (byte) (l >>> (56 - 8 * i)));
        return g;
    }

    /** For a thread of our own. */
    static void init() {
        OLE32.getFunction("CoInitializeEx").invokeInt(new Object[]{null, 0});
    }

    static void uninit() {
        OLE32.getFunction("CoUninitialize").invokeVoid(new Object[0]);
    }

    static void free(Pointer p) {
        if (p != null) OLE32.getFunction("CoTaskMemFree").invokeVoid(new Object[]{p});
    }

    static Pointer hstring(String s) {
        PointerByReference r = new PointerByReference();
        check(COMBASE.getFunction("WindowsCreateString").invokeInt(new Object[]{new WString(s), s.length(), r}), "string");
        return r.getValue();
    }

    static void freeHstring(Pointer h) {
        if (h != null) COMBASE.getFunction("WindowsDeleteString").invokeInt(new Object[]{h});
    }

    /** The object that makes (or has the static methods of) a WinRT class. */
    static Pointer factory(String cls, String iid) {
        Pointer h = hstring(cls);
        try {
            PointerByReference r = new PointerByReference();
            check(COMBASE.getFunction("RoGetActivationFactory").invokeInt(new Object[]{h, guid(iid), r}), cls);
            return r.getValue();
        } finally {
            freeHstring(h);
        }
    }

    static Pointer activate(String cls) {
        Pointer h = hstring(cls);
        try {
            PointerByReference r = new PointerByReference();
            check(COMBASE.getFunction("RoActivateInstance").invokeInt(new Object[]{h, r}), cls);
            return r.getValue();
        } finally {
            freeHstring(h);
        }
    }
}
