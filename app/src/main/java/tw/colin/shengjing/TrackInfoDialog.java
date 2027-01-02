package tw.colin.shengjing;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.method.LinkMovementMethod;
import android.text.util.Linkify;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.FileInputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import tw.colin.shengjing.meta.AudioFileInfo;
import tw.colin.shengjing.meta.ByteSource;
import tw.colin.shengjing.meta.TagLyrics;
import tw.colin.shengjing.ui.Ui;

/** 歌曲資訊: every detail about one file — tags, audio format, file — read in the background. */
public final class TrackInfoDialog {
    private TrackInfoDialog() {}

    /** One label / value row; a null label marks a divider between sections. */
    static final class Row {
        final String label, value;
        final boolean link;

        Row(String label, String value, boolean link) {
            this.label = label;
            this.value = value;
            this.link = link;
        }
    }

    public static void show(final Activity a, final Song s) {
        final Handler main = new Handler(Looper.getMainLooper());
        final Context app = a.getApplicationContext();
        PlayerService svc = PlayerService.get();
        final String lyricLine = svc != null && svc.current() != null && svc.current().id == s.id
                ? svc.lyrics().sourceLine() : null;
        final String castLine = svc == null ? null : svc.castLine(s.id);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Row> rows = collect(app, s, lyricLine);
                if (castLine != null) {
                    rows.add(0, new Row("投放到", castLine, false));
                    rows.add(1, null);
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!a.isFinishing() && !a.isDestroyed()) present(a, s, rows);
                    }
                });
            }
        }, "track-info").start();
    }

    static List<Row> collect(Context c, Song s, String lyricLine) {
        String title = s.title, artist = s.artist, album = s.album, albumArtist = "", track = "", disc = "",
                year = "", genre = "", composer = "", mime = s.mime, bitrateMeta = "";
        long durMs = s.durationMs;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(c, s.uri);
            title = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), title);
            artist = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST), artist);
            album = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM), album);
            albumArtist = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST), "");
            track = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER), "");
            disc = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER), "");
            year = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR), "");
            if (year.isEmpty()) year = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE), "");
            genre = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE), "");
            composer = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER), "");
            if (composer.isEmpty()) composer = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_WRITER), "");
            mime = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE), mime);
            bitrateMeta = pick(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE), "");
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null && durMs <= 0) durMs = Long.parseLong(d.trim());
        } catch (Exception ignored) {
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }

        AudioFileInfo info = null;
        String comment = null;
        long fileSize = s.size;
        ParcelFileDescriptor pfd = null;
        FileInputStream in = null;
        try {
            pfd = c.getContentResolver().openFileDescriptor(s.uri, "r");
            if (pfd != null) {
                if (pfd.getStatSize() > 0) fileSize = pfd.getStatSize();
                in = new FileInputStream(pfd.getFileDescriptor());
                ByteSource src = ByteSource.of(in.getChannel());
                info = AudioFileInfo.read(src);
                comment = TagLyrics.comment(src);
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (in != null) in.close();
                if (pfd != null) pfd.close();
            } catch (Exception ignored) {
            }
        }
        PlayerService svc = PlayerService.get();
        if ((info == null || info.sampleRate <= 0) && svc != null && svc.current() != null && svc.current().id == s.id)
            info = svc.fileInfo();

        List<Row> rows = new ArrayList<Row>();
        add(rows, "歌名", title);
        add(rows, "歌手", artist);
        add(rows, "專輯", album);
        add(rows, "專輯歌手", albumArtist);
        String tr = track.isEmpty() && s.track % 1000 > 0 ? String.valueOf(s.track % 1000) : track;
        add(rows, "曲目編號", tr);
        String dn = disc.isEmpty() && s.track >= 2000 ? String.valueOf(s.track / 1000) : disc;
        add(rows, "光碟編號", dn);
        add(rows, "年份", year);
        add(rows, "類型", genre);
        add(rows, "作曲", composer);
        if (comment != null && !comment.isEmpty())
            rows.add(new Row("註解", comment, comment.contains("://") || comment.contains("www.")));
        rows.add(null);

        add(rows, "長度", durMs > 0 ? Ui.time(durMs) : "");
        String br = "";
        if (info != null && info.lossless && fileSize > 0 && durMs > 0) br = "~" + Math.round(fileSize * 8.0 / durMs) + " kbps（平均）";
        else if (!bitrateMeta.isEmpty()) {
            try {
                br = Math.round(Long.parseLong(bitrateMeta.trim()) / 1000.0) + " kbps";
            } catch (NumberFormatException ignored) {
            }
        } else if (fileSize > 0 && durMs > 0) br = "~" + Math.round(fileSize * 8.0 / durMs) + " kbps（平均）";
        if (br.startsWith("~0 ") || br.startsWith("0 ")) br = "";
        add(rows, "位元率", br);
        String fmt = info != null && !info.format.isEmpty() ? info.format : s.formatBadge();
        if (info != null && info.sampleRate > 0) add(rows, "採樣率", String.format(Locale.US, "%d Hz", info.sampleRate));
        add(rows, "位元深度", info == null ? "" : info.bits > 0 ? info.bits + (info.floatSamples ? " bit 浮點" : " bit") : info.lossless ? "" : "（有損壓縮，不適用）");
        add(rows, "格式", fmt);
        StringBuilder enc = new StringBuilder(fmt);
        if (info != null) enc.append(info.lossless ? " · 無損" : " · 有損");
        if (info != null && info.bits > 0) enc.append(" · ").append(info.bits).append(" bit");
        if (mime != null && !mime.isEmpty()) enc.append("（").append(mime).append("）");
        add(rows, "編碼", enc.toString());
        add(rows, "聲道", info == null || info.channels <= 0 ? "" : AudioFileInfo.channelText(info.channels));
        if (info != null && info.totalFrames > 0) add(rows, "總取樣數", String.format(Locale.US, "%,d", info.totalFrames));
        rows.add(null);

        add(rows, "檔案大小", fileSize > 0 ? size(fileSize) : "");
        SimpleDateFormat df = new SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.TAIWAN);
        add(rows, "加入音樂庫的日期", s.dateAdded > 0 ? df.format(new Date(s.dateAdded * 1000)) : "");
        add(rows, "修改日期", s.dateModified > 0 ? df.format(new Date(s.dateModified * 1000)) : "");
        add(rows, "檔案名稱", s.fileName);
        String path = s.path != null ? s.path : s.folderPath;
        add(rows, "檔案位置", path);
        if (lyricLine != null && !lyricLine.isEmpty()) {
            rows.add(null);
            add(rows, "歌詞", lyricLine);
        }
        return rows;
    }

    private static String pick(String v, String fallback) {
        return v == null || v.trim().isEmpty() ? (fallback == null ? "" : fallback) : v.trim();
    }

    private static void add(List<Row> rows, String label, String value) {
        if (value != null && !value.trim().isEmpty()) rows.add(new Row(label, value.trim(), false));
    }

    static String size(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
        if (bytes >= 1024L * 1024) return String.format(Locale.US, "%.2f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
    }

    private static void present(final Activity a, final Song s, List<Row> rows) {
        int p = Ui.dp(a, 22);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(p, Ui.dp(a, 4), p, Ui.dp(a, 8));
        Row last = null;
        for (Row r : rows) {
            if (r == null) {
                if (last == null) continue;
                View d = new View(a);
                d.setBackgroundColor(0xFF3A3650);
                LinearLayout.LayoutParams lp = Ui.lp(-1, Ui.dp(a, 1));
                lp.setMargins(0, Ui.dp(a, 10), 0, Ui.dp(a, 10));
                col.addView(d, lp);
                last = null;
                continue;
            }
            TextView l = Ui.bold(a, r.label, 14, Ui.TEXT);
            TextView v = Ui.text(a, r.value, 14, Ui.TEXT2);
            v.setTextIsSelectable(true);
            v.setLineSpacing(0, 1.15f);
            if (r.link) {
                v.setAutoLinkMask(Linkify.WEB_URLS);
                v.setText(r.value);
                v.setLinkTextColor(Ui.ACCENT_TEXT);
                v.setMovementMethod(LinkMovementMethod.getInstance());
            }
            col.addView(l, Ui.margins(Ui.lp(-1, -2), 0, Ui.dp(a, 8), 0, 0));
            col.addView(v, Ui.margins(Ui.lp(-1, -2), 0, Ui.dp(a, 5), 0, 0));
            last = r;
        }
        ScrollView sv = new ScrollView(a);
        sv.addView(col);
        sv.setVerticalScrollBarEnabled(false);
        TextView title = Ui.bold(a, "歌曲資訊", 20, Ui.TEXT);
        title.setPadding(p, Ui.dp(a, 20), p, Ui.dp(a, 10));
        title.setGravity(Gravity.CENTER_VERTICAL);
        Ui.leadIcon(title, tw.colin.shengjing.R.drawable.ic_info, Ui.TEXT);
        final String path = s.path != null ? s.path : s.folderPath + "/" + s.fileName;
        Dialogs.tint(new AlertDialog.Builder(a)
                .setCustomTitle(title)
                .setView(sv)
                .setPositiveButton("完成", null)
                .setNeutralButton("複製檔案位置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", path));
                        if (Build.VERSION.SDK_INT < 33) Toast.makeText(a, "已複製", Toast.LENGTH_SHORT).show();
                    }
                })
                .show());
    }
}
