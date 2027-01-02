package tw.colin.shengjing;

import java.awt.Dimension;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import javax.swing.BorderFactory;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;

import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.meta.ByteSource;
import tw.colin.shengjing.meta.TagLyrics;
import tw.colin.shengjing.ui.Dialogs;
import tw.colin.shengjing.ui.Ui;
import tw.colin.shengjing.ui.Widgets;

/** 歌曲資訊: every detail about one file, read in the background. */
final class TrackInfoDialog {
    private TrackInfoDialog() {}

    static void show(MainWindow w, Song s) {
        Player p = w.player;
        String lyric = p.current() != null && p.current().id == s.id ? p.lyrics().sourceLine() : "";
        Thread t = new Thread(() -> {
            List<String[]> rows = collect(s, lyric);
            SwingUtilities.invokeLater(() -> present(w, s, rows));
        }, "track-info");
        t.setDaemon(true);
        t.start();
    }

    /** {name, value} rows; null marks a gap between sections. */
    static List<String[]> collect(Song s, String lyric) {
        Song.Tags t = null;
        String comment = null;
        try {
            byte[] b = Ffmpeg.probe(s.path);
            if (b != null) t = new Song.Tags(b);
        } catch (org.json.JSONException ignored) {
        }
        if (!s.cast) try (RandomAccessFile f = new RandomAccessFile(s.path, "r")) {
            comment = TagLyrics.comment(ByteSource.of(f));
        } catch (Exception ignored) {
        }
        if (t != null && (comment == null || comment.isEmpty())) comment = t.get("comment", "description");
        AudioFileInfo info = Player.readInfo(s);
        List<String[]> r = new ArrayList<>();
        add(r, "歌名", s.title);
        add(r, "歌手", s.artist);
        add(r, "專輯", s.album);
        add(r, "專輯歌手", s.albumArtist);
        add(r, "曲目編號", s.track % 1000 > 0 ? String.valueOf(s.track % 1000) : "");
        add(r, "光碟編號", s.track >= 1000 ? String.valueOf(s.track / 1000) : "");
        if (t != null) {
            add(r, "年份", t.get("date", "year"));
            add(r, "類型", t.get("genre"));
            add(r, "作曲", t.get("composer"));
        }
        add(r, "註解", comment);
        r.add(null);
        add(r, "長度", s.durationMs > 0 ? Ui.time(s.durationMs) : "");
        if (s.size > 0 && s.durationMs > 0) add(r, "位元率", "~" + Math.round(s.size * 8.0 / s.durationMs) + " kbps（平均）");
        add(r, "採樣率", info.sampleRate > 0 ? info.sampleRate + " Hz" : "");
        add(r, "位元深度", info.bits > 0 ? info.bits + (info.floatSamples ? " bit 浮點" : " bit") : info.lossless ? "" : "（有損壓縮，不適用）");
        add(r, "格式", info.format + (info.lossless ? " · 無損" : " · 有損") + "（" + s.codec + "）");
        add(r, "聲道", AudioFileInfo.channelText(info.channels));
        if (info.totalFrames > 0) add(r, "總取樣數", String.format(Locale.US, "%,d", info.totalFrames));
        r.add(null);
        add(r, "檔案大小", size(s.size));
        SimpleDateFormat df = new SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.TAIWAN);
        add(r, "檔案建立日期", s.dateAdded > 0 ? df.format(new Date(s.dateAdded * 1000)) : "");
        add(r, "修改日期", s.dateModified > 0 ? df.format(new Date(s.dateModified * 1000)) : "");
        if (s.cast) add(r, "來源", "其他裝置投放過來的");
        else {
            add(r, "檔案名稱", s.fileName);
            add(r, "檔案位置", s.path);
        }
        if (!lyric.isEmpty()) {
            r.add(null);
            add(r, "歌詞", lyric);
        }
        return r;
    }

    private static void add(List<String[]> r, String name, String value) {
        if (value != null && !value.trim().isEmpty()) r.add(new String[]{name, value.trim()});
    }

    static String size(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
        if (bytes >= 1024L * 1024) return String.format(Locale.US, "%.2f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
    }

    private static void present(MainWindow w, Song s, List<String[]> rows) {
        JTextPane p = new JTextPane();
        p.setEditable(false);
        Dialogs.smooth(p);
        p.setOpaque(false);
        p.setFont(Ui.font(13, false));
        p.setBorder(BorderFactory.createEmptyBorder());
        p.setSelectionColor(Ui.c(Ui.ACCENT_DIM));
        SimpleAttributeSet name = new SimpleAttributeSet(), value = new SimpleAttributeSet();
        StyleConstants.setForeground(name, Ui.c(Ui.TEXT2));
        StyleConstants.setFontSize(name, 12);
        StyleConstants.setForeground(value, Ui.c(Ui.TEXT));
        StyleConstants.setFontSize(value, 14);
        try {
            javax.swing.text.Document d = p.getDocument();
            for (String[] r : rows) {
                if (r == null) {
                    d.insertString(d.getLength(), "\n", name);
                    continue;
                }
                d.insertString(d.getLength(), r[0] + "\n", name);
                d.insertString(d.getLength(), r[1] + "\n", value);
            }
        } catch (javax.swing.text.BadLocationException ignored) {
        }
        p.setCaretPosition(0);
        JScrollPane sc = Widgets.scroll(p);
        sc.setPreferredSize(new Dimension(440, Math.min(520, w.getHeight() - 120)));
        Dialogs d = new Dialogs(w, "歌曲資訊", sc);
        if (!s.cast) d.leftButton("複製檔案位置", () -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s.path), null);
            w.toast("已複製");
            return false;
        });
        d.button("完成", true, () -> true).show();
    }
}
