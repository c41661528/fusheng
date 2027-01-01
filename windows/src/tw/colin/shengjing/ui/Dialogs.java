package tw.colin.shengjing.ui;

import java.awt.BorderLayout;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.KeyEvent;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;

import tw.colin.shengjing.win.Shell;

/** Dark dialogs: a heading, something in the middle, buttons at the bottom right. */
public final class Dialogs {
    public final JDialog dialog;
    private final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    private final JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));

    public Dialogs(Window owner, String title, JComponent body) {
        dialog = new JDialog(owner, title, Dialog.ModalityType.APPLICATION_MODAL);
        JPanel p = new JPanel(new BorderLayout(0, 16));
        p.setBackground(Ui.c(Ui.PANEL));
        p.setBorder(BorderFactory.createEmptyBorder(18, 22, 18, 22));
        p.add(body, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout());
        south.setOpaque(false);
        buttons.setOpaque(false);
        left.setOpaque(false);
        south.add(left, BorderLayout.WEST);
        south.add(buttons, BorderLayout.EAST);
        p.add(south, BorderLayout.SOUTH);
        dialog.setContentPane(p);
        Widgets.key(p, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), this::close);
    }

    /** r returns true to close the dialog. */
    public Dialogs button(String text, boolean main, java.util.function.BooleanSupplier r) {
        Widgets.TextButton b = new Widgets.TextButton(text, main, () -> {
            if (r.getAsBoolean()) close();
        });
        buttons.add(b);
        return this;
    }

    public Dialogs leftButton(String text, java.util.function.BooleanSupplier r) {
        left.add(new Widgets.TextButton(text, false, () -> {
            if (r.getAsBoolean()) close();
        }));
        return this;
    }

    public void close() {
        dialog.dispose();
    }

    public void show() {
        dialog.pack();
        dialog.setMinimumSize(new Dimension(360, 160));
        dialog.setLocationRelativeTo(dialog.getOwner());
        Shell.darkTitle(dialog, Ui.PANEL);
        dialog.setVisible(true);
    }

    public static JTextField field(String text) {
        JTextField f = new JTextField(text);
        f.setFont(Ui.font(14, false));
        smooth(f);
        f.setBackground(Ui.c(Ui.CARD));
        f.setForeground(Ui.c(Ui.TEXT));
        f.setCaretColor(Ui.c(Ui.TEXT));
        f.setSelectionColor(Ui.c(Ui.ACCENT_DIM));
        f.setSelectedTextColor(Ui.c(Ui.onColor(Ui.ACCENT_DIM)));
        f.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Ui.c(Ui.BORDER)), BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        return f;
    }

    /** Smooth letters in the text parts that Swing draws by itself. */
    public static void smooth(JComponent c) {
        c.putClientProperty(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        c.putClientProperty(java.awt.RenderingHints.KEY_FRACTIONALMETRICS, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);
    }

    /** Things under each other, each as wide as the dialog. */
    public static JPanel column(int width, JComponent... parts) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new javax.swing.BoxLayout(p, javax.swing.BoxLayout.Y_AXIS));
        for (JComponent c : parts) {
            if (p.getComponentCount() > 0) p.add(Box.createVerticalStrut(10));
            if (c instanceof Widgets.Note) c.setPreferredSize(new Dimension(width, ((Widgets.Note) c).heightFor(width)));
            else c.setPreferredSize(new Dimension(width, c.getPreferredSize().height));
            c.setMaximumSize(c.getPreferredSize());
            c.setAlignmentX(0);
            p.add(c);
        }
        return p;
    }
}
