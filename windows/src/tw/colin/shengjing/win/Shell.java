package tw.colin.shengjing.win;

import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;

import java.awt.Window;

/** A few small things only Windows can do. */
public final class Shell {
    private Shell() {}

    private static NativeLibrary user32() {
        return NativeLibrary.getInstance("user32");
    }

    public static long handle(Window w) {
        return Pointer.nativeValue(Native.getWindowPointer(w));
    }

    /** A dark title bar, in the window's own colour where Windows 11 allows it. */
    public static void darkTitle(Window w, int rgb) {
        try {
            Pointer h = Native.getWindowPointer(w);
            NativeLibrary dwm = NativeLibrary.getInstance("dwmapi");
            IntByReference on = new IntByReference(1);
            if (dwm.getFunction("DwmSetWindowAttribute").invokeInt(new Object[]{h, 20, on, 4}) < 0)
                dwm.getFunction("DwmSetWindowAttribute").invokeInt(new Object[]{h, 19, on, 4});        // before Windows 10 2004
            IntByReference c = new IntByReference((rgb & 0xFF) << 16 | rgb & 0xFF00 | rgb >> 16 & 0xFF);
            dwm.getFunction("DwmSetWindowAttribute").invokeInt(new Object[]{h, 35, c, 4});
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    public static void appId(String id) {
        try {
            NativeLibrary.getInstance("shell32").getFunction("SetCurrentProcessExplicitAppUserModelID").invokeInt(new Object[]{new WString(id)});
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    private static Pointer find(String title) {
        return user32().getFunction("FindWindowW").invokePointer(new Object[]{new WString("SunAwtFrame"), new WString(title)});
    }

    /** Brings the window of the copy that is already running to the front. */
    public static void raise(String title) {
        Pointer h = find(title);
        if (h == null) return;
        if (user32().getFunction("IsIconic").invokeInt(new Object[]{h}) != 0) user32().getFunction("ShowWindow").invokeInt(new Object[]{h, 9});
        user32().getFunction("SetForegroundWindow").invokeInt(new Object[]{h});
    }

    /** Opens Explorer with the file selected. */
    public static void reveal(String path) {
        try {
            new ProcessBuilder("explorer.exe", "/select,\"" + path + "\"").start();
        } catch (java.io.IOException ignored) {
        }
    }
}
