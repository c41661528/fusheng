package tw.colin.shengjing;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Reads the device's music from MediaStore. */
public final class Library {
    public static final int SORT_TITLE = 0, SORT_ARTIST = 1, SORT_ADDED = 2, SORT_FOLDER = 3, SORT_ALBUM = 4, SORT_FILE = 5;

    private Library() {}

    @SuppressWarnings("deprecation")
    public static List<Song> scan(Context ctx) {
        // Music, plus untagged long audio that isn't a ringtone / alarm / notification sound
        return query(ctx, MediaStore.Audio.Media.IS_MUSIC + " != 0 OR (" + MediaStore.Audio.Media.DURATION + " >= 30000 AND "
                + MediaStore.Audio.Media.IS_RINGTONE + " = 0 AND " + MediaStore.Audio.Media.IS_ALARM + " = 0 AND "
                + MediaStore.Audio.Media.IS_NOTIFICATION + " = 0)");
    }

    /** One song by its MediaStore id, or null when it's gone. */
    static Song byId(Context ctx, long id) {
        List<Song> l = query(ctx, MediaStore.Audio.Media._ID + " = " + id);
        return l.isEmpty() ? null : l.get(0);
    }

    private static List<Song> query(Context ctx, String sel) {
        List<Song> out = new ArrayList<Song>();
        Uri base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        String[] cols = {
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.TRACK,
                Build.VERSION.SDK_INT >= 29 ? MediaStore.Audio.Media.RELATIVE_PATH : MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.DATE_MODIFIED,
        };
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(base, cols, sel, null, null);
            if (c == null) return out;
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String path = c.getString(4);
                String folder = "", folderPath = "";
                if (path != null) {
                    File parent = new File(path).getParentFile();
                    if (parent != null) {
                        folder = parent.getName();
                        folderPath = parent.getPath();
                    }
                } else if (Build.VERSION.SDK_INT >= 29) {
                    String rel = c.getString(12);                 // e.g. "Music/Anime/"
                    if (rel != null) {
                        folderPath = rel.endsWith("/") ? rel.substring(0, rel.length() - 1) : rel;
                        folder = new File(folderPath).getName();
                    }
                }
                Song s = new Song(id, ContentUris.withAppendedId(base, id), c.getString(1), c.getString(2),
                        c.getString(3), path, c.getString(5), c.getString(6), folder, c.getLong(7),
                        c.getLong(8), c.getLong(9));
                s.albumId = c.isNull(10) ? -1 : c.getLong(10);
                s.track = c.isNull(11) ? 0 : c.getInt(11);
                s.folderPath = folderPath;
                s.dateModified = c.isNull(13) ? 0 : c.getLong(13);
                out.add(s);
            }
        } catch (RuntimeException ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    public static void sort(List<Song> list, final int mode) {
        if (mode == SORT_ALBUM) {                     // the same order as the albums page, opened album by album
            List<Group> albums = byAlbum(list);
            list.clear();
            for (Group g : albums) list.addAll(g.songs);
            return;
        }
        final Collator col = Collator.getInstance(Locale.TRADITIONAL_CHINESE);
        col.setStrength(Collator.PRIMARY);
        Collections.sort(list, new Comparator<Song>() {
            @Override
            public int compare(Song a, Song b) {
                int r;
                switch (mode) {
                    case SORT_ARTIST:
                        r = col.compare(a.artist, b.artist);
                        if (r == 0) r = col.compare(a.album, b.album);
                        break;
                    case SORT_ADDED:
                        r = Long.compare(b.dateAdded, a.dateAdded);
                        break;
                    case SORT_FILE:
                        r = NaturalOrder.files(col, a.fileName, b.fileName);
                        if (r == 0) r = a.path == null || b.path == null ? 0 : a.path.compareTo(b.path);
                        break;
                    case SORT_FOLDER:
                        r = col.compare(a.folder, b.folder);
                        if (r == 0) r = col.compare(a.fileName, b.fileName);
                        break;
                    default:
                        r = 0;
                }
                if (r == 0) r = col.compare(a.title, b.title);
                return r;
            }
        });
    }

    /** A set of songs shown as one row: an album or a folder. */
    public static final class Group {
        public final String key;
        public String title = "", subtitle = "";
        /** Album artist, or the folder's path; shown without the song count. */
        public String detail = "";
        public final List<Song> songs = new ArrayList<Song>();

        Group(String key) {
            this.key = key;
        }

        /** "12 首 · 48 分鐘" */
        public String summary() {
            long ms = 0;
            for (Song x : songs) ms += Math.max(0, x.durationMs);
            long min = Math.round(ms / 60000.0);
            return songs.size() + " 首" + (min <= 0 ? "" : min < 60 ? " · " + min + " 分鐘"
                    : " · " + min / 60 + " 小時 " + min % 60 + " 分鐘");
        }

        public boolean contains(Song s) {
            if (s == null) return false;
            for (Song x : songs) if (x.id == s.id) return true;
            return false;
        }
    }

    private static Collator collator() {
        Collator col = Collator.getInstance(Locale.TRADITIONAL_CHINESE);
        col.setStrength(Collator.PRIMARY);
        return col;
    }

    /** Albums, by name; songs in track order. Songs without an album tag are gathered at the end. */
    public static List<Group> byAlbum(List<Song> all) {
        java.util.LinkedHashMap<String, Group> map = new java.util.LinkedHashMap<String, Group>();
        for (Song s : all) {
            String key = s.album.isEmpty() ? "none:" : (s.albumId >= 0 ? "id:" + s.albumId : "name:" + s.album);
            Group g = map.get(key);
            if (g == null) {
                g = new Group(key);
                g.title = s.album.isEmpty() ? "（沒有專輯資訊）" : s.album;
                map.put(key, g);
            }
            g.songs.add(s);
        }
        final Collator col = collator();
        List<Group> out = new ArrayList<Group>(map.values());
        for (Group g : out) {
            Collections.sort(g.songs, new Comparator<Song>() {
                @Override
                public int compare(Song a, Song b) {
                    int ta = a.track > 0 ? a.track : Integer.MAX_VALUE, tb = b.track > 0 ? b.track : Integer.MAX_VALUE;
                    if (ta != tb) return ta < tb ? -1 : 1;
                    int r = col.compare(a.title, b.title);
                    return r != 0 ? r : NaturalOrder.files(col, a.fileName, b.fileName);
                }
            });
            g.detail = albumArtist(g.songs);
            g.subtitle = g.songs.size() > 1 ? g.detail + " · " + g.songs.size() + " 首" : g.detail;
        }
        Collections.sort(out, new Comparator<Group>() {
            @Override
            public int compare(Group a, Group b) {
                boolean na = a.key.equals("none:"), nb = b.key.equals("none:");
                if (na != nb) return na ? 1 : -1;
                int r = NaturalOrder.compare(col, a.title, b.title);
                if (r == 0) r = col.compare(a.detail, b.detail);          // two albums of the same name stay apart
                return r != 0 ? r : a.key.compareTo(b.key);
            }
        });
        return out;
    }

    private static String albumArtist(List<Song> songs) {
        java.util.HashMap<String, Integer> n = new java.util.HashMap<String, Integer>();
        String best = "";
        int bestN = 0;
        for (Song s : songs) {
            if (s.artist.isEmpty()) continue;
            int c = n.containsKey(s.artist) ? n.get(s.artist) + 1 : 1;
            n.put(s.artist, c);
            if (c > bestN) {
                bestN = c;
                best = s.artist;
            }
        }
        if (best.isEmpty()) return "未知歌手";
        return n.size() > 1 && bestN * 2 < songs.size() ? "多位歌手" : best;
    }

    /** Folders, by name (path when names repeat); songs by file name. */
    public static List<Group> byFolder(List<Song> all) {
        java.util.LinkedHashMap<String, Group> map = new java.util.LinkedHashMap<String, Group>();
        for (Song s : all) {
            String key = s.folderPath;
            Group g = map.get(key);
            if (g == null) {
                g = new Group(key);
                g.title = s.folder.isEmpty() ? "（根目錄）" : s.folder;
                map.put(key, g);
            }
            g.songs.add(s);
        }
        final Collator col = collator();
        List<Group> out = new ArrayList<Group>(map.values());
        for (Group g : out) {
            Collections.sort(g.songs, new Comparator<Song>() {
                @Override
                public int compare(Song a, Song b) {
                    return NaturalOrder.files(col, a.fileName, b.fileName);
                }
            });
            String p = g.key.replaceFirst("^/storage/emulated/0/?", "");
            g.detail = p;
            g.subtitle = g.songs.size() + " 首" + (p.isEmpty() || p.equals(g.title) ? "" : " · " + p);
        }
        Collections.sort(out, new Comparator<Group>() {
            @Override
            public int compare(Group a, Group b) {
                int r = col.compare(a.title, b.title);
                return r != 0 ? r : col.compare(a.key, b.key);
            }
        });
        return out;
    }

    public static boolean matches(Song s, String q) {
        if (q == null || q.isEmpty()) return true;
        return s.matchesLower(q.toLowerCase(Locale.ROOT));
    }

    public static boolean canRead(Context ctx) {
        String perm = Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_AUDIO"
                : "android.permission.READ_EXTERNAL_STORAGE";
        return ctx.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
}
