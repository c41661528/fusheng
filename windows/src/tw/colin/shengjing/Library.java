package tw.colin.shengjing;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** The music in the user's folders. Files are only ever read. Sorting and grouping are the same as in the Android app. */
public final class Library {
    public static final int SORT_TITLE = 0, SORT_ARTIST = 1, SORT_ADDED = 2, SORT_FOLDER = 3, SORT_ALBUM = 4, SORT_FILE = 5;
    private static final Set<String> TYPES = Set.of("flac", "wav", "aif", "aiff", "aifc", "mp3", "m4a", "m4b", "mp4", "aac",
            "ogg", "oga", "opus", "ape", "wma", "wv", "tta", "dsf", "dff", "w64", "mka");

    interface Progress {
        void at(int done, int total);
    }

    private Library() {}

    private static File index() {
        return new File(AppDirs.home(), "library.json");
    }

    /** What was found the last time, so that the list is there at once. */
    static List<Song> saved() {
        List<Song> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(new String(Files.readAllBytes(index().toPath()), StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) out.add(Song.load(a.getJSONObject(i)));
        } catch (IOException | JSONException ignored) {
        }
        return out;
    }

    static List<Song> playable(List<Song> all) {
        List<Song> out = new ArrayList<>();
        for (Song s : all) if (!s.broken) out.add(s);
        return out;
    }

    static boolean isMusic(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 && !name.startsWith("._") && TYPES.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    /** Folders, and everything below them, without hidden ones (a phone's recycle bin is ".FileManagerRecycler"). */
    static Map<Path, BasicFileAttributes> files(List<String> folders) {
        Map<Path, BasicFileAttributes> found = new LinkedHashMap<>();
        for (String f : folders) {
            try {
                final Path root = new File(f).toPath().toAbsolutePath().normalize();
                Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes at) {
                        String n = d.getFileName() == null ? "" : d.getFileName().toString();
                        return !d.equals(root) && (n.startsWith(".") || n.startsWith("$") || n.equals("System Volume Information"))
                                ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path p, BasicFileAttributes at) {
                        if (at.isRegularFile() && at.size() > 0 && isMusic(p.getFileName().toString())) found.put(p, at);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path p, IOException e) {
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException | RuntimeException ignored) {
            }
        }
        return found;
    }

    /** Looks through the folders; only new and changed files are opened. Blocks. */
    static List<Song> scan(List<String> folders, List<Song> known, Progress progress) {
        Map<String, Song> byPath = new java.util.HashMap<>();
        for (Song s : known) byPath.put(s.path, s);
        List<Song> out = new ArrayList<>(), todo = new ArrayList<>();
        for (Map.Entry<Path, BasicFileAttributes> e : files(folders).entrySet()) {
            BasicFileAttributes at = e.getValue();
            Song s = byPath.get(e.getKey().toString());
            if (s == null || s.size != at.size() || s.dateModified != at.lastModifiedTime().to(TimeUnit.SECONDS)) {
                s = Song.of(e.getKey().toFile());
                s.size = at.size();
                s.dateModified = at.lastModifiedTime().to(TimeUnit.SECONDS);
                s.dateAdded = at.creationTime().to(TimeUnit.SECONDS);
                todo.add(s);
            }
            out.add(s);
        }
        final AtomicInteger done = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() / 2)), r -> {
            Thread t = new Thread(r, "scan");
            t.setDaemon(true);
            return t;
        });
        for (Song s : todo) pool.execute(() -> {
            s.fill(Ffmpeg.probe(s.path));
            progress.at(done.incrementAndGet(), todo.size());
        });
        pool.shutdown();
        try {
            pool.awaitTermination(1, TimeUnit.DAYS);
        } catch (InterruptedException e) {
            pool.shutdownNow();
            return out;
        }
        if (!todo.isEmpty() || out.size() != known.size()) save(out);
        return out;
    }

    private static void save(List<Song> all) {
        JSONArray a = new JSONArray();
        try {
            for (Song s : all) a.put(s.save());
        } catch (JSONException e) {
            return;
        }
        Prefs.save(index(), a.toString().getBytes(StandardCharsets.UTF_8));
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
            String p = g.key;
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
        String l = q.toLowerCase(Locale.ROOT);
        return s.title.toLowerCase(Locale.ROOT).contains(l) || s.artist.toLowerCase(Locale.ROOT).contains(l)
                || s.album.toLowerCase(Locale.ROOT).contains(l) || s.fileName.toLowerCase(Locale.ROOT).contains(l);
    }
}
