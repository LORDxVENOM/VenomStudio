package ai.venomstudio;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.StatFs;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Finds, imports and describes local model files. */
public final class ModelStore {
    public interface Progress { void onProgress(long done, long total, String name); }

    public static final class Info {
        public File file;
        public String name;
        public String format;
        public long size;
        public long modified;
        public String sizeText() { return human(size); }
        public JSONObject json() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("path", file.getAbsolutePath());
                o.put("format", format);
                o.put("size", size);
                o.put("sizeText", human(size));
                o.put("modified", modified);
                o.put("dir", file.getParent());
                o.put("vision", "GGUF".equals(format) && LlamaServer.findMmproj(file) != null);
            } catch (Exception ignored) {}
            return o;
        }
    }

    private ModelStore() {}

    public static String formatOf(String name) {
        // Vision projectors are companion files, never chat models. Check before
        // the Rust mirror so it never reports them as a plain GGUF.
        if (isProjector(name)) return "Projector";
        if (RustCore.isLoaded()) return RustCore.formatOf(name, "Unknown");
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        if (isCacheFile(n)) return "Unknown";
        if (n.endsWith(".gguf")) return "GGUF";
        if (n.endsWith(".tflite") || n.endsWith(".litertlm")) return "LiteRT";
        return "Unknown";
    }

    /** Vision projectors (mmproj-*.gguf) accompany a vision model, not chat models. */
    public static boolean isProjector(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.US);
        return n.startsWith("mmproj") && n.endsWith(".gguf");
    }

    /** LiteRT writes *.xnnpack_cache files next to a model — they are not models. */
    public static boolean isCacheFile(String name) {
        if (RustCore.isLoaded()) return RustCore.isCacheFile(name, false);
        return name != null && name.toLowerCase(Locale.US).contains(".xnnpack_cache");
    }

    public static String normalizeCacheName(String name) {
        String fb = normalizeCacheNameJava(name);
        return RustCore.normalizeCacheName(name, fb);
    }

    private static String normalizeCacheNameJava(String name) {
        if (name == null) return "model.xnnpack_cache";
        String lower = name.toLowerCase(Locale.US);
        int idx = lower.indexOf(".xnnpack_cache");
        if (idx >= 0) return name.substring(0, idx + ".xnnpack_cache".length());
        return name;
    }

    public static String human(long b) {
        if (RustCore.isLoaded()) return RustCore.human(b, humanJava(b));
        return humanJava(b);
    }

    private static String humanJava(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024L * 1024) return String.format(Locale.US, "%.0f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.0f MB", b / (1024.0 * 1024));
        return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024 * 1024));
    }

    private static volatile List<Info> listCache;
    private static volatile long listCacheAt;
    private static volatile String listCacheKey;

    public static void invalidate() {
        listCache = null;
        listCacheAt = 0;
        listCacheKey = null;
    }

    public static List<Info> list(Context c) {
        String key = Settings.workspace(c);
        long now = System.currentTimeMillis();
        List<Info> cached = listCache;
        if (cached != null && now - listCacheAt < 120000
                && (key == null ? listCacheKey == null : key.equals(listCacheKey))) {
            return cached;
        }
        cleanStaleCaches(c);
        List<Info> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<File> roots = new ArrayList<>();
        roots.add(Settings.ggufDir(c));
        roots.add(Settings.litertDir(c));
        roots.add(Settings.workspaceDir(c));
        roots.add(new File("/storage/emulated/0/Models"));
        roots.add(new File("/storage/emulated/0/Download"));
        roots.add(new File("/storage/emulated/0/VenomStudio/models"));
        File ext = c.getExternalFilesDir(null);
        if (ext != null) roots.add(ext);
        for (File root : roots) scan(root, out, seen, 0, 2);
        out.sort(new java.util.Comparator<Info>() {
            @Override public int compare(Info a, Info b) { return Long.compare(b.modified, a.modified); }
        });
        listCache = out;
        listCacheAt = now;
        listCacheKey = key;
        return out;
    }

    /** Moves LiteRT engine cache files into LiteRT-LM/ and fixes bad suffixes. */
    private static void cleanStaleCaches(Context c) {
        try {
            java.io.File litert = Settings.litertDir(c);
            java.io.File[] dirs = new java.io.File[] {
                Settings.ggufDir(c), Settings.litertDir(c), Settings.modelsDir(c)
            };
            for (java.io.File dir : dirs) {
                java.io.File[] files = dir.listFiles();
                if (files == null) continue;
                for (java.io.File f : files) {
                    if (!f.isFile()) continue;
                    String n = f.getName();
                    if (!isCacheFile(n)) continue;
                    // Normalize name: strip accidental model suffixes like ".gguf" after ".xnnpack_cache"
                    String lower = n.toLowerCase(Locale.US);
                    String fixed = n;
                    int idx = lower.indexOf(".xnnpack_cache");
                    if (idx >= 0) fixed = n.substring(0, idx + ".xnnpack_cache".length());
                    java.io.File dest = new java.io.File(litert, fixed);
                    if (f.getAbsolutePath().equals(dest.getAbsolutePath())) continue;
                    if (dest.exists()) { try { f.delete(); } catch (Exception ignored) {} continue; }
                    boolean moved = false;
                    try { moved = f.renameTo(dest); } catch (Exception ignored) {}
                    if (!moved) {
                        try {
                            java.io.FileInputStream fi = new java.io.FileInputStream(f);
                            java.io.FileOutputStream fo = new java.io.FileOutputStream(dest);
                            byte[] b = new byte[65536]; int k;
                            while ((k = fi.read(b)) > 0) fo.write(b, 0, k);
                            fi.close(); fo.close();
                            f.delete();
                        } catch (Exception ignored) {}
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private static void scan(File dir, List<Info> out, Set<String> seen, int depth, int maxDepth) {
        if (dir == null || depth > maxDepth || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                if (!f.getName().startsWith(".")) scan(f, out, seen, depth + 1, maxDepth);
                continue;
            }
            String fmt = formatOf(f.getName());
            if (fmt.equals("Unknown") || fmt.equals("Projector")) continue;
            String canon;
            try { canon = f.getCanonicalPath(); } catch (Exception e) { canon = f.getAbsolutePath(); }
            if (!seen.add(canon)) continue;
            Info i = new Info();
            i.file = f;
            i.name = f.getName();
            i.format = fmt;
            i.size = f.length();
            i.modified = f.lastModified();
            out.add(i);
        }
    }

    public static Info info(File f) {
        if (f == null || !f.isFile()) return null;
        String fmt = formatOf(f.getName());
        if (fmt.equals("Unknown")) return null;
        Info i = new Info();
        i.file = f;
        i.name = f.getName();
        i.format = fmt;
        i.size = f.length();
        i.modified = f.lastModified();
        return i;
    }

    public static String displayName(Context c, Uri uri) {
        String name = null;
        try {
            ContentResolver cr = c.getContentResolver();
            Cursor cur = cr.query(uri, null, null, null, null);
            if (cur != null) {
                int idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (cur.moveToFirst() && idx >= 0) name = cur.getString(idx);
                cur.close();
            }
        } catch (Exception ignored) {}
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
            if (name == null) name = "model.gguf";
        }
        String java = displayNameCleanJava(name);
        return RustCore.cleanDisplayName(name, java);
    }

    private static String displayNameCleanJava(String name) {
        if (name == null) return "model.gguf";
        String n = name;
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        n = n.trim();
        return n.isEmpty() ? "model.gguf" : n;
    }

    public static long uriSize(Context c, Uri uri) {
        try {
            ContentResolver cr = c.getContentResolver();
            Cursor cur = cr.query(uri, null, null, null, null);
            if (cur != null) {
                int idx = cur.getColumnIndex(OpenableColumns.SIZE);
                if (cur.moveToFirst() && idx >= 0) {
                    long s = cur.getLong(idx);
                    cur.close();
                    return s;
                }
                cur.close();
            }
        } catch (Exception ignored) {}
        return 0;
    }

    public static String sanitize(String name) {
        if (name == null || name.trim().isEmpty()) name = "model.gguf";
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[^A-Za-z0-9._ ()\\[\\]-]", "_").trim();
        if (name.isEmpty()) name = "model.gguf";
        String fmt = formatOf(name);
        if (fmt.equals("Unknown") && !isCacheFile(name)) {
            // keep an extension when the picker stripped it
            name = name + ".gguf";
        }
        return name;
    }

    /** The exact destination for a model name, or null if it isn't downloaded yet. */
    public static File existingTarget(Context c, String name) {
        String fmt = formatOf(name);
        File dir = ("GGUF".equals(fmt) || "Projector".equals(fmt)) ? Settings.ggufDir(c) : Settings.litertDir(c);
        File f = new File(dir, sanitize(name));
        return f.isFile() && f.length() > 1024 ? f : null;
    }

    public static File uniqueTarget(Context c, String name) {
        String fmt0 = ModelStore.formatOf(name);
        File dir = ("GGUF".equals(fmt0) || "Projector".equals(fmt0))
                ? Settings.ggufDir(c) : Settings.litertDir(c);
        if (!dir.exists()) dir.mkdirs();
        String clean = sanitize(name);
        File f = new File(dir, clean);
        if (!f.exists()) return f;
        String base = clean;
        String ext = "";
        int dot = clean.lastIndexOf('.');
        if (dot > 0) { base = clean.substring(0, dot); ext = clean.substring(dot); }
        int n = 2;
        while (f.exists()) {
            f = new File(dir, base + " (" + n + ")" + ext);
            n++;
            if (n > 999) break;
        }
        return f;
    }

    public static Info importUri(Context c, Uri uri, String name, Progress p) throws Exception {
        if (isCacheFile(name)) {
            // Auto-place LiteRT cache files into LiteRT-LM/ for the user.
            String fixed = normalizeCacheName(name);
            File dir = Settings.litertDir(c);
            if (!dir.exists()) dir.mkdirs();
            File target = new File(dir, fixed);
            InputStream in = c.getContentResolver().openInputStream(uri);
            if (in == null) throw new Exception("Could not open the selected file");
            FileOutputStream os = new FileOutputStream(target);
            byte[] buf = new byte[131072]; int n;
            try { while ((n = in.read(buf)) > 0) os.write(buf, 0, n); }
            finally { try { in.close(); } catch (Exception ignored) {} try { os.close(); } catch (Exception ignored) {} }
            throw new Exception("Cache file placed in LiteRT-LM folder (not a model): " + fixed);
        }
        if (existingTarget(c, name) != null) throw new Exception("Already imported: " + sanitize(name));
        File target = uniqueTarget(c, name);
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("Could not open the selected file");
        long total = uriSize(c, uri);
        long done = 0;
        OutputStream os = new FileOutputStream(target);
        byte[] buf = new byte[131072];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                done += n;
                if (p != null) p.onProgress(done, total, target.getName());
            }
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            try { os.close(); } catch (Exception ignored) {}
        }
        if (p != null) p.onProgress(done, total > 0 ? total : done, target.getName());
        return info(target);
    }

    public static Info importFile(Context c, File src, Progress p) throws Exception {
        if (isCacheFile(src.getName())) {
            String fixed = normalizeCacheName(src.getName());
            File dir = Settings.litertDir(c);
            if (!dir.exists()) dir.mkdirs();
            File target = new File(dir, fixed);
            java.io.FileInputStream fi = new java.io.FileInputStream(src);
            FileOutputStream fo = new FileOutputStream(target);
            byte[] buf = new byte[131072]; int n;
            try { while ((n = fi.read(buf)) > 0) fo.write(buf, 0, n); }
            finally { try { fi.close(); } catch (Exception ignored) {} try { fo.close(); } catch (Exception ignored) {} }
            throw new Exception("Cache file placed in LiteRT-LM folder (not a model): " + fixed);
        }
        if (existingTarget(c, src.getName()) != null) throw new Exception("Already imported: " + sanitize(src.getName()));
        File target = uniqueTarget(c, src.getName());
        InputStream in = new FileInputStream(src);
        OutputStream os = new FileOutputStream(target);
        long total = src.length();
        long done = 0;
        byte[] buf = new byte[131072];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                done += n;
                if (p != null) p.onProgress(done, total, target.getName());
            }
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            try { os.close(); } catch (Exception ignored) {}
        }
        if (p != null) p.onProgress(done, total > 0 ? total : done, target.getName());
        return info(target);
    }

    public static long freeBytes(Context c) {
        try {
            File dir = Settings.workspaceDir(c);
            if (!dir.exists()) dir = c.getFilesDir();
            StatFs s = new StatFs(dir.getAbsolutePath());
            return s.getAvailableBytes();
        } catch (Exception e) {
            return 0;
        }
    }

    public static JSONArray json(List<Info> list) {
        JSONArray a = new JSONArray();
        for (Info i : list) a.put(i.json());
        return a;
    }
}
