package tw.colin.shengjing;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import tw.colin.shengjing.audio.AudioEngine;

/** Cache hits must preserve state across a seek, track change and service teardown. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w390dp-h858dp-xxhdpi")
public class PerformanceStateTest {
    @Test
    public void positionUpdatesAcrossBoundariesAndBackwardSeeks() throws Exception {
        Rig r = new Rig().library(false).start(false);
        try {
            NowPage now = (NowPage) Rig.get(r.a, "now");
            TextView pos = (TextView) Rig.get(now, "pos");
            long[] times = {-1, 999, 1000, 59999, 60000, 3599999, 3600000, 3661000, 0};
            String[] labels = {"0:00", "0:00", "0:01", "0:59", "1:00", "59:59", "1:00:00", "1:01:01", "0:00"};
            for (int i = 0; i < times.length; i++) {
                now.tick(times[i], 7200000, times[i], false);
                assertEquals(labels[i], pos.getText().toString());
            }
        } finally {
            r.end();
        }
    }

    @Test
    public void queueWindowAndLateMetadataFollowPlayback() throws Exception {
        Rig r = new Rig().library(false);
        PlayerService service = r.svc;
        SharedPreferences prefs = Settings.get(r.app);
        prefs.edit().putBoolean(Settings.DISCORD, false).apply();
        List<Song> songs = new ArrayList<>();
        for (int id = 1; id <= 3001; id++) {
            songs.add(new Song(id, Uri.parse("content://media/external/audio/media/" + id),
                    "Track " + id, "", "", null, "audio/flac", id + ".flac", "", 0, 0, 0));
        }
        try {
            service.playList(songs, 1500);
            service.pause();
            String queue = prefs.getString(Settings.QUEUE, "");
            assertEquals(3000, queue.split(",").length);
            assertTrue(queue.startsWith("1,2,") && queue.endsWith(",3000"));

            AudioEngine.Format format = new AudioEngine.Format();
            format.durationUs = 174000000;
            service.onFormat(format);
            assertEquals(174000L, Rig.get(service, "publishedDuration"));
            service.seekTo(12345);
            service.pause();
            assertEquals(12345, prefs.getLong(Settings.LAST_POS, -1));
            assertEquals(queue, prefs.getString(Settings.QUEUE, ""));

            service.next(true);
            service.pause();
            queue = prefs.getString(Settings.QUEUE, "");
            assertTrue(queue.startsWith("2,3,") && queue.endsWith(",3001"));
            service.playList(Collections.singletonList(service.current()), 0);
            service.pause();
            assertEquals("1502", prefs.getString(Settings.QUEUE, ""));
        } finally {
            service.onDestroy();
        }
        // A delayed permission callback or analysis request must not submit to a closed executor.
        shadowOf(r.app).grantPermissions("android.permission.READ_MEDIA_AUDIO");
        service.loadLibrary(true);
        service.startWholeAnalysis();
        assertFalse(service.wholeRunning());
    }
}
