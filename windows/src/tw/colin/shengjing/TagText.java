package tw.colin.shengjing;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Old MP3 tags hold Big5, GBK or Shift-JIS text that is marked as Latin-1, and arrive here as "©PªF". Android's media
 * library guesses the encoding too; this only steps in when much of the text is such letters, so "Beyoncé" stays, or when there are
 * control characters no Latin-1 text has next to another such letter.
 */
final class TagText {
    private TagText() {}

    static String repair(String s) {
        int high = 0, letters = 0;
        boolean surely = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c > 0xFF) return s;
            if (c >= 0x80) high++;
            if (c >= 0x80 && c < 0xA0 && i + 1 < s.length() && s.charAt(i + 1) >= 0x80) surely = true;
            if (c > ' ') letters++;
        }
        if (high < 2 || !surely && high * 5 < letters * 2) return s;
        byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
        String best = s;
        double bestScore = 0.8;
        for (String cs : new String[]{"UTF-8", "Big5", "windows-31j", "GBK"}) {
            try {
                String t = Charset.forName(cs).newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
                double v = score(t) + (cs.equals("UTF-8") ? 1 : 0);
                if (v > bestScore) {
                    bestScore = v;
                    best = t;
                }
            } catch (CharacterCodingException | IllegalArgumentException ignored) {
            }
        }
        return best;
    }

    /** Share of the non-ASCII characters that look like ordinary Chinese or Japanese writing. */
    private static double score(String t) {
        double good = 0;
        int n = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < 0x80) continue;
            n++;
            Character.UnicodeBlock u = Character.UnicodeBlock.of(c);
            if (u == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS) good += common(c) ? 1 : 0.7;
            else if (c >= 0x3040 && c <= 0x30FF) good += 1;
            else if (c >= 0x3000 && c <= 0x303F || c >= 0xFF01 && c <= 0xFF5E) good += 0.9;
        }
        return n == 0 ? 0 : good / n;
    }

    /** Level 1 of Big5 holds the 5401 characters in everyday use. */
    private static boolean common(char c) {
        byte[] b = String.valueOf(c).getBytes(Charset.forName("Big5"));
        return b.length == 2 && (b[0] & 0xFF) >= 0xA4 && (b[0] & 0xFF) <= 0xC6;
    }
}
