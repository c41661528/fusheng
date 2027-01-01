package tw.colin.shengjing.ui;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

/** Draws the Android app's own icons (res/drawable/ic_*.xml): all of them are plain paths on a 24 × 24 grid. */
public final class Icons {
    private record Part(Shape shape, float stroke) {}

    private static final Map<String, List<Part>> cache = new HashMap<>();

    private Icons() {}

    public static void draw(Graphics2D g, String name, int color, double x, double y, double size) {
        AffineTransform old = g.getTransform();
        g.translate(x, y);
        g.scale(size / 24, size / 24);
        g.setColor(Ui.c(color));
        for (Part p : cache.computeIfAbsent(name, Icons::load)) {
            if (p.stroke > 0) {
                g.setStroke(new BasicStroke(p.stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(p.shape);
            } else g.fill(p.shape);
        }
        g.setTransform(old);
    }

    private static List<Part> load(String name) {
        List<Part> out = new ArrayList<>();
        try (InputStream in = Icons.class.getResourceAsStream("/icons/ic_" + name + ".xml")) {
            NodeList l = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in).getElementsByTagName("path");
            for (int i = 0; i < l.getLength(); i++) {
                Element e = (Element) l.item(i);
                String w = e.getAttribute("android:strokeWidth");
                out.add(new Part(path(e.getAttribute("android:pathData")), e.getAttribute("android:strokeColor").isEmpty() ? 0 : Float.parseFloat(w)));
            }
        } catch (Exception e) {
            throw new IllegalStateException("icon " + name, e);
        }
        return out;
    }

    /** SVG path data: M L H V C A Z, absolute and relative. */
    static Path2D path(String d) {
        Path2D.Double p = new Path2D.Double();
        int[] at = {0};
        char cmd = 0;
        double x = 0, y = 0, sx = 0, sy = 0;
        while (true) {
            skip(d, at);
            if (at[0] >= d.length()) return p;
            char c = d.charAt(at[0]);
            if (Character.isLetter(c)) {
                cmd = c;
                at[0]++;
            }
            boolean rel = Character.isLowerCase(cmd);
            double ox = rel ? x : 0, oy = rel ? y : 0;
            switch (Character.toUpperCase(cmd)) {
                case 'M':
                    x = sx = ox + num(d, at);
                    y = sy = oy + num(d, at);
                    p.moveTo(x, y);
                    cmd = rel ? 'l' : 'L';
                    break;
                case 'L':
                    x = ox + num(d, at);
                    y = oy + num(d, at);
                    p.lineTo(x, y);
                    break;
                case 'H':
                    p.lineTo(x = ox + num(d, at), y);
                    break;
                case 'V':
                    p.lineTo(x, y = oy + num(d, at));
                    break;
                case 'C': {
                    double a = ox + num(d, at), b = oy + num(d, at), e = ox + num(d, at), f = oy + num(d, at);
                    x = ox + num(d, at);
                    y = oy + num(d, at);
                    p.curveTo(a, b, e, f, x, y);
                    break;
                }
                case 'A': {
                    double rx = num(d, at), ry = num(d, at);
                    num(d, at);                                     // rotation: no icon uses it
                    boolean large = num(d, at) != 0, sweep = num(d, at) != 0;
                    double nx = ox + num(d, at), ny = oy + num(d, at);
                    arc(p, x, y, rx, ry, large, sweep, nx, ny);
                    x = nx;
                    y = ny;
                    break;
                }
                case 'Z':
                    p.closePath();
                    x = sx;
                    y = sy;
                    break;
                default:
                    throw new IllegalArgumentException("path " + cmd);
            }
        }
    }

    private static void arc(Path2D p, double x0, double y0, double rx, double ry, boolean large, boolean sweep, double x, double y) {
        double dx = (x0 - x) / 2, dy = (y0 - y) / 2, k = dx * dx / (rx * rx) + dy * dy / (ry * ry);
        if (k > 1) {
            rx *= Math.sqrt(k);
            ry *= Math.sqrt(k);
        }
        double q = rx * rx * dy * dy + ry * ry * dx * dx;
        double m = q == 0 ? 0 : Math.sqrt(Math.max(0, (rx * rx * ry * ry - q) / q)) * (large == sweep ? -1 : 1);
        double cx = m * rx * dy / ry, cy = -m * ry * dx / rx;
        double a = Math.toDegrees(Math.atan2((dy - cy) / ry, (dx - cx) / rx)), b = Math.toDegrees(Math.atan2((-dy - cy) / ry, (-dx - cx) / rx));
        double ext = b - a;
        if (sweep && ext < 0) ext += 360;
        if (!sweep && ext > 0) ext -= 360;
        Point2D mid = new Point2D.Double(cx + (x0 + x) / 2, cy + (y0 + y) / 2);
        p.append(new Arc2D.Double(mid.getX() - rx, mid.getY() - ry, 2 * rx, 2 * ry, -a, -ext, Arc2D.OPEN), true);
    }

    private static void skip(String d, int[] at) {
        while (at[0] < d.length() && (d.charAt(at[0]) == ' ' || d.charAt(at[0]) == ',')) at[0]++;
    }

    private static double num(String d, int[] at) {
        skip(d, at);
        int s = at[0], i = s;
        boolean dot = false;
        if (i < d.length() && (d.charAt(i) == '-' || d.charAt(i) == '+')) i++;
        while (i < d.length() && (Character.isDigit(d.charAt(i)) || d.charAt(i) == '.' && !dot)) dot |= d.charAt(i++) == '.';
        at[0] = i;
        return Double.parseDouble(d.substring(s, i));
    }
}
