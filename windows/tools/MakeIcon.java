import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

import javax.imageio.ImageIO;

/** picture.png → icon.ico, in the sizes Windows uses. */
public final class MakeIcon {
    public static void main(String[] a) throws Exception {
        BufferedImage src = ImageIO.read(new File(a[0]));
        int[] sizes = {16, 20, 24, 32, 40, 48, 64, 128, 256};
        byte[][] png = new byte[sizes.length][];
        for (int i = 0; i < sizes.length; i++) {
            BufferedImage cur = src;
            for (int s = src.getWidth(); s > sizes[i]; ) {
                s = Math.max(sizes[i], s / 2);
                BufferedImage t = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = t.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(cur, 0, 0, s, s, null);
                g.dispose();
                cur = t;
            }
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            ImageIO.write(cur, "png", b);
            png[i] = b.toByteArray();
        }
        int at = 6 + 16 * sizes.length, len = at;
        for (byte[] p : png) len += p.length;
        ByteBuffer o = ByteBuffer.allocate(len).order(ByteOrder.LITTLE_ENDIAN);
        o.putShort((short) 0).putShort((short) 1).putShort((short) sizes.length);
        for (int i = 0; i < sizes.length; i++) {
            o.put((byte) sizes[i]).put((byte) sizes[i]).put((byte) 0).put((byte) 0).putShort((short) 1).putShort((short) 32).putInt(png[i].length).putInt(at);
            at += png[i].length;
        }
        for (byte[] p : png) o.put(p);
        Files.write(new File(a[1]).toPath(), o.array());
    }
}
