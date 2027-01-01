package tw.colin.shengjing;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

import javax.swing.AbstractListModel;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import tw.colin.shengjing.ui.Dialogs;
import tw.colin.shengjing.ui.Icons;
import tw.colin.shengjing.ui.Menu;
import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.ui.Widgets;

/** The left column: albums, folders, all songs, the queue, and search. */
final class LibraryPane extends Widgets.Box {
    private static final int ALBUMS = 0, FOLDERS = 1, SONGS = 2, QUEUE = 3;
    private static final String[] SORT_NAMES = {"依歌名", "依歌手", "依專輯順序", "依檔案名稱", "依加入時間"};
    private static final int[] SORT_MODES = {Library.SORT_TITLE, Library.SORT_ARTIST, Library.SORT_ALBUM, Library.SORT_FILE, Library.SORT_ADDED};

    private final MainWindow host;
    private final Player player;
    private final Widgets.Label title = new Widgets.Label("音樂庫", 20, true, Ui.TEXT), count = new Widgets.Label("", 12, false, Ui.TEXT2);
    private final Widgets.IconButton back, more, sortBtn, clear;
    private final Widgets.Segmented modes = new Widgets.Segmented(false, 12.5f, "專輯", "資料夾", "歌曲", "佇列");
    private final JTextField search = Dialogs.field("");
    private final Widgets.Box searchBox;
    private final Model model = new Model();
    private final JList<Object> list;
    private final JScrollPane scroll;
    private final Widgets.Note empty = new Widgets.Note("", 13.5f, Ui.TEXT2, 0.5);
    private final Widgets.TextButton choose, playAll, mixAll;
    private final Widgets.Box groupHead;

    private List<Library.Group> albums = new ArrayList<>(), folders = new ArrayList<>();
    private List<Song> groupedFrom;
    private Library.Group open;
    private Point before = new Point();
    private int over = -1;
    private long markId = -1;

    /** Shows a ready-made list, so that JList isn't told about every row. */
    private static final class Model extends AbstractListModel<Object> {
        private List<?> items = new ArrayList<>();

        void set(List<?> l) {
            int old = items.size();
            items = new ArrayList<>();
            if (old > 0) fireIntervalRemoved(this, 0, old - 1);
            items = l;
            if (!l.isEmpty()) fireIntervalAdded(this, 0, l.size() - 1);
        }

        @Override
        public int getSize() {
            return items.size();
        }

        @Override
        public Object getElementAt(int i) {
            return i < items.size() ? items.get(i) : null;
        }
    }

    LibraryPane(MainWindow host) {
        super(null);
        this.host = host;
        player = host.player;
        back = new Widgets.IconButton("back", "返回", 20, Ui.TEXT, this::closeGroup);
        more = new Widgets.IconButton("more", "更多", 20, Ui.TEXT, this::moreMenu);
        sortBtn = new Widgets.IconButton("sort", "排序", 17, Ui.TEXT2, this::sortMenu);
        clear = new Widgets.IconButton("close", "清除搜尋", 14, Ui.TEXT2, () -> search.setText(""));
        choose = new Widgets.TextButton("選擇音樂資料夾", true, host::addFolder);
        playAll = new Widgets.TextButton("播放全部", true, () -> player.playList(open.songs, 0));
        mixAll = new Widgets.TextButton("隨機播放", false, () -> player.shuffleAll(open.songs));

        search.setBorder(BorderFactory.createEmptyBorder());
        search.setOpaque(false);
        search.getAccessibleContext().setAccessibleName("搜尋歌名、歌手、專輯");
        searchBox = new Widgets.Box((w, h) -> {
            search.setBounds(36, 0, w - 68, h);
            clear.setBounds(w - 32, (h - 26) / 2, 26, 26);
        }) {
            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = Ui.g(g0);
                Ui.round(g, Ui.CARD, 0, 0, getWidth(), getHeight(), getHeight() / 2.0);
                Icons.draw(g, "search", Ui.TEXT2, 12, (getHeight() - 16) / 2.0, 16);
                if (search.getText().isEmpty()) {
                    Font f = Ui.font(13, false);
                    g.setFont(f);
                    Ui.text(g, Ui.clip(g.getFontMetrics(), "搜尋歌名、歌手、專輯", getWidth() - 50), f, Ui.TEXT3, 37, getHeight() / 2.0, 0);
                }
            }
        };
        searchBox.add(search);
        searchBox.add(clear);
        clear.setVisible(false);
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                typed();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                typed();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {}
        });
        search.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    search.setText("");
                    list.requestFocusInWindow();
                } else if (e.getKeyCode() == KeyEvent.VK_DOWN && model.getSize() > 0) {
                    list.requestFocusInWindow();
                    list.setSelectedIndex(0);
                }
            }
        });

        list = new JList<Object>(model) {
            @Override
            public boolean getScrollableTracksViewportWidth() {
                return true;
            }
        };
        list.setOpaque(false);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new Cell());
        list.getAccessibleContext().setAccessibleName("歌曲清單");
        list.getInputMap().put(javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "none");
        list.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ENTER) activate(list.getSelectedIndex());
                else if (e.getKeyCode() == KeyEvent.VK_BACK_SPACE) closeGroup();
                else if (e.getKeyCode() == KeyEvent.VK_DELETE && mode() == QUEUE && !searching()) player.removeFromQueue(list.getSelectedIndex());
            }
        });
        MouseAdapter m = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                int i = at(e.getPoint());
                if (i < 0) {
                    list.clearSelection();
                    return;
                }
                if (SwingUtilities.isRightMouseButton(e)) {
                    list.setSelectedIndex(i);
                    itemMenu(i, e.getX(), e.getY());
                } else if (e.getButton() == MouseEvent.BUTTON1 && e.getClickCount() == 2 && model.getElementAt(i) instanceof Song) activate(i);
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                int i = at(e.getPoint());
                if (i >= 0 && e.getButton() == MouseEvent.BUTTON1 && model.getElementAt(i) instanceof Library.Group) activate(i);
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                hover(at(e.getPoint()));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hover(-1);
            }
        };
        list.addMouseListener(m);
        list.addMouseMotionListener(m);
        scroll = Widgets.scroll(list);

        groupHead = new Widgets.Box((w, h) -> {
            int y = h - 42, bw = Math.min(120, (w - 8) / 2);
            playAll.setBounds(0, y, bw, 32);
            mixAll.setBounds(bw + 8, y, bw, 32);
        }) {
            @Override
            protected void paintComponent(Graphics g0) {
                if (open == null) return;
                Graphics2D g = Ui.g(g0);
                Ui.cover(g, art(open, this), 0, 2, 68, 68, 8);
                int w = getWidth() - 80;
                line(g, open.title, Ui.font(15.5f, true), Ui.TEXT, 80, 16, w);
                line(g, open.detail, Ui.font(12.5f, false), Ui.TEXT2, 80, 38, w);
                line(g, open.summary(), Ui.font(12, false), Ui.TEXT2, 80, 57, w);
            }
        };
        groupHead.add(playAll);
        groupHead.add(mixAll);

        modes.select(Settings.get().get(Settings.LIB_MODE, ALBUMS));
        modes.on(i -> {
            Settings.get().put(Settings.LIB_MODE, i);
            open = null;
            if (searching()) search.setText("");
            fill(true);
        });
        for (Component c : new Component[]{title, back, more, searchBox, modes, count, sortBtn, groupHead, scroll, empty, choose}) add(c);
        refresh();
    }

    private int mode() {
        return modes.selected();
    }

    private boolean searching() {
        return !search.getText().trim().isEmpty();
    }

    void focusSearch() {
        search.requestFocusInWindow();
        search.selectAll();
    }

    private void typed() {
        clear.setVisible(!search.getText().isEmpty());
        searchBox.repaint();
        fill(true);
    }

    // ------------------------------------------------------------------ what is shown

    void refresh() {
        if (player.library() != groupedFrom) {
            groupedFrom = player.library();
            albums = Library.byAlbum(groupedFrom);
            folders = Library.byFolder(groupedFrom);
            if (open != null) {
                Library.Group was = open;
                open = null;
                for (Library.Group g : mode() == FOLDERS ? folders : albums) if (g.key.equals(was.key)) open = g;
            }
            fill(false);
        } else labels();
    }

    /** The playing song or the queue changed. */
    void refreshMarks() {
        Song s = player.current();
        long id = s == null ? -1 : s.id;
        if (mode() == QUEUE && !searching() && (model.items.size() != player.queue().size() || id != markId || !model.items.equals(player.queue()))) fill(false);
        markId = id;
        list.repaint();
    }

    private void fill(boolean top) {
        List<?> items;
        if (searching()) {
            String q = search.getText().trim();
            List<Song> hits = new ArrayList<>();
            for (Song s : player.library()) if (Library.matches(s, q)) hits.add(s);
            items = hits;
        } else if (open != null) items = open.songs;
        else items = mode() == ALBUMS ? albums : mode() == FOLDERS ? folders : mode() == SONGS ? player.library() : new ArrayList<>(player.queue());
        Point keep = scroll.getViewport().getViewPosition();
        over = -1;
        shape();
        model.set(items);
        labels();
        revalidate();
        repaint();
        SwingUtilities.invokeLater(() -> {
            if (mode() == QUEUE && !searching() && player.queueIndex() >= 0 && top) {
                Rectangle r = list.getCellBounds(player.queueIndex(), player.queueIndex());
                if (r != null) {
                    r.y -= 100;
                    r.height += 300;
                    list.scrollRectToVisible(r);
                }
            } else scroll.getViewport().setViewPosition(top ? new Point() : keep);
        });
    }

    private boolean wall() {
        return mode() == ALBUMS && open == null && !searching();
    }

    /** Covers side by side for the albums, otherwise one row per line. */
    private void shape() {
        int w = Math.max(120, scroll.getWidth() - 11);
        if (wall()) {
            int n = Math.max(2, w / 150), cw = w / n;
            list.setLayoutOrientation(JList.HORIZONTAL_WRAP);
            list.setVisibleRowCount(-1);
            list.setFixedCellWidth(cw);
            list.setFixedCellHeight(cw + 38);
        } else {
            list.setLayoutOrientation(JList.VERTICAL);
            list.setFixedCellWidth(w);
            list.setFixedCellHeight(54);
        }
    }

    private void labels() {
        int all = player.library().size();
        boolean none = model.getSize() == 0;
        String c, msg = "";
        if (player.scanning() && !player.scanText().isEmpty()) c = player.scanText();
        else if (searching()) c = "找到 " + model.getSize() + " 首";
        else if (mode() == ALBUMS) c = albums.size() + " 張專輯 · " + all + " 首";
        else if (mode() == FOLDERS) c = folders.size() + " 個資料夾 · " + all + " 首";
        else if (mode() == SONGS) c = all + " 首 · " + SORT_NAMES[sortIndex()];
        else c = player.queue().size() + " 首";
        boolean noFolders = player.folders().isEmpty();
        if (none) {
            if (searching()) msg = "沒有符合「" + search.getText().trim() + "」的歌曲";
            else if (noFolders) msg = "選一個放音樂的資料夾，\n裡面的歌就會列在這裡。\nFlorics 只會讀取，不會更動檔案。";
            else if (mode() == QUEUE) msg = "佇列是空的";
            else msg = player.scanning() ? "正在掃描音樂…" : "選的資料夾裡沒有找到音樂檔";
        }
        count.set(noFolders && none ? "" : c);
        empty.set(msg);
        empty.setVisible(none);
        choose.setVisible(none && !searching() && mode() != QUEUE && !player.scanning() || none && noFolders && !searching());
        title.set(open == null ? "音樂庫" : mode() == FOLDERS ? "資料夾" : "專輯");
        back.setVisible(open != null);
        groupHead.setVisible(open != null && !searching());
        count.setVisible(!groupHead.isVisible());
        sortBtn.setVisible(mode() == SONGS && open == null && !searching());
    }

    private int sortIndex() {
        for (int i = 0; i < SORT_MODES.length; i++) if (SORT_MODES[i] == player.sortMode()) return i;
        return 0;
    }

    @Override
    protected void doPlace(int w, int h) {
        int x = 16, iw = w - 32, y = 10;
        boolean b = back.isVisible();
        back.setBounds(x - 6, y + 1, 34, 34);
        title.setBounds(b ? x + 32 : x, y, iw - (b ? 74 : 40), 36);
        more.setBounds(w - 46, y + 1, 34, 34);
        y += 44;
        searchBox.setBounds(x, y, iw, 34);
        y += 42;
        modes.setBounds(x, y, iw, 30);
        y += 36;
        if (groupHead.isVisible()) {
            y += 4;
            groupHead.setBounds(x, y, iw, 122);
            y += 122;
        } else {
            count.setBounds(x, y, iw - 34, 24);
            sortBtn.setBounds(w - 44, y - 2, 28, 28);
            y += 28;
        }
        scroll.setBounds(8, y, w - 9, Math.max(0, h - y));
        int eh = empty.heightFor(iw);
        empty.setBounds(x, y + 50, iw, eh);
        Dimension d = choose.getPreferredSize();
        choose.setBounds((w - d.width) / 2, y + 64 + eh, d.width, 36);
        shape();
    }

    // ------------------------------------------------------------------ actions

    private int at(Point p) {
        int i = list.locationToIndex(p);
        Rectangle r = i < 0 ? null : list.getCellBounds(i, i);
        return r != null && r.contains(p) ? i : -1;
    }

    private void hover(int i) {
        if (i == over) return;
        over = i;
        list.repaint();
    }

    private void activate(int i) {
        Object o = i < 0 ? null : model.getElementAt(i);
        if (o instanceof Library.Group) openGroup((Library.Group) o);
        else if (o instanceof Song) {
            if (mode() == QUEUE && !searching()) player.playAt(i);
            else player.playList(songs(), i);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Song> songs() {
        return (List<Song>) model.items;
    }

    private void openGroup(Library.Group g) {
        before = scroll.getViewport().getViewPosition();
        open = g;
        fill(true);
    }

    private void closeGroup() {
        if (open == null) return;
        open = null;
        fill(false);
        Point p = before;
        SwingUtilities.invokeLater(() -> SwingUtilities.invokeLater(() -> scroll.getViewport().setViewPosition(p)));
    }

    void goTo(Song s, boolean folder) {
        modes.select(folder ? FOLDERS : ALBUMS);
        Settings.get().put(Settings.LIB_MODE, mode());
        search.setText("");
        for (Library.Group g : folder ? folders : albums) if (g.contains(s)) {
            open = g;
            fill(true);
            int i = g.songs.indexOf(s);
            SwingUtilities.invokeLater(() -> {
                list.setSelectedIndex(i);
                list.ensureIndexIsVisible(i);
            });
            return;
        }
    }

    private void itemMenu(int i, int x, int y) {
        Object o = model.getElementAt(i);
        Menu m = new Menu(280);
        if (o instanceof Library.Group) {
            List<Song> l = ((Library.Group) o).songs;
            m.item("play", "播放全部", () -> player.playList(l, 0)).item("shuffle", "隨機播放", () -> player.shuffleAll(l))
                    .item("plus", "加入佇列", () -> player.enqueue(l, false));
        } else {
            Song s = (Song) o;
            m.item("play", "播放這首", () -> activate(i)).item("next", "接著播放", () -> player.enqueue(List.of(s), true))
                    .item("plus", "加入佇列", () -> player.enqueue(List.of(s), false));
            if (mode() == QUEUE && !searching() && i != player.queueIndex()) m.item("close", "從佇列移除", () -> player.removeFromQueue(i));
            m.line().item("info", "歌曲資訊", () -> TrackInfoDialog.show(host, s));
            if (!s.album.isEmpty()) m.item("album", "前往專輯", s.album, () -> goTo(s, false));
            m.item("folder", "前往資料夾", s.folder, () -> goTo(s, true));
            m.item("search", "在檔案總管中顯示", () -> tw.colin.shengjing.win.Shell.reveal(s.path));
        }
        m.at(list, x, y);
    }

    private void moreMenu() {
        List<Song> l = open != null ? open.songs : player.library();
        Menu m = new Menu(280);
        if (!l.isEmpty()) m.item("shuffle", open == null ? "隨機播放全部" : mode() == FOLDERS ? "隨機播放這個資料夾" : "隨機播放這張專輯", () -> player.shuffleAll(l));
        m.item("sort", "全部歌曲的排序", SORT_NAMES[sortIndex()], this::sortMenu);
        m.item("folder", "音樂資料夾", player.folders().size() + " 個資料夾", host::foldersDialog);
        m.item("refresh", "重新掃描音樂", () -> {
            player.rescan();
            host.toast("重新掃描中…");
        });
        m.line().item("palette", "顏色設定", () -> ColorDialog.show(host));
        m.item("info", "關於 Florics", host::about);
        m.below(more, false);
    }

    private void sortMenu() {
        Menu m = new Menu(220);
        for (int i = 0; i < SORT_MODES.length; i++) {
            int k = i;
            m.check(SORT_NAMES[i], null, i == sortIndex(), () -> player.setSort(SORT_MODES[k]));
        }
        m.below(sortBtn.isVisible() ? sortBtn : more, sortBtn.isVisible());
    }

    // ------------------------------------------------------------------ drawing

    private static java.awt.image.BufferedImage art(Library.Group g, Component c) {
        for (int i = 0; i < g.songs.size() && i < 50; i++) if (g.songs.get(i).hasArt) return Covers.thumb(g.songs.get(i), c::repaint);
        return Covers.thumb(g.songs.get(0), c::repaint);
    }

    private static void line(Graphics2D g, String s, Font f, int color, double x, double y, int w) {
        g.setFont(f);
        Ui.text(g, Ui.clip(g.getFontMetrics(), s, w), f, color, x, y, 0);
    }

    private final class Cell extends JComponent implements ListCellRenderer<Object> {
        private Object item;
        private int index;
        private boolean selected;

        @Override
        public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean focus) {
            item = v;
            index = i;
            selected = sel;
            String name = v instanceof Song ? ((Song) v).title + "，" + ((Song) v).subtitle() : v instanceof Library.Group ? ((Library.Group) v).title : "";
            getAccessibleContext().setAccessibleName(name);
            return this;
        }

        @Override
        public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null) accessibleContext = new AccessibleJComponent() {};
            return accessibleContext;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            int w = getWidth(), h = getHeight();
            Song cur = player.current();
            if (item instanceof Library.Group && wall()) {
                Library.Group a = (Library.Group) item;
                if (selected || index == over) Ui.round(g, index == over ? 0x14FFFFFF : 0x0CFFFFFF, 2, 1, w - 4, h - 4, 10);
                Ui.cover(g, art(a, list), 8, 7, w - 16, w - 16, 8);
                line(g, a.title, Ui.font(13, true), a.contains(cur) ? Ui.ACCENT_TEXT : Ui.TEXT, 9, w + 2, w - 18);
                line(g, a.subtitle, Ui.font(11.5f, false), Ui.TEXT2, 9, w + 20, w - 18);
                return;
            }
            boolean queue = mode() == QUEUE && !searching();
            boolean playing = item instanceof Song ? cur != null && cur.id == ((Song) item).id && (!queue || index == player.queueIndex())
                    : ((Library.Group) item).contains(cur);
            if (playing && item instanceof Song) Ui.round(g, Ui.SEL_BG, 2, 1, w - 4, h - 2, 9);
            else if (selected || index == over) Ui.round(g, index == over ? 0x14FFFFFF : 0x0CFFFFFF, 2, 1, w - 4, h - 2, 9);
            int x = 8;
            boolean numbered = open != null && mode() == ALBUMS && !searching();
            if (numbered) {
                int n = ((Song) item).track % 1000;
                Ui.text(g, n > 0 ? String.valueOf(n) : "–", Ui.font(13, false), playing ? Ui.ACCENT_TEXT : Ui.TEXT2, 22, h / 2.0, 0.5);
                x = 42;
            } else {
                Ui.cover(g, item instanceof Song ? Covers.thumb((Song) item, list::repaint) : art((Library.Group) item, list), x, 7, 40, 40, 6);
                x = 58;
            }
            int right = w - 10;
            if (item instanceof Song) {
                Song s = (Song) item;
                Font f = Ui.font(11.5f, false);
                String t = Ui.time(s.durationMs);
                Ui.text(g, t, f, Ui.TEXT2, right, h / 2.0, 1);
                right -= getFontMetrics(f).stringWidth(t) + 10;
                line(g, s.title, Ui.font(13.5f, playing), playing ? Ui.ACCENT_TEXT : Ui.TEXT, x, h / 2.0 - 9, right - x);
                String sub = player.sortMode() == Library.SORT_FILE && mode() == SONGS ? s.fileName
                        : player.sortMode() == Library.SORT_ALBUM && mode() == SONGS && !s.album.isEmpty() ? s.album + (s.artist.isEmpty() ? "" : " · " + s.artist) : s.subtitle();
                line(g, sub, Ui.font(12, false), Ui.TEXT2, x, h / 2.0 + 10, right - x);
            } else {
                Library.Group gr = (Library.Group) item;
                line(g, gr.title, Ui.font(13.5f, false), playing ? Ui.ACCENT_TEXT : Ui.TEXT, x, h / 2.0 - 9, right - x);
                line(g, gr.subtitle, Ui.font(12, false), Ui.TEXT2, x, h / 2.0 + 10, right - x);
            }
        }
    }
}
