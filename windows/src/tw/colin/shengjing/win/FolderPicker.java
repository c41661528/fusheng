package tw.colin.shengjing.win;

import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;

import java.awt.Window;
import java.util.function.Consumer;

import javax.swing.SwingUtilities;

/** Windows' own "choose a folder" dialog. */
public final class FolderPicker {
    private FolderPicker() {}

    /** chosen gets the path on the UI thread; it is not called when the user cancels. */
    public static void show(Window owner, String title, Consumer<String> chosen) {
        long h = Shell.handle(owner);
        Thread t = new Thread(() -> {
            Com.OLE32.getFunction("CoInitializeEx").invokeInt(new Object[]{null, 2});
            try {
                String p = pick(new Pointer(h), title);
                if (p != null) SwingUtilities.invokeLater(() -> chosen.accept(p));
            } finally {
                Com.uninit();
            }
        }, "folder-picker");
        t.setDaemon(true);
        t.start();
    }

    private static String pick(Pointer owner, String title) {
        PointerByReference r = new PointerByReference();
        Com.check(Com.OLE32.getFunction("CoCreateInstance").invokeInt(new Object[]{Com.guid("dc1c5a9c-e88a-4dde-a5a1-60f82a20aef7"), null, 1,
                Com.guid("d57c7288-d4ad-4768-be02-9d969532d960"), r}), "folder dialog");
        Pointer d = r.getValue(), item = null;
        try {
            IntByReference o = new IntByReference();
            Com.must(d, 10, "options", o);
            Com.must(d, 9, "options", o.getValue() | 0x20 | 0x40);          // folders, and only real ones
            Com.must(d, 17, "title", new WString(title));
            if (Com.call(d, 3, owner) < 0) return null;
            item = Com.get(d, 20, "result");
            Pointer s = Com.get(item, 5, "path", 0x80058000);
            String p = s.getWideString(0);
            Com.free(s);
            return p;
        } finally {
            Com.release(item);
            Com.release(d);
        }
    }
}
