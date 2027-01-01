package tw.colin.shengjing;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Small settings files: one JSON object each, kept in memory and written shortly after a change. */
public final class Prefs {
    private static final Map<String, Prefs> OPEN = new HashMap<>();
    private static final ScheduledExecutorService WRITER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "prefs");
        t.setDaemon(true);
        return t;
    });

    private final File file;
    private JSONObject data;
    private boolean dirty;

    public static synchronized Prefs open(String name) {
        return OPEN.computeIfAbsent(name, n -> new Prefs(new File(AppDirs.home(), n + ".json")));
    }

    Prefs(File f) {
        file = f;
        JSONObject o = null;
        try {
            if (f.isFile()) o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            f.renameTo(new File(f.getPath() + ".bad"));             // start over, but leave the old one to look at
        }
        data = o == null ? new JSONObject() : o;
    }

    public synchronized boolean has(String k) {
        return data.has(k);
    }

    public synchronized String get(String k, String def) {
        return data.has(k) ? data.optString(k, def) : def;
    }

    public synchronized int get(String k, int def) {
        return data.optInt(k, def);
    }

    public synchronized long get(String k, long def) {
        String s = data.optString(k, "");                      // kept as text: JSON numbers lose digits of a 64-bit id
        try {
            return s.isEmpty() ? def : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public synchronized float get(String k, float def) {
        return (float) data.optDouble(k, def);
    }

    public synchronized boolean get(String k, boolean def) {
        return data.optBoolean(k, def);
    }

    /** value null: removes it. */
    public synchronized void put(String k, Object value) {
        try {
            if (value == null) data.remove(k);
            else if (value instanceof Long) data.put(k, value.toString());
            else if (value instanceof Float) data.put(k, ((Float) value).doubleValue());
            else data.put(k, value);
        } catch (JSONException e) {
            return;
        }
        later();
    }

    public synchronized void clear() {
        data = new JSONObject();
        later();
    }

    private void later() {
        if (dirty) return;
        dirty = true;
        WRITER.schedule(this::write, 300, TimeUnit.MILLISECONDS);
    }

    private void write() {
        String s;
        synchronized (this) {
            if (!dirty) return;
            dirty = false;
            s = data.toString();
        }
        save(file, s.getBytes(StandardCharsets.UTF_8));
    }

    /** Never leaves half a file behind. */
    static synchronized boolean save(File f, byte[] b) {
        Path tmp = new File(f.getPath() + ".tmp").toPath();
        try {
            Files.write(tmp, b);
            Files.move(tmp, f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Before the program ends. */
    public static synchronized void flush() {
        for (Prefs p : OPEN.values()) p.write();
    }
}
