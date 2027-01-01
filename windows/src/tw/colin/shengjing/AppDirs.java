package tw.colin.shengjing;

import java.io.File;

/** Where things are: the program's own folder, and the user's private settings folder (%APPDATA%\Florics). */
public final class AppDirs {
    private AppDirs() {}

    /** FLORICS_HOME lets tests use a folder of their own. */
    public static File home() {
        String h = System.getenv("FLORICS_HOME");
        if (h == null || h.isEmpty()) {
            String a = System.getenv("APPDATA");
            h = (a == null || a.isEmpty() ? System.getProperty("user.home") : a) + File.separator + "Florics";
        }
        File f = new File(h);
        f.mkdirs();
        return f;
    }

    static File sub(String name) {
        File f = new File(home(), name);
        f.mkdirs();
        return f;
    }

    /** ffmpeg.exe or ffprobe.exe: beside the packed runtime, or where build.ps1 put it. */
    public static String tool(String exe) {
        String dir = System.getProperty("florics.ffmpeg");
        File f = dir != null ? new File(dir, exe)
                : new File(new File(System.getProperty("java.home")).getParentFile(), "app" + File.separator + "ffmpeg" + File.separator + exe);
        return f.getPath();
    }
}
