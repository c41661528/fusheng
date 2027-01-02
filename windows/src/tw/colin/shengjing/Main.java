package tw.colin.shengjing;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.Date;

import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;

import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.win.Shell;

public final class Main {
    public static final String VERSION = "1.1.0";
    private static FileLock lock;                          // held until the program ends

    private Main() {}

    public static void main(String[] args) throws Exception {
        System.setProperty("jna.nosys", "true");
        if (!alone()) {
            Shell.raise(MainWindow.NAME);
            return;
        }
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> log(t.getName(), e));
        Shell.appId("Florics.Player");
        SwingUtilities.invokeLater(() -> {
            look();
            new MainWindow(new Player()).open();
        });
    }

    @SuppressWarnings("resource")
    private static boolean alone() {
        try {
            lock = new RandomAccessFile(new File(AppDirs.home(), "running.lock"), "rw").getChannel().tryLock();
            return lock != null;
        } catch (IOException e) {
            return true;
        }
    }

    private static void look() {
        UIManager.put("ToolTip.background", Ui.c(Ui.CARD_HI));
        UIManager.put("ToolTip.foreground", Ui.c(Ui.TEXT));
        UIManager.put("ToolTip.font", new javax.swing.plaf.FontUIResource(Ui.font(12, false)));
        UIManager.put("ToolTip.border", javax.swing.BorderFactory.createCompoundBorder(javax.swing.BorderFactory.createLineBorder(Ui.c(Ui.BORDER)),
                javax.swing.BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        ToolTipManager.sharedInstance().setInitialDelay(500);
        javax.swing.JPopupMenu.setDefaultLightWeightPopupEnabled(false);
    }

    static BufferedImage scaleIcon(BufferedImage b, int n) {
        BufferedImage cur = b;
        for (int s = b.getWidth(); s > n; ) {
            s = Math.max(n, s / 2);
            BufferedImage t = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = Ui.g(t.createGraphics());
            g.drawImage(cur, 0, 0, s, s, null);
            g.dispose();
            cur = t;
        }
        return cur;
    }

    /** What went wrong and where, but never the message: it could hold an address. */
    static synchronized void log(String where, Throwable e) {
        File f = new File(AppDirs.home(), "errors.log");
        try (FileWriter w = new FileWriter(f, f.length() < 200_000)) {
            w.write(new Date() + " " + VERSION + " [" + where + "] " + e.getClass().getName() + "\n");
            for (StackTraceElement x : e.getStackTrace()) w.write("    " + x + "\n");
        } catch (IOException ignored) {
        }
    }
}
