package tw.colin.shengjing;

import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import javax.swing.text.JTextComponent;

import tw.colin.shengjing.ui.Dialogs;
import tw.colin.shengjing.ui.Menu;
import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.ui.Widgets;
import tw.colin.shengjing.win.FolderPicker;
import tw.colin.shengjing.win.Shell;

/** The window: the library on the left, the song and its analysis in the middle, the lyrics on the right. */
public final class MainWindow extends JFrame implements Player.UiListener {
    public static final String NAME = "Florics";
    private static final int TOP = 46, MIN_SIDE = 220, MAX_SIDE = 520, MIN_MIDDLE = 380, GRIP = 7;

    final Player player;
    private final SystemControls controls;
    private RemoteIn remote;
    private LibraryPane library;
    private NowPane now;
    private AnalysisPane analysis;
    private LyricsPane lyrics;
    private Widgets.Box root, middle;
    private Widgets.IconButton leftBtn, rightBtn, infoBtn, moreBtn;
    private JComponent leftGrip, rightGrip;
    private Toast toast;
    private int backdrop = Ui.backdrop(null);
    private long shownSong = -1;
    private BufferedImage shownCover;
    private boolean leftOpen, rightOpen;
    private int leftW, rightW, frame;
    private Rectangle normal;

    MainWindow(Player p) {
        super(NAME);
        player = p;
        Prefs s = Settings.get();
        leftOpen = s.get(Settings.LEFT_OPEN, true);
        rightOpen = s.get(Settings.RIGHT_OPEN, true);
        leftW = s.get(Settings.LEFT_W, 320);
        rightW = s.get(Settings.RIGHT_W, 350);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setBackground(Ui.c(Ui.BG));
        setIconImages(icons());
        Ui.applyTheme(s.get(Settings.THEME_ACCENT, 0), s.get(Settings.THEME_GRAPH, 0));
        build();
        setMinimumSize(new Dimension(760, 560));
        place();
        player.addListener(this);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                quit();
            }
        });
        addWindowStateListener(e -> active());
        addComponentListener(new java.awt.event.ComponentAdapter() {
            private void keep() {
                if (getExtendedState() == NORMAL && isShowing()) normal = getBounds();
            }

            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                keep();
            }

            @Override
            public void componentMoved(java.awt.event.ComponentEvent e) {
                keep();
            }
        });
        Shell.darkTitle(this, Ui.SIDE);
        controls = new SystemControls(Shell.handle(this), player);
        new Timer(16, e -> tick()).start();
    }

    private static List<Image> icons() {
        List<Image> out = new ArrayList<>();
        try {
            BufferedImage big = ImageIO.read(MainWindow.class.getResourceAsStream("/florics.png"));
            for (int n : new int[]{16, 20, 24, 32, 40, 48, 64, 128, 256}) out.add(Main.scaleIcon(big, n));
        } catch (IOException | IllegalArgumentException ignored) {
        }
        return out;
    }

    /** Where it was the last time, as long as that is still on a screen. */
    private void place() {
        pack();
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        Rectangle r = new Rectangle(0, 0, Math.min(1320, screen.width - 40), Math.min(840, screen.height - 20));
        r.x = screen.x + (screen.width - r.width) / 2;
        r.y = screen.y + (screen.height - r.height) / 2;
        boolean max = false;
        String[] v = Settings.get().get(Settings.WINDOW, "").split(",");
        if (v.length == 5) try {
            Rectangle old = new Rectangle(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
            for (java.awt.GraphicsDevice d : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                Rectangle on = d.getDefaultConfiguration().getBounds().intersection(old);
                if (on.width > 200 && on.height > 200) r = old;
            }
            max = v[4].equals("1");
        } catch (NumberFormatException ignored) {
        }
        setBounds(r);
        normal = r;
        if (max) setExtendedState(MAXIMIZED_BOTH);
    }

    // ------------------------------------------------------------------ building

    private void build() {
        library = new LibraryPane(this);
        now = new NowPane(this);
        analysis = new AnalysisPane(this);
        lyrics = new LyricsPane(this);
        leftBtn = new Widgets.IconButton("tab_library", "", 20, Ui.TEXT2, () -> fold(true));
        rightBtn = new Widgets.IconButton("lyrics", "", 20, Ui.TEXT2, () -> fold(false));
        infoBtn = new Widgets.IconButton("info", "歌曲資訊", 20, Ui.TEXT, () -> {
            if (player.current() != null) TrackInfoDialog.show(this, player.current());
        });
        moreBtn = new Widgets.IconButton("more", "設定", 20, Ui.TEXT, this::menu);
        middle = new Widgets.Box(this::placeMiddle) {
            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = Ui.g(g0);
                g.setColor(Ui.c(Ui.BG));
                g.fillRect(0, 0, getWidth(), getHeight());
                int h = now.getY() + now.getHeight() + 30;
                g.setPaint(new GradientPaint(0, 0, Ui.c(backdrop), 0, h, Ui.c(Ui.BG)));
                g.fillRect(0, 0, getWidth(), h);
            }
        };
        middle.setFocusable(true);                                       // a place for the keyboard focus where the shortcuts work and nothing is marked
        for (JComponent c : new JComponent[]{leftBtn, rightBtn, infoBtn, moreBtn, now, analysis.view()}) middle.add(c);
        leftGrip = grip(true);
        rightGrip = grip(false);
        toast = new Toast();
        root = new Widgets.Box(this::placeRoot) {
            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(Ui.c(Ui.SIDE));
                g.fillRect(0, 0, getWidth(), getHeight());
            }

            @Override
            public boolean isOptimizedDrawingEnabled() {
                return false;                                            // the message and the grips lie on top of the columns
            }
        };
        root.setOpaque(true);
        for (JComponent c : new JComponent[]{toast, leftGrip, rightGrip, library, middle, lyrics}) root.add(c);
        setContentPane(root);
        keys();
        foldButtons();
    }

    /** New colours: every part is made again. */
    void applyTheme() {
        Prefs s = Settings.get();
        Ui.applyTheme(s.get(Settings.THEME_ACCENT, 0), s.get(Settings.THEME_GRAPH, 0));
        shownSong = -1;
        shownCover = null;
        build();
        backdrop = Ui.backdrop(player.cover());
        onPlayerChanged();
        revalidate();
        repaint();
    }

    private JComponent grip(boolean left) {
        JPanel g = new JPanel();
        g.setOpaque(false);
        g.setCursor(Cursor.getPredefinedCursor(Cursor.W_RESIZE_CURSOR));
        MouseAdapter m = new MouseAdapter() {
            private int from, width;

            @Override
            public void mousePressed(MouseEvent e) {
                from = e.getXOnScreen();
                width = left ? library.getWidth() : lyrics.getWidth();
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                int d = e.getXOnScreen() - from, w = Math.max(MIN_SIDE, Math.min(MAX_SIDE, width + (left ? d : -d)));
                if (left) leftW = w;
                else rightW = w;
                root.revalidate();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                Settings.get().put(left ? Settings.LEFT_W : Settings.RIGHT_W, left ? leftW : rightW);
            }
        };
        g.addMouseListener(m);
        g.addMouseMotionListener(m);
        return g;
    }

    private void fold(boolean left) {
        if (left) Settings.get().put(Settings.LEFT_OPEN, leftOpen = !leftOpen);
        else Settings.get().put(Settings.RIGHT_OPEN, rightOpen = !rightOpen);
        foldButtons();
        middle.requestFocusInWindow();
        root.revalidate();
        root.repaint();
    }

    private void foldButtons() {
        leftBtn.set("tab_library", leftOpen ? "收起音樂庫 (Ctrl+1)" : "展開音樂庫 (Ctrl+1)", leftOpen ? Ui.ACCENT_TEXT : Ui.TEXT2);
        rightBtn.set("lyrics", rightOpen ? "收起歌詞 (Ctrl+2)" : "展開歌詞 (Ctrl+2)", rightOpen ? Ui.ACCENT_TEXT : Ui.TEXT2);
    }

    private void placeRoot(int w, int h) {
        int l = leftOpen ? leftW : 0, r = rightOpen ? rightW : 0, room = w - MIN_MIDDLE;
        if (l + r > room) {                                          // a small window: both give way, down to their smallest
            double k = Math.max(0.1, room / (double) (l + r));
            if (l > 0) l = Math.max(Math.min(l, 190), (int) (l * k));
            if (r > 0) r = Math.max(Math.min(r, 190), (int) (r * k));
        }
        library.setVisible(l > 0);
        lyrics.setVisible(r > 0);
        library.setBounds(0, 0, l, h);
        middle.setBounds(l, 0, w - l - r, h);
        lyrics.setBounds(w - r, 0, r, h);
        leftGrip.setBounds(l - GRIP / 2, 0, l > 0 ? GRIP : 0, h);
        rightGrip.setBounds(w - r - GRIP / 2, 0, r > 0 ? GRIP : 0, h);
        toast.place(l + (w - l - r) / 2, h);
    }

    private void placeMiddle(int w, int h) {
        leftBtn.setBounds(8, 7, 36, 36);
        rightBtn.setBounds(w - 44, 7, 36, 36);
        moreBtn.setBounds(w - 84, 7, 36, 36);
        infoBtn.setBounds(w - 124, 7, 36, 36);
        now.columnHeight(h);
        int nh = NowPane.heightIn(w, h);
        now.setBounds(0, TOP, w, nh);
        now.revalidate();
        analysis.view().setBounds(0, TOP + nh, w, Math.max(0, h - TOP - nh));
    }

    private void keys() {
        key(KeyEvent.VK_SPACE, 0, player::toggle);
        key(KeyEvent.VK_LEFT, 0, () -> player.seekTo(player.position() - 5000));
        key(KeyEvent.VK_RIGHT, 0, () -> player.seekTo(player.position() + 5000));
        key(KeyEvent.VK_LEFT, InputEvent.CTRL_DOWN_MASK, player::prev);
        key(KeyEvent.VK_RIGHT, InputEvent.CTRL_DOWN_MASK, () -> player.next(true));
        key(KeyEvent.VK_UP, InputEvent.CTRL_DOWN_MASK, () -> player.setVolume(player.volume() + 0.05f));
        key(KeyEvent.VK_DOWN, InputEvent.CTRL_DOWN_MASK, () -> player.setVolume(player.volume() - 0.05f));
        key(KeyEvent.VK_M, InputEvent.CTRL_DOWN_MASK, () -> now.toggleMute());
        key(KeyEvent.VK_1, InputEvent.CTRL_DOWN_MASK, () -> fold(true));
        key(KeyEvent.VK_2, InputEvent.CTRL_DOWN_MASK, () -> fold(false));
        key(KeyEvent.VK_F5, 0, player::rescan);
        key(KeyEvent.VK_F, InputEvent.CTRL_DOWN_MASK, () -> {
            if (!leftOpen) fold(true);
            library.focusSearch();
        });
    }

    private void key(int code, int mod, Runnable r) {
        Widgets.key(root, KeyStroke.getKeyStroke(code, mod), () -> {
            boolean typing = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextComponent;
            if (!typing || code == KeyEvent.VK_F || code == KeyEvent.VK_F5) r.run();
        });
    }

    // ------------------------------------------------------------------ keeping up to date

    private boolean visible() {
        return isShowing() && (getExtendedState() & ICONIFIED) == 0;
    }

    private void active() {
        player.setUiActive(visible());
    }

    private void tick() {
        if (!visible()) return;
        long pos = player.position();
        frame++;
        if (rightOpen) lyrics.tick(pos);
        if (frame % 2 == 0) {
            now.tick(pos, player.duration());
            analysis.tick();
        }
    }

    @Override
    public void onPlayerChanged() {
        Song s = player.current();
        now.refresh();
        library.refreshMarks();
        if (s != null && s.id != shownSong) {
            shownSong = s.id;
            analysis.songChanged();
        } else analysis.slow(true);
        if (player.coverReady() && player.cover() != shownCover) {
            shownCover = player.cover();
            backdrop = Ui.backdrop(shownCover);
            middle.repaint();
        } else if (player.coverReady() && shownCover == null && backdrop != Ui.backdrop(null)) {
            backdrop = Ui.backdrop(null);
            middle.repaint();
        }
        controls.update();
    }

    @Override
    public void onLyricsChanged() {
        if (lyrics != null) lyrics.refresh();
    }

    @Override
    public void onLibraryChanged() {
        library.refresh();
    }

    @Override
    public void onWholeChanged() {
        analysis.showWhole();
    }

    @Override
    public void onMessage(String text) {
        toast(text);
    }

    void toast(String s) {
        toast.show(s);
    }

    void open() {
        setVisible(true);
        middle.requestFocusInWindow();
        active();
        player.begin();
        remote = new RemoteIn(player);
    }

    private void quit() {
        Rectangle r = normal;
        Settings.get().put(Settings.WINDOW, r.x + "," + r.y + "," + r.width + "," + r.height + "," + ((getExtendedState() & MAXIMIZED_BOTH) == MAXIMIZED_BOTH ? 1 : 0));
        setVisible(false);
        controls.close();
        remote.close();
        player.quit();
        System.exit(0);
    }

    /** A short message at the bottom, gone by itself. */
    private final class Toast extends JComponent {
        private String text = "";
        private final Font font = Ui.font(13.5f, false);
        private final Timer hide = new Timer(3200, e -> setVisible(false));
        private int cx, h;

        Toast() {
            hide.setRepeats(false);
            setVisible(false);
        }

        void show(String s) {
            text = s;
            place(cx, h);
            setVisible(true);
            repaint();
            hide.restart();
        }

        void place(int cx, int h) {
            this.cx = cx;
            this.h = h;
            int w = Math.min(MainWindow.this.getWidth() - 60, getFontMetrics(font).stringWidth(text) + 40);
            setBounds(Math.max(10, cx - w / 2), h - 66, w, 40);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            Ui.round(g, 0xF0393450, 0, 0, getWidth(), getHeight(), 20);
            g.setFont(font);
            Ui.text(g, Ui.clip(g.getFontMetrics(), text, getWidth() - 30), font, Ui.TEXT, getWidth() / 2.0, getHeight() / 2.0, 0.5);
        }
    }

    // ------------------------------------------------------------------ menu and dialogs

    private void menu() {
        Prefs p = Settings.get();
        boolean on = p.get(Settings.DISCORD, true);
        String err = DiscordPresence.error();
        boolean in = p.get(Settings.RECEIVE, true);
        new Menu(330)
                .item("folder", "音樂資料夾", player.folders().size() + " 個資料夾", this::foldersDialog)
                .item("palette", "顏色設定", () -> ColorDialog.show(this))
                .line().title("投放")
                .check("接收手機投放的歌", in ? remote.about() : "家裡網路上的裝置找不到這台電腦", in, () -> {
                    p.put(Settings.RECEIVE, !in);
                    remote.enable(!in);
                })
                .line().title("Discord")
                .check("顯示正在聽的歌", !on ? null : err != null ? err + "。這台電腦要開著 Discord 並登入" : "這台電腦要開著 Discord；封面會用歌名和歌手向 iTunes 查", on, () -> {
                    p.put(Settings.DISCORD, !on);
                    player.pushDiscord();
                })
                .item("album", "用檔案裡的封面", CoverChannel.status(), this::coverDialog)
                .line().item("info", "關於 Florics", this::about)
                .below(moreBtn, true);
    }

    void addFolder() {
        FolderPicker.show(this, "選擇音樂資料夾", f -> {
            List<String> l = player.folders();
            if (!l.contains(f)) {
                l.add(f);
                player.setFolders(l);
            }
        });
    }

    void foldersDialog() {
        List<String> l = player.folders();
        JPanel col = Dialogs.column(460, new Widgets.Note("這些資料夾和裡面所有子資料夾的歌會列在音樂庫。Florics 只會讀取，不會更動、搬移或刪除檔案。", 13, Ui.TEXT2, 0));
        Dialogs d = new Dialogs(this, "音樂資料夾", col);
        for (String f : l) {
            Widgets.Label n = new Widgets.Label(f, 13.5f, false, Ui.TEXT);
            Widgets.IconButton x = new Widgets.IconButton("close", "從音樂庫移除（檔案會留著）", 15, Ui.TEXT2, () -> {
                l.remove(f);
                player.setFolders(l);
                d.close();
                foldersDialog();
            });
            Widgets.Box row = new Widgets.Box((w, h) -> {
                n.setBounds(0, 0, w - 40, h);
                x.setBounds(w - 32, (h - 30) / 2, 30, 30);
            });
            row.add(n);
            row.add(x);
            row.setPreferredSize(new Dimension(460, 34));
            row.setMaximumSize(new Dimension(460, 34));
            row.setAlignmentX(0);
            col.add(row);
        }
        d.leftButton("加入資料夾…", () -> {
            addFolder();
            return true;
        }).button("完成", true, () -> true).show();
    }

    /** Sets, changes or removes the link to the user's own channel. The link itself is never shown again. */
    private void coverDialog() {
        boolean has = CoverChannel.link() != null;
        JTextField f = Dialogs.field("");
        f.setPreferredSize(new Dimension(460, 38));
        Widgets.Label wrong = new Widgets.Label(has ? "貼上新的連結來更換" : "https://discord.com/api/webhooks/…", 12.5f, false, Ui.TEXT2);
        wrong.setPreferredSize(new Dimension(460, 20));
        Dialogs d = new Dialogs(this, "Discord 用檔案裡的封面", Dialogs.column(460,
                new Widgets.Note(CoverChannel.status(), 13, Ui.ACCENT_PALE, 0),
                new Widgets.Note("在自己 Discord 伺服器的私人頻道建立 webhook（頻道設定 → 整合），把連結貼在這裡。播歌時，檔案裡的封面會上傳到那個頻道，再顯示在你的 Discord 狀態上。", 13, Ui.TEXT2, 0),
                new Widgets.Note("連結不要給別人：有連結的人都能在那個頻道發文。它加密存在這台電腦的 App 設定裡，只有你的 Windows 帳號解得開，不進記錄檔。", 13, Ui.TEXT2, 0), f, wrong));
        if (has) d.leftButton("移除", () -> {
            CoverChannel.setLink(null);
            DiscordPresence.coversChanged();
            toast("已移除連結，不會再上傳封面");
            return true;
        });
        d.button("取消", false, () -> true).button("儲存", true, () -> {
            String link = CoverUpload.link(f.getText());
            if (link == null) {
                wrong.color(Ui.NEG);
                wrong.set("這不是 Discord 的 webhook 連結");
                return false;
            }
            if (!link.equals(CoverChannel.link()) && !CoverChannel.setLink(link)) {
                wrong.color(Ui.NEG);
                wrong.set("Windows 沒辦法加密這個連結，沒有儲存");
                return false;
            }
            DiscordPresence.coversChanged();
            toast("已儲存，下次更新狀態時會上傳封面");
            return true;
        });
        d.show();
    }

    void about() {
        new Dialogs(this, "關於 Florics", Dialogs.column(440, new Widgets.Note(NAME + " for Windows " + Main.VERSION, 16, Ui.TEXT, 0),
                new Widgets.Note("本機音樂播放器，和 Android 版用同一套歌詞引擎與分析。", 13, Ui.TEXT2, 0),
                new Widgets.Note("快速鍵：空白鍵 播放／暫停，← → 前後 5 秒，Ctrl+← → 上一首／下一首，Ctrl+↑ ↓ 音量，Ctrl+M 靜音，Ctrl+F 搜尋，Ctrl+1／2 收合左右欄，F5 重新掃描。", 13, Ui.TEXT2, 0),
                new Widgets.Note("使用 FFmpeg（LGPL 3）解碼、JNA（Apache 2.0）、OpenJDK（GPL 2＋Classpath 例外）、android-json（Apache 2.0）和 OpenCC 字表（Apache 2.0）。授權全文在程式資料夾的 licenses 裡。",
                        12.5f, Ui.TEXT2, 0))).button("完成", true, () -> true).show();
    }
}
