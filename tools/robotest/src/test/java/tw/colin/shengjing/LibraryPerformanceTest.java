package tw.colin.shengjing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.DataSetObserver;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import tw.colin.shengjing.ui.Segmented;

/** Check work avoided during scrolling, typing and playback without relying on device speed. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w390dp-h858dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LibraryPerformanceTest {
    @Test
    public void coverQueueFollowsRecycledViews() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        ArtLoader art = new ArtLoader(ctx);
        ThreadPoolExecutor pool = (ThreadPoolExecutor) Rig.get(art, "exec");
        // Hold the decoders so a fast device cannot drain the queue during the assertions.
        CountDownLatch ready = new CountDownLatch(pool.getCorePoolSize()), release = new CountDownLatch(1);
        try {
            for (int i = 0; i < pool.getCorePoolSize(); i++) pool.execute(() -> {
                ready.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            ImageView a = new ImageView(ctx), b = new ImageView(ctx);
            Song first = song(1);
            art.bind(a, first, ArtLoader.SMALL);
            art.bind(b, first, ArtLoader.SMALL);
            assertEquals("shared decode", 1, pool.getQueue().size());
            for (int i = 2; i <= 501; i++) art.bind(a, song(i), ArtLoader.SMALL);
            assertEquals("one pending cover per view", 2, pool.getQueue().size());
            art.bind(a, first, ArtLoader.SMALL);
            assertEquals(1, pool.getQueue().size());
            art.forget();
            assertTrue(pool.getQueue().isEmpty());
            art.bind(a, first, ArtLoader.SMALL);
            assertEquals("rescan requests fresh art", 1, pool.getQueue().size());
        } finally {
            art.shutdown();
            release.countDown();
        }
    }

    private static Song song(long id) {
        return new Song(id, null, "Song", "", "", null, "", "", "", 0, 0, 0);
    }

    @Test
    public void cachedGroupsAndSearchFollowTheLibrary() throws Exception {
        Rig r = new Rig().library(true).start(true);
        try {
            LibraryPage page = (LibraryPage) Rig.get(r.a, "library");
            Segmented modes = (Segmented) Rig.get(page, "modes");
            modes.select(LibraryPage.MODE_ALBUM, true);
            Object albums = Rig.get(page, "groups");
            modes.select(LibraryPage.MODE_FOLDER, true);
            modes.select(LibraryPage.MODE_ALBUM, true);
            assertSame(albums, Rig.get(page, "groups"));

            EditText search = (EditText) Rig.get(page, "search");
            for (String term : new String[]{"s", "Sp", "spiral tv", "SPIRAL", "FLAC", "天気", "zzz", " spiral "}) {
                search.setText(term);
                String q = term.trim().toLowerCase(Locale.ROOT);
                List<Song> expected = new ArrayList<>();
                for (Song s : r.songs) {
                    if (s.title.toLowerCase(Locale.ROOT).contains(q) || s.artist.toLowerCase(Locale.ROOT).contains(q)
                            || s.album.toLowerCase(Locale.ROOT).contains(q) || s.fileName.toLowerCase(Locale.ROOT).contains(q))
                        expected.add(s);
                }
                assertEquals(term, expected, Rig.get(page, "shown"));
            }
            List<Song> rescanned = Collections.singletonList(r.songs.get(4));
            Rig.set(r.svc, "library", rescanned);
            r.a.onLibraryChanged();
            assertEquals(rescanned, Rig.get(page, "shown"));
            search.setText("");
            assertEquals(1, ((List<?>) Rig.get(page, "groups")).size());
        } finally {
            r.end();
        }
    }

    @Test
    public void playbackMarksMoveWithoutRebindingList() throws Exception {
        Rig r = new Rig().library(true).start(true);
        try {
            r.page(0);
            LibraryPage page = (LibraryPage) Rig.get(r.a, "library");
            ((Segmented) Rig.get(page, "modes")).select(LibraryPage.MODE_ALL, true);
            r.settle();
            ListView list = (ListView) Rig.get(page, "list");
            // The first child is the sort/shuffle header.
            Object a = list.getChildAt(1).getTag(), b = list.getChildAt(2).getTag();
            View bars = (View) Rig.get(a, "bars");
            list.getAdapter().registerDataSetObserver(new DataSetObserver() {
                @Override
                public void onChanged() {
                    throw new AssertionError("Playback should not invalidate the library");
                }
            });
            Rig.set(r.svc, "current", Rig.get(a, "song"));
            Rig.set(r.svc, "wantPlaying", true);
            page.refreshMarks();
            assertEquals(View.VISIBLE, bars.getVisibility());
            assertEquals(true, Rig.get(bars, "moving"));
            Rig.set(r.svc, "wantPlaying", false);
            page.refreshMarks();
            assertEquals(false, Rig.get(bars, "moving"));
            Rig.set(r.svc, "current", Rig.get(b, "song"));
            page.refreshMarks();
            assertEquals(View.GONE, bars.getVisibility());
            assertEquals(View.VISIBLE, ((View) Rig.get(b, "bars")).getVisibility());
        } finally {
            r.end();
        }
    }
}
