package tw.colin.shengjing;

import android.net.Uri;

import java.util.Locale;

/** One audio file from the device's media library. */
public final class Song {
    public final long id;
    public final Uri uri;
    public final String title, artist, album, path, mime, fileName, folder;
    public final long durationMs, dateAdded, size;
    private final String lowerTitle, lowerArtist, lowerAlbum, lowerFile;
    /** MediaStore album id (-1 unknown), track number (disc × 1000 + track), and the full folder path. */
    public long albumId = -1;
    public int track;
    public String folderPath = "";
    /** Seconds since the epoch, 0 = unknown. */
    public long dateModified;

    public Song(long id, Uri uri, String title, String artist, String album, String path, String mime,
                String fileName, String folder, long durationMs, long dateAdded, long size) {
        this.id = id;
        this.uri = uri;
        this.fileName = fileName == null ? "" : fileName;
        String t = title == null ? "" : title.trim();
        this.title = t.isEmpty() ? this.fileName : t;
        String a = artist == null ? "" : artist.trim();
        this.artist = a.equals("<unknown>") ? "" : a;
        this.album = album == null || album.equals("<unknown>") ? "" : album.trim();
        this.path = path;
        this.mime = mime == null ? "" : mime;
        this.folder = folder == null ? "" : folder;
        this.durationMs = durationMs;
        this.dateAdded = dateAdded;
        this.size = size;
        // Fold immutable metadata once during the background scan, not on every keystroke.
        lowerTitle = this.title.toLowerCase(Locale.ROOT);
        lowerArtist = this.artist.toLowerCase(Locale.ROOT);
        lowerAlbum = this.album.toLowerCase(Locale.ROOT);
        lowerFile = this.fileName.toLowerCase(Locale.ROOT);
    }

    boolean matchesLower(String query) {
        return lowerTitle.contains(query) || lowerArtist.contains(query)
                || lowerAlbum.contains(query) || lowerFile.contains(query);
    }

    /** Second line in lists: the artist, or the file name when the file has no artist tag. */
    public String subtitle() {
        return artist.isEmpty() ? fileName : artist;
    }

    /** Short format name from the file extension / MIME type, e.g. FLAC. */
    public String formatBadge() {
        String n = lowerFile;
        int dot = n.lastIndexOf('.');
        String ext = dot >= 0 ? n.substring(dot + 1) : "";
        switch (ext) {
            case "flac": return "FLAC";
            case "wav": return "WAV";
            case "aif":
            case "aiff": return "AIFF";
            case "mp3": return "MP3";
            case "m4a":
            case "mp4":
            case "aac": return mime.contains("alac") ? "ALAC" : "AAC";
            case "ogg": return "OGG";
            case "opus": return "OPUS";
            case "ape": return "APE";
            case "wma": return "WMA";
            case "dsf":
            case "dff": return "DSD";
        }
        if (mime.contains("flac")) return "FLAC";
        if (mime.contains("mpeg")) return "MP3";
        return ext.isEmpty() ? "音訊" : ext.toUpperCase(java.util.Locale.ROOT);
    }
}
