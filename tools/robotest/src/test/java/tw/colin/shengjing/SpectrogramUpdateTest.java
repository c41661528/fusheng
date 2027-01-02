package tw.colin.shengjing;

import android.graphics.Bitmap;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import java.util.Arrays;
import java.util.Random;
import tw.colin.shengjing.analysis.LiveAnalyzer;
import tw.colin.shengjing.ui.SpectrogramView;
import static org.junit.Assert.*;

/** Batched uploads preserve the original per-column pixels, including sparse histories. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SpectrogramUpdateTest {
    @Test public void sparseHistoryAndWrappedCatchUpKeepEveryPixel() throws Exception {
        SpectrogramView view = new SpectrogramView(RuntimeEnvironment.getApplication());
        int cols = LiveAnalyzer.GRAM_COLS, rows = LiveAnalyzer.GRAM_ROWS;
        int[] palette = (int[]) Rig.get(view, "palette");
        int[] expected = new int[cols * rows];
        Arrays.fill(expected, palette[0]);
        LiveAnalyzer.Gram g = new LiveAnalyzer.Gram();
        Random random = new Random(381);
        long drawn = -1;
        for (int add : new int[]{0, 1, 31, 32, 35, 499, 5, 40, 1201, 0}) {
            for (int i = 0; i < add; i++) {
                int x = (int) (g.count++ % cols);
                float[] col = null;
                if (random.nextInt(7) != 0) {
                    col = new float[rows];
                    for (int r = 0; r < rows; r++) col[r] = random.nextFloat() * 140f - 120f;
                }
                g.cols[x] = col;
            }
            for (long k = Math.max(drawn + 1, g.count - cols); k < g.count; k++) {
                int x = (int) (k % cols);
                float[] col = g.cols[x];
                if (col == null) continue;
                for (int r = 0; r < rows; r++) {
                    float t = (col[r] + 100f) / 80f;
                    int index = (int) (Math.max(0, Math.min(1, t)) * 255);
                    expected[(rows - 1 - r) * cols + x] = palette[index];
                }
            }
            drawn = g.count - 1;
            view.update(g);
            Bitmap b = (Bitmap) Rig.get(view, "bmp");
            int[] actual = new int[expected.length];
            b.getPixels(actual, 0, cols, 0, 0, cols, rows);
            assertArrayEquals("count " + g.count, expected, actual);
            assertEquals(drawn, ((Number) Rig.get(view, "drawnCount")).longValue());
            for (float[] retained : (float[][]) Rig.get(view, "pending")) assertNull(retained);
        }
    }
}
