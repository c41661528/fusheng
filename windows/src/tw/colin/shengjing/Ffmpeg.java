package tw.colin.shengjing;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Runs the bundled ffmpeg.exe / ffprobe.exe. They only ever get a music file as input and write to a pipe, never to a
 * file, so nothing in the user's folders can change.
 */
public final class Ffmpeg {
    /** What a song from another device may be: no playlists or other formats that lead to more files. */
    private static final String SENT = "flac,mp3,wav,w64,aiff,aac,ogg,mov,asf,matroska";

    private Ffmpeg() {}

    /** The file; or, for a song sent by another device, where this program hands it out, with nothing else allowed. */
    private static List<String> input(String path) {
        return path.startsWith("http://127.0.0.1:") ? Arrays.asList("-protocol_whitelist", "http,tcp", "-format_whitelist", SENT, "-max_redirects", "0", "-i", path)
                : Arrays.asList("-i", "file:" + path);
    }

    private static String[] with(String path, String[] before, String... after) {
        List<String> c = new ArrayList<>(Arrays.asList(before));
        c.addAll(input(path));
        c.addAll(Arrays.asList(after));
        return c.toArray(new String[0]);
    }

    /** The song as raw 32-bit float PCM on the process's output, from startUs on, at the given rate and channel count. */
    public static Process decode(String path, long startUs, int rate, int channels) throws IOException {
        List<String> c = new ArrayList<>(Arrays.asList(AppDirs.tool("ffmpeg.exe"), "-nostdin", "-v", "error"));
        if (startUs > 0) {
            c.add("-ss");
            c.add(String.format(Locale.US, "%.6f", startUs / 1e6));
        }
        c.addAll(input(path));
        c.addAll(Arrays.asList("-map", "0:a:0", "-vn", "-sn", "-dn",
                "-ar", String.valueOf(rate), "-ac", String.valueOf(channels), "-c:a", "pcm_f32le", "-f", "f32le", "pipe:1"));
        return start(c);
    }

    /** The picture in the file, as it is. Null when there is none. */
    public static byte[] picture(String path) {
        return run(20_000_000, with(path, new String[]{AppDirs.tool("ffmpeg.exe"), "-nostdin", "-v", "error"},
                "-map", "0:v:0", "-frames:v", "1", "-c:v", "copy", "-f", "image2pipe", "pipe:1"));
    }

    /** The picture in a music file (or an image file), at most size pixels wide, as PNG. Null when there is none. */
    public static byte[] scaledPicture(String path, int size) {
        return run(40_000_000, with(path, new String[]{AppDirs.tool("ffmpeg.exe"), "-nostdin", "-v", "error"}, "-map", "0:v:0",
                "-frames:v", "1", "-vf", "scale=w='min(" + size + ",iw)':h=-1:flags=area,format=rgb24", "-c:v", "png", "-f", "image2pipe", "pipe:1"));
    }

    /** What ffprobe says about the file, as JSON text, or null. */
    public static byte[] probe(String path) {
        return run(8_000_000, with(path, new String[]{AppDirs.tool("ffprobe.exe"), "-v", "error", "-show_entries",
                "format=duration,bit_rate,format_name:format_tags:stream=codec_type,codec_name,sample_rate,channels,sample_fmt,bits_per_sample,"
                        + "bits_per_raw_sample,duration,duration_ts:stream_tags:stream_disposition=attached_pic", "-of", "json"}));
    }

    static Process start(List<String> cmd) throws IOException {
        return new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD)
                .directory(new File(cmd.get(0)).getParentFile()).start();
    }

    private static byte[] run(int max, String... cmd) {
        Process p = null;
        try {
            p = start(Arrays.asList(cmd));
            p.getOutputStream().close();
            InputStream in = p.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
                if (b.size() > max) return null;
            }
            return b.size() == 0 ? null : b.toByteArray();
        } catch (IOException e) {
            return null;
        } finally {
            if (p != null) p.destroyForcibly();
        }
    }
}
