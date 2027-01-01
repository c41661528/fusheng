package tw.colin.shengjing.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.plaf.basic.BasicScrollBarUI;

/** The few controls the window is made of, drawn in the app's own look. */
public final class Widgets {
    private Widgets() {}

    /** Places its children by a function of its size. */
    public static class Box extends JPanel {
        public interface Place {
            void at(int w, int h);
        }

        private final Place place;

        public Box(Place p) {
            place = p;
            setOpaque(false);
            setLayout(new LayoutManager() {
                @Override
                public void addLayoutComponent(String n, Component c) {}

                @Override
                public void removeLayoutComponent(Component c) {}

                @Override
                public Dimension preferredLayoutSize(Container p) {
                    return new Dimension(100, 100);
                }

                @Override
                public Dimension minimumLayoutSize(Container p) {
                    return new Dimension(0, 0);
                }

                @Override
                public void layoutContainer(Container c) {
                    if (c.getWidth() > 0 && c.getHeight() > 0) doPlace(c.getWidth(), c.getHeight());
                }
            });
        }

        protected void doPlace(int w, int h) {
            if (place != null) place.at(w, h);
        }
    }

    /** One line of text, cut off with … when it doesn't fit; the whole of it is in the tooltip then. */
    public static final class Label extends JComponent {
        private String text;
        private int color;
        private final Font font;
        private final double align;

        public Label(String s, float size, boolean bold, int color, double align) {
            text = s;
            font = Ui.font(size, bold);
            this.color = color;
            this.align = align;
        }

        public Label(String s, float size, boolean bold, int color) {
            this(s, size, bold, color, 0);
        }

        public void set(String s) {
            if (s.equals(text)) return;
            text = s;
            getAccessibleContext().setAccessibleName(s);
            tip();
            repaint();
        }

        public void color(int c) {
            if (c == color) return;
            color = c;
            repaint();
        }

        public String text() {
            return text;
        }

        public int textWidth() {
            return getFontMetrics(font).stringWidth(text) + 2;
        }

        @Override
        public void setBounds(int x, int y, int w, int h) {
            super.setBounds(x, y, w, h);
            tip();
        }

        private void tip() {
            boolean cut = getWidth() > 0 && textWidth() > getWidth() + 2;
            String t = cut ? text : null;
            if (!java.util.Objects.equals(t, getToolTipText())) setToolTipText(t);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            g.setFont(font);
            FontMetrics m = g.getFontMetrics();
            Ui.text(g, Ui.clip(m, text, getWidth() + 1), font, color, getWidth() * align, getHeight() / 2.0, align);
        }

        @Override
        public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (accessibleContext == null) accessibleContext = new AccessibleJComponent() {
                @Override
                public javax.accessibility.AccessibleRole getAccessibleRole() {
                    return javax.accessibility.AccessibleRole.LABEL;
                }
            };
            return accessibleContext;
        }
    }

    /** Text over several lines. */
    public static final class Note extends JComponent {
        private String text = "";
        private final float size;
        private final int color;
        private final double align;
        private TextBlock block;

        public Note(String s, float size, int color, double align) {
            text = s;
            this.size = size;
            this.color = color;
            this.align = align;
        }

        public void set(String s) {
            if (s.equals(text)) return;
            text = s;
            block = null;
            repaint();
        }

        private TextBlock block(int w) {
            if (block == null || block.width != w) block = new TextBlock(text, Ui.font(size, false), w, align, 1.1f);
            return block;
        }

        public int heightFor(int w) {
            return Math.round(block(w).height) + 2;
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (!text.isEmpty()) block(getWidth()).draw(Ui.g(g), 0, 0, color, getHeight());
        }
    }

    /** What all buttons share: no Swing look, a hand cursor, works with the keyboard too. */
    private abstract static class Flat extends JButton {
        private boolean byKey;                         // the ring is for those who walk through the buttons with Tab

        Flat(String name, Runnable r) {
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setMargin(new Insets(0, 0, 0, 0));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            getAccessibleContext().setAccessibleName(name);
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "none");          // space plays and pauses, everywhere
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, false), "pressed");
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, true), "released");
            if (r != null) addActionListener(e -> r.run());
            addFocusListener(new java.awt.event.FocusAdapter() {
                @Override
                public void focusGained(java.awt.event.FocusEvent e) {
                    byKey = e.getCause().name().startsWith("TRAVERSAL");
                    repaint();
                }

                @Override
                public void focusLost(java.awt.event.FocusEvent e) {
                    repaint();
                }
            });
        }

        int hover(int c, int over) {
            return getModel().isPressed() ? Ui.mix(over, 0xFFFFFFFF, 0.08f) : getModel().isRollover() ? over : c;
        }

        void focusRing(Graphics2D g, double r) {
            if (!isFocusOwner() || !byKey) return;
            g.setColor(Ui.c(Ui.alpha(Ui.ACCENT_TEXT, 0xA0)));
            g.setStroke(Ui.stroke(1.2f));
            g.draw(new java.awt.geom.RoundRectangle2D.Double(1, 1, getWidth() - 2, getHeight() - 2, r * 2, r * 2));
        }
    }

    public static final class IconButton extends Flat {
        private String icon;
        private int color, fill;
        private final double size;

        public IconButton(String icon, String name, double size, int color, Runnable r) {
            super(name, r);
            this.icon = icon;
            this.size = size;
            this.color = color;
            setToolTipText(name);
        }

        /** On a filled circle. */
        public IconButton fill(int c) {
            fill = c;
            return this;
        }

        public void set(String icon, String name, int color) {
            if (icon.equals(this.icon) && color == this.color && name.equals(getToolTipText())) return;
            this.icon = icon;
            this.color = color;
            setToolTipText(name);
            getAccessibleContext().setAccessibleName(name);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            double d = Math.min(getWidth(), getHeight()), x = (getWidth() - d) / 2, y = (getHeight() - d) / 2;
            if (fill != 0) Ui.round(g, hover(fill, Ui.mix(fill, 0xFFFFFFFF, 0.14f)), x, y, d, d, d / 2);
            else if (getModel().isRollover()) Ui.round(g, 0x18FFFFFF, x, y, d, d, d / 2);
            Icons.draw(g, icon, isEnabled() ? color : Ui.TEXT3, (getWidth() - size) / 2, (getHeight() - size) / 2, size);
            focusRing(g, d / 2);
        }
    }

    public static final class TextButton extends Flat {
        private String text;
        private final boolean filled;
        private final Font font = Ui.font(13, false);

        public TextButton(String s, boolean filled, Runnable r) {
            super(s, r);
            text = s;
            this.filled = filled;
        }

        public void set(String s) {
            if (s.equals(text)) return;
            text = s;
            getAccessibleContext().setAccessibleName(s);
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(getFontMetrics(font).stringWidth(text) + 34, 34);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            int c = filled ? Ui.ACCENT : Ui.CARD_HI;
            int on = filled ? Ui.onColor(Ui.ACCENT) : Ui.TEXT;
            Ui.round(g, isEnabled() ? hover(c, Ui.mix(c, 0xFFFFFFFF, 0.1f)) : Ui.CARD, 0, 0, getWidth(), getHeight(), getHeight() / 2.0);
            g.setFont(font);
            Ui.text(g, Ui.clip(g.getFontMetrics(), text, getWidth() - 12), font, isEnabled() ? on : Ui.TEXT3, getWidth() / 2.0, getHeight() / 2.0, 0.5);
            focusRing(g, getHeight() / 2.0);
        }
    }

    /** One of several, side by side. */
    public static final class Segmented extends JComponent {
        private final String[] names;
        private int selected;
        private int over = -1;
        private final boolean graph;
        private final Font font;
        private IntConsumer onSelect = i -> {};

        public Segmented(boolean graph, float size, String... names) {
            this.names = names;
            this.graph = graph;
            font = Ui.font(size, false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter m = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    int i = at(e.getX());
                    if (i == selected) return;
                    select(i);
                    onSelect.accept(i);
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    over = at(e.getX());
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    over = -1;
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
        }

        public Segmented on(IntConsumer c) {
            onSelect = c;
            return this;
        }

        public int selected() {
            return selected;
        }

        public void select(int i) {
            selected = Math.max(0, Math.min(names.length - 1, i));
            repaint();
        }

        private int at(int x) {
            return Math.max(0, Math.min(names.length - 1, x * names.length / Math.max(1, getWidth())));
        }

        public int wide() {
            int w = 0;
            for (String s : names) w = Math.max(w, getFontMetrics(font).stringWidth(s));
            return (w + 24) * names.length;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            double h = getHeight(), cw = getWidth() / (double) names.length;
            Ui.round(g, Ui.CARD, 0, 0, getWidth(), h, h / 2);
            int sel = graph ? Ui.GRAPH_DIM : Ui.ACCENT_DIM;
            Ui.round(g, sel, selected * cw + 2, 2, cw - 4, h - 4, h / 2 - 2);
            for (int i = 0; i < names.length; i++)
                Ui.text(g, names[i], font, i == selected ? Ui.onColor(sel) : i == over ? Ui.TEXT : Ui.TEXT2, (i + 0.5) * cw, h / 2, 0.5);
        }
    }

    /** A thin line with a knob: the song's progress, the volume. */
    public static final class Slider extends JComponent {
        private double value;
        private double drag = -1;
        private boolean over;
        private final boolean live;
        private final DoubleConsumer onSet;
        private java.util.function.DoubleFunction<String> hint;
        private int hoverX;

        /** live: reports while it is dragged, otherwise only when let go. */
        public Slider(boolean live, DoubleConsumer onSet) {
            this.live = live;
            this.onSet = onSet;
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter m = new MouseAdapter() {
                private void to(MouseEvent e) {
                    drag = Math.max(0, Math.min(1, (e.getX() - 7.0) / Math.max(1, getWidth() - 14)));
                    if (live) onSet.accept(drag);
                    repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    if (isEnabled() && e.getButton() == MouseEvent.BUTTON1) to(e);
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    if (drag >= 0) to(e);
                    mouseMoved(e);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    if (drag < 0) return;
                    value = drag;
                    drag = -1;
                    if (!live) onSet.accept(value);
                    repaint();
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    hoverX = e.getX();
                    if (hint != null) setToolTipText(hint.apply(Math.max(0, Math.min(1, (hoverX - 7.0) / Math.max(1, getWidth() - 14)))));
                }

                @Override
                public void mouseEntered(MouseEvent e) {
                    over = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    over = false;
                    repaint();
                }
            };
            addMouseListener(m);
            addMouseMotionListener(m);
            addMouseWheelListener(e -> {
                if (live) onSet.accept(Math.max(0, Math.min(1, value - e.getPreciseWheelRotation() * 0.03)));
            });
        }

        public Slider hint(java.util.function.DoubleFunction<String> h) {
            hint = h;
            return this;
        }

        public void set(double v) {
            if (drag >= 0 || getWidth() > 0 && Math.abs(v - value) * getWidth() < 0.25 && v != 0 && v != 1 || v == value) return;
            value = v;
            repaint();
        }

        /** Where the knob is being dragged to, or -1. */
        public double dragging() {
            return drag;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            double v = drag >= 0 ? drag : value, w = getWidth() - 14, y = getHeight() / 2.0, t = over || drag >= 0 ? 5 : 4;
            Ui.round(g, 0x30FFFFFF, 7, y - t / 2, w, t, t / 2);
            if (!isEnabled()) return;
            Ui.round(g, Ui.ACCENT_TEXT, 7, y - t / 2, w * v, t, t / 2);
            double r = over || drag >= 0 ? 7 : 5;
            Ui.round(g, Ui.ACCENT_TEXT, 7 + w * v - r, y - r, 2 * r, 2 * r, r);
        }
    }

    /** A number under its name. */
    public static final class Stat extends JComponent {
        private String name, value = "—";

        public Stat(String name) {
            this.name = name;
        }

        public void set(String n, String v) {
            if (n.equals(name) && v.equals(value)) return;
            name = n;
            value = v;
            repaint();
        }

        public void set(String v) {
            set(name, v);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Ui.g(g0);
            Font small = Ui.font(11.5f, false);
            g.setFont(small);
            Ui.text(g, Ui.clip(g.getFontMetrics(), name, getWidth()), small, Ui.TEXT2, 0, 8, 0);
            float s = 17;
            while (s > 11 && getFontMetrics(Ui.font(s, true)).stringWidth(value) > getWidth()) s--;
            g.setFont(Ui.font(s, true));
            Ui.text(g, Ui.clip(g.getFontMetrics(), value, getWidth()), Ui.font(s, true), Ui.GRAPH_LIGHT, 0, 28, 0);
        }
    }

    public static JScrollPane scroll(Component c) {
        JScrollPane s = new JScrollPane(c, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        s.setBorder(null);
        s.setOpaque(false);
        s.getViewport().setOpaque(false);
        JScrollBar b = s.getVerticalScrollBar();
        b.setUI(new ThinBar());
        b.setOpaque(false);
        b.setPreferredSize(new Dimension(11, 0));
        b.setUnitIncrement(24);
        return s;
    }

    private static final class ThinBar extends BasicScrollBarUI {
        private JButton none() {
            JButton b = new JButton();
            b.setPreferredSize(new Dimension(0, 0));
            b.setFocusable(false);
            return b;
        }

        @Override
        protected JButton createDecreaseButton(int o) {
            return none();
        }

        @Override
        protected JButton createIncreaseButton(int o) {
            return none();
        }

        @Override
        protected Dimension getMinimumThumbSize() {
            return new Dimension(8, 36);
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle r) {}

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty()) return;
            Ui.round(Ui.g(g), isDragging || isThumbRollover() ? 0x70FFFFFF : 0x38FFFFFF, r.x + 2, r.y + 2, r.width - 5, r.height - 4, (r.width - 5) / 2.0);
        }
    }

    /** A key for the whole window. */
    public static void key(JComponent root, KeyStroke k, Runnable r) {
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(k, k.toString());
        root.getActionMap().put(k.toString(), new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                r.run();
            }
        });
    }
}
