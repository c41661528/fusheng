package tw.colin.shengjing;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import javax.swing.JComponent;
import javax.swing.JScrollPane;

import tw.colin.floatlyrics.core.Candidate;
import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.ui.Widgets;

/** The songs a lyrics search found; a click takes one. */
final class SearchResults extends JComponent {
    private static final int ROW = 50;
    private List<Candidate> list = new ArrayList<>();
    private String message = "按「搜尋」列出各來源的結果";
    private int over = -1;
    Consumer<Candidate> onPick = c -> {};

    SearchResults() {
        MouseAdapter m = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                over = e.getY() / ROW;
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                over = -1;
                repaint();
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                int i = e.getY() / ROW;
                if (i < list.size()) onPick.accept(list.get(i));
            }
        };
        addMouseListener(m);
        addMouseMotionListener(m);
    }

    JScrollPane view() {
        JScrollPane s = Widgets.scroll(this);
        s.setPreferredSize(new Dimension(440, 300));
        return s;
    }

    void message(String s) {
        list = new ArrayList<>();
        message = s;
        changed();
    }

    void show(List<Candidate> l) {
        list = l.subList(0, Math.min(20, l.size()));
        changed();
    }

    private void changed() {
        setPreferredSize(new Dimension(100, list.size() * ROW));
        revalidate();
        repaint();
        Component p = getParent();
        if (p != null) p.repaint();
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = Ui.g(g0);
        Font a = Ui.font(13.5f, false), b = Ui.font(12, false);
        if (list.isEmpty()) Ui.text(g, message, a, Ui.TEXT2, getWidth() / 2.0, 60, 0.5);
        for (int i = 0; i < list.size(); i++) {
            Candidate c = list.get(i);
            if (i == over) Ui.round(g, 0x14FFFFFF, 0, i * ROW + 1, getWidth(), ROW - 2, 8);
            g.setFont(a);
            Ui.text(g, Ui.clip(g.getFontMetrics(), c.artist.isEmpty() ? c.title : c.title + " — " + c.artist, getWidth() - 20), a, Ui.TEXT, 10, i * ROW + 16, 0);
            g.setFont(b);
            Ui.text(g, Ui.clip(g.getFontMetrics(), LyricsPane.describe(c), getWidth() - 20), b, Ui.TEXT2, 10, i * ROW + 35, 0);
        }
    }
}
