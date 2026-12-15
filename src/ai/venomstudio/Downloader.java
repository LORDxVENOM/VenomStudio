package ai.venomstudio;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Resumable HTTP downloads for model files, with persistence and background listeners. */
public final class Downloader {
    public interface Listener { void onEvent(JSONObject event); }

    public static final class Task {
        public String id;
        public String url;
        public String name;
        public File part;
        public File target;
        public long total;
        public long done;
        public double speed;
        public String state = "queued";
        public String error = "";
        public boolean image;
        public volatile boolean pause;
        public volatile boolean cancel;
        public volatile boolean pausedByFocus;
        public HttpURLConnection conn;
        public Thread thread;
    }

    private static final Map<String, Task> tasks = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final String PREFS = "venom_downloads";
    private static final String KEY_TASKS = "tasks";
    private static boolean restored;

    private Downloader() {}

    public static void addListener(Listener l) { if (l != null) listeners.add(l); }
    public static void removeListener(Listener l) { if (l != null) listeners.remove(l); }

    public static JSONArray list() {
        JSONArray a = new JSONArray();
        for (Task t : tasks.values()) a.put(json(t));
        return a;
    }

    public static JSONObject json(Task t) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", t.id);
            o.put("name", t.name);
            o.put("url", t.url);
            o.put("total", t.total);
            o.put("done", t.done);
            o.put("speed", Math.round(t.speed));
            o.put("state", t.state);
            o.put("error", t.error);
            o.put("target", t.target == null ? "" : t.target.getAbsolutePath());
            o.put("image", t.image);
            o.put("totalText", ModelStore.human(t.total));
            o.put("doneText", ModelStore.human(t.done));
        } catch (Exception ignored) {}
        return o;
    }

    public static Task get(String id) { return tasks.get(id); }

    /** An in-flight (downloading/paused/queued) task for the same file or URL, if any. */
    public static Task findActive(String name, String url) {
        String clean = ModelStore.sanitize(name);
        String wantedUrl = url == null ? "" : url;
        for (Task t : tasks.values()) {
            boolean java = !("done".equals(t.state) || "cancelled".equals(t.state) || "error".equals(t.state))
                    && (clean.equals(t.name) || (url != null && url.equals(t.url)));
            boolean match = RustCore.downloadActiveMatch(t.state, t.name, t.url == null ? "" : t.url, clean, wantedUrl, java);
            if (match) return t;
        }
        return null;
    }

    public static void start(Context c, String id, String url, String name) {
        start(c, id, url, name, "");
    }

    /** kind: "image" marks a diffusion/image model so Image Studio can list it. */
    public static void start(Context c, String id, String url, String name, String kind) {
        Task t = tasks.get(id);
        if (t == null) {
            t = new Task();
            t.id = id;
            t.url = url;
            t.name = ModelStore.sanitize(name);
            t.image = "image".equals(kind);
            File dl = new File(c.getFilesDir(), "downloads");
            if (!dl.exists()) dl.mkdirs();
            t.part = new File(dl, id + ".part");
            tasks.put(id, t);
        } else if ("image".equals(kind)) {
            t.image = true;
        }
        if ("downloading".equals(t.state)) return;
        t.pause = false;
        t.cancel = false;
        t.error = "";
        persist(c);
        run(c, t);
    }

    public static void resume(final Context c, final String id) {
        final Task t = tasks.get(id);
        if (t == null) return;
        t.pause = false;
        t.cancel = false;
        persist(c);
        run(c, t);
    }

    /** Recreates tasks after the process was killed while the foreground service kept downloading. */
    public static synchronized void restore(final Context c) {
        if (restored) return;
        restored = true;
        try {
            String raw = prefs(c).getString(KEY_TASKS, null);
            if (raw == null) return;
            JSONArray arr = new JSONArray(raw);
            File dl = new File(c.getFilesDir(), "downloads");
            if (!dl.exists()) dl.mkdirs();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                String url = o.optString("url", "");
                String name = o.optString("name", "");
                String state = o.optString("state", "");
                if (id.isEmpty() || url.isEmpty() || "done".equals(state) || "cancelled".equals(state)) continue;
                Task t = new Task();
                t.id = id;
                t.url = url;
                t.name = ModelStore.sanitize(name);
                t.image = o.optBoolean("image", false);
                t.part = new File(dl, id + ".part");
                t.state = "paused";
                tasks.put(id, t);
                if ("downloading".equals(state)) run(c, t);
            }
        } catch (Exception ignored) {}
    }

    public static boolean active() {
        for (Task t : tasks.values()) if ("downloading".equals(t.state)) return true;
        return false;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void persist(Context c) {
        try {
            JSONArray arr = new JSONArray();
            for (Task t : tasks.values()) {
                if ("done".equals(t.state) || "cancelled".equals(t.state)) continue;
                JSONObject o = new JSONObject();
                o.put("id", t.id);
                o.put("url", t.url);
                o.put("name", t.name);
                o.put("state", "downloading".equals(t.state) ? "downloading" : "paused");
                arr.put(o);
            }
            prefs(c).edit().putString(KEY_TASKS, arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static void run(final Context c, final Task t) {
        t.state = "downloading";
        emit(c, t);
        t.thread = new Thread(new Runnable() {
            @Override public void run() {
                InputStream in = null;
                FileOutputStream out = null;
                long lastTime = System.currentTimeMillis();
                long lastDone = 0;
                try {
                    long existing = t.part.exists() ? t.part.length() : 0;
                    HttpURLConnection conn = (HttpURLConnection) new URL(t.url).openConnection();
                    t.conn = conn;
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    conn.setInstanceFollowRedirects(true);
                    conn.setRequestProperty("User-Agent", "VenomStudio/1.0 (Android; offline model manager)");
                    conn.setRequestProperty("Accept", "*/*");
                    if (existing > 0) conn.setRequestProperty("Range", "bytes=" + existing + "-");
                    int code = conn.getResponseCode();
                    if (code == 416) { finish(c, t); return; }
                    if (code != 200 && code != 206) throw new Exception("HTTP " + code + " " + conn.getResponseMessage());
                    long len = conn.getContentLengthLong();
                    if (code == 200) { existing = 0; t.done = 0; }
                    t.total = len > 0 ? existing + len : 0;
                    t.done = existing;
                    in = conn.getInputStream();
                    out = new FileOutputStream(t.part, existing > 0);
                    byte[] buf = new byte[262144];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (t.cancel) throw new InterruptedException("cancelled");
                        if (t.pause) { t.state = "paused"; emit(c, t); return; }
                        out.write(buf, 0, n);
                        t.done += n;
                        long now = System.currentTimeMillis();
                        if (now - lastTime >= 500) {
                            t.speed = (t.done - lastDone) * 1000.0 / (now - lastTime);
                            lastTime = now;
                            lastDone = t.done;
                            emit(c, t);
                        }
                    }
                    out.flush(); out.close(); out = null;
                    in.close(); in = null;
                    if (t.total > 0 && t.done < t.total) {
                        t.state = "paused";
                        t.speed = 0;
                        emit(c, t);
                        return;
                    }
                    finish(c, t);
                } catch (InterruptedException e) {
                    if (t.cancel) {
                        t.state = "cancelled"; t.speed = 0;
                        if (t.part != null) t.part.delete();
                    } else { t.state = "paused"; t.speed = 0; }
                    emit(c, t);
                } catch (Throwable e) {
                    if (t.pause) { t.state = "paused"; t.speed = 0; }
                    else if (t.cancel) { t.state = "cancelled"; t.speed = 0; if (t.part != null) t.part.delete(); }
                    else { t.state = "error"; t.error = e.getMessage() == null ? e.toString() : e.getMessage(); t.speed = 0; }
                    emit(c, t);
                } finally {
                    try { if (in != null) in.close(); } catch (Exception ignored) {}
                    try { if (out != null) out.close(); } catch (Exception ignored) {}
                    try { if (t.conn != null) t.conn.disconnect(); } catch (Exception ignored) {}
                    t.conn = null;
                }
            }
        }, "venom-download-" + t.id);
        t.thread.start();
    }

    private static void finish(Context c, Task t) {
        try {
            File target = ModelStore.uniqueTarget(c, t.name);
            if (!t.part.renameTo(target)) {
                FileInputStream fi = new FileInputStream(t.part);
                FileOutputStream fo = new FileOutputStream(target);
                byte[] b = new byte[262144]; int n;
                while ((n = fi.read(b)) > 0) fo.write(b, 0, n);
                fi.close(); fo.close();
                t.part.delete();
            }
            t.target = target;
            t.done = target.length();
            if (t.total <= 0) t.total = t.done;
            t.state = "done";
            t.speed = 0;
            emit(c, t);
        } catch (Throwable e) {
            t.state = "error";
            t.error = "Could not save model: " + e.getMessage();
            emit(c, t);
        }
    }

    public static void pause(String id) {
        Task t = tasks.get(id);
        if (t == null) return;
        t.pause = true;
        try { if (t.conn != null) t.conn.disconnect(); } catch (Exception ignored) {}
    }

    /** Pause active downloads for Focus Mode (only these will be auto-resumed). */
    public static void pauseAllForFocus() {
        for (Task t : tasks.values()) {
            if ("downloading".equals(t.state) || "queued".equals(t.state)) {
                t.pausedByFocus = true;
                t.pause = true;
                try { if (t.conn != null) t.conn.disconnect(); } catch (Exception ignored) {}
            }
        }
    }

    /** Resume only downloads that were paused by Focus Mode. */
    public static void resumeFocusPaused(Context c) {
        for (Task t : tasks.values()) {
            if (t.pausedByFocus && "paused".equals(t.state)) {
                t.pausedByFocus = false;
                t.pause = false;
                t.cancel = false;
                t.error = "";
                run(c, t);
            } else if (t.pausedByFocus) {
                t.pausedByFocus = false;
            }
        }
    }

    public static void cancel(Context c, String id) {
        Task t = tasks.get(id);
        if (t == null) return;
        t.cancel = true;
        try { if (t.conn != null) t.conn.disconnect(); } catch (Exception ignored) {}
        t.state = "cancelled";
        try { if (t.part != null) t.part.delete(); } catch (Exception ignored) {}
        emit(c, t);
    }

    public static void remove(Context c, String id) {
        Task t = tasks.remove(id);
        if (t == null) return;
        t.cancel = true;
        try { if (t.conn != null) t.conn.disconnect(); } catch (Exception ignored) {}
        try { if (t.part != null) t.part.delete(); } catch (Exception ignored) {}
        persist(c);
    }

    private static void emit(Context c, Task t) {
        persist(c);
        JSONObject o = json(t);
        try { o.put("type", "download"); } catch (Exception ignored) {}
        for (Listener l : listeners) {
            try { l.onEvent(o); } catch (Exception ignored) {}
        }
    }
}
