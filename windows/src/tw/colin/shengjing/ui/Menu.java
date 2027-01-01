package tw.colin.shengjing.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Toolkit;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;

/** A dark popup menu whose items may have an icon, a second line and a tick. */
public final class Menu {
    private final JPopupMenu menu = new JPopupMenu();
    private final int width;

    public Menu(int width) {
        this.width = width;
        menu.setBackground(Ui.c(Ui.CARD));
        menu.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Ui.c(Ui.BORDER)), BorderFactory.createEmptyBorder(6, 0, 6, 0)));
    }

    public Menu item(String icon, String text, String detail, Runnable r) {
        return add(icon, text, detail, null, r);
    }

    public Menu item(String icon, String text, Runnable r) {
        return add(icon, text, null, null, r);
    }

    /** With a tick in front when on. */
    public Menu check(String text, String detail, boolean on, Runnable r) {
        return add(on ? "check" : null, text, detail, on, r);
    }

    public Menu line() {
        JPanel p = new JPanel();
        p.setBackground(Ui.c(Ui.BORDER));
        p.setPreferredSize(new Dimension(1, 1));
        p.setMaximumSize(new Dimension(4000, 1));
        menu.add(javax.swing.Box.createVerticalStrut(5));
        menu.add(p);
        menu.add(javax.swing.Box.createVerticalStrut(5));
        return this;
    }

    public Menu title(String s) {
        Widgets.Label l = new Widgets.Label(s, 12, false, Ui.TEXT2);
        l.setBorder(null);
        JPanel p = new Widgets.Box((w, h) -> l.setBounds(16, 0, w - 24, h));
        p.add(l);
        p.setPreferredSize(new Dimension(width, 28));
        menu.add(p);
        return this;
    }

    public Menu add(JComponent c) {
        menu.add(c);
        return this;
    }

    private Menu add(String icon, String text, String detail, Boolean checked, Runnable r) {
        JMenuItem i = new JMenuItem() {
            private TextBlock sub;

            private TextBlock sub() {
                if (sub == null && detail != null && !detail.isEmpty()) sub = new TextBlock(detail, Ui.font(12, false), width - 62, 0, 1.08f);
                return sub;
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(width, sub() == null ? 34 : 38 + Math.round(sub().height));
            }

            @Override
            protected void paintComponent(Graphics g0) {
                Graphics2D g = Ui.g(g0);
                g.setColor(Ui.c(isArmed() ? Ui.mix(Ui.CARD, 0xFFFFFFFF, 0.08f) : Ui.CARD));
                g.fillRect(0, 0, getWidth(), getHeight());
                if (icon != null) Icons.draw(g, icon, checked != null ? Ui.ACCENT_TEXT : Ui.TEXT2, 14, 8, 18);
                java.awt.Font f = Ui.font(13.5f, false);
                g.setFont(f);
                Ui.text(g, Ui.clip(g.getFontMetrics(), text, getWidth() - 58), f, Ui.TEXT, 44, 17, 0);
                if (sub() != null) sub().draw(g, 44, 31, Ui.TEXT2, 400);
            }
        };
        i.setBorder(null);
        i.setOpaque(true);
        i.getAccessibleContext().setAccessibleName(text);
        i.addActionListener(e -> r.run());
        menu.add(i);
        return this;
    }

    /** Below the component, or above it where there is no room. */
    public void below(Component c, boolean alignRight) {
        Dimension d = menu.getPreferredSize();
        Point at = c.getLocationOnScreen();
        int screen = Toolkit.getDefaultToolkit().getScreenSize().height + 0;
        boolean up = at.y >= 0 && at.y < screen && at.y + c.getHeight() + d.height > screen - 40 && at.y > d.height;
        menu.show(c, alignRight ? c.getWidth() - d.width : 0, up ? -d.height - 4 : c.getHeight() + 4);
    }

    public void at(Component c, int x, int y) {
        menu.show(c, x, y);
    }
}
