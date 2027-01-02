package tw.colin.shengjing.cast;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * As much XML as DLNA devices speak, read from answers that can't be trusted: there are no document types and no
 * entities of the document's own, so nothing can point anywhere or grow, and the size, depth and number of elements
 * are limited. Names come without their prefix.
 */
final class Xml {
    private static final int MAX_DEPTH = 40, MAX_NODES = 6000;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    static final class Node {
        final String name;
        final List<Node> kids = new ArrayList<Node>();
        private final StringBuilder text = new StringBuilder();

        Node(String name) {
            this.name = name;
        }

        String text() {
            return text.toString().trim();
        }

        Node child(String n) {
            for (Node k : kids) if (k.name.equals(n)) return k;
            return null;
        }

        /** The text of a direct child; empty if there is none. */
        String text(String n) {
            Node k = child(n);
            return k == null ? "" : k.text();
        }

        /** The first element of this name, this one or anywhere below it. */
        Node find(String n) {
            if (name.equals(n)) return this;
            for (Node k : kids) {
                Node f = k.find(n);
                if (f != null) return f;
            }
            return null;
        }
    }

    private final String s;
    private int p, nodes;

    private Xml(String s) {
        this.s = s;
    }

    static Node parse(byte[] b) throws IOException {
        return parse(new String(b, UTF8));
    }

    static Node parse(String s) throws IOException {
        return new Xml(s).document();
    }

    private static IOException bad(String what) {
        return new IOException("XML: " + what);
    }

    private Node document() throws IOException {
        Node root = null;
        List<Node> open = new ArrayList<Node>();
        while (p < s.length()) {
            int lt = s.indexOf('<', p);
            if (lt < 0) lt = s.length();
            if (lt > p && !open.isEmpty()) unescape(s, p, lt, open.get(open.size() - 1).text);
            p = lt;
            if (p >= s.length()) break;
            if (s.startsWith("<!--", p)) skipPast("-->");
            else if (s.startsWith("<![CDATA[", p)) {
                int e = s.indexOf("]]>", p);
                if (e < 0) throw bad("open CDATA");
                if (!open.isEmpty()) open.get(open.size() - 1).text.append(s, p + 9, e);
                p = e + 3;
            } else if (s.startsWith("<!", p)) throw bad("document type");
            else if (s.startsWith("<?", p)) skipPast("?>");
            else if (s.startsWith("</", p)) {
                int e = s.indexOf('>', p);
                if (e < 0 || open.isEmpty()) throw bad("end tag");
                if (!open.remove(open.size() - 1).name.equals(local(s.substring(p + 2, e).trim()))) throw bad("end tag");
                p = e + 1;
                if (open.isEmpty()) return root;
            } else {
                int e = tagEnd(p + 1);
                boolean empty = s.charAt(e - 1) == '/';
                int n = p + 1;
                while (n < e && !Character.isWhitespace(s.charAt(n)) && s.charAt(n) != '/') n++;
                Node x = new Node(local(s.substring(p + 1, n)));
                if (x.name.isEmpty() || ++nodes > MAX_NODES || open.size() >= MAX_DEPTH) throw bad("element");
                if (open.isEmpty()) root = x;
                else open.get(open.size() - 1).kids.add(x);
                p = e + 1;
                if (!empty) open.add(x);
                else if (open.isEmpty()) return root;
            }
        }
        throw bad("unexpected end");
    }

    private void skipPast(String end) throws IOException {
        int e = s.indexOf(end, p + 2);
        if (e < 0) throw bad("open " + end);
        p = e + end.length();
    }

    /** The > that ends a tag: one inside an attribute's quotes doesn't. */
    private int tagEnd(int i) throws IOException {
        char quote = 0;
        for (; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '>') return i;
        }
        throw bad("open tag");
    }

    private static String local(String n) {
        return n.substring(n.indexOf(':') + 1);
    }

    /** Only XML's own five names and character numbers; anything else stays as it is written. */
    private static void unescape(String s, int a, int b, StringBuilder out) {
        while (a < b) {
            char c = s.charAt(a);
            int semi = c == '&' ? s.indexOf(';', a) : -1;
            if (semi < 0 || semi >= b || semi - a > 10) {
                out.append(c);
                a++;
                continue;
            }
            String n = s.substring(a + 1, semi);
            int ch = -1;
            if (n.equals("amp")) ch = '&';
            else if (n.equals("lt")) ch = '<';
            else if (n.equals("gt")) ch = '>';
            else if (n.equals("quot")) ch = '"';
            else if (n.equals("apos")) ch = '\'';
            else if (n.startsWith("#")) {
                try {
                    ch = n.startsWith("#x") ? Integer.parseInt(n.substring(2), 16) : Integer.parseInt(n.substring(1));
                } catch (NumberFormatException ignored) {
                }
            }
            if (ch < 0 || !Character.isValidCodePoint(ch)) {
                out.append(c);
                a++;
                continue;
            }
            out.appendCodePoint(ch);
            a = semi + 1;
        }
    }

    /** For putting text into XML; characters XML doesn't allow are dropped. */
    static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&apos;"); break;
                default:
                    if (c >= 0x20 && c != 0xFFFE && c != 0xFFFF && !(c >= 0xD800 && c < 0xE000) || c == '\n' || c == '\t') b.appendCodePoint(c);
            }
        }
        return b.toString();
    }
}
