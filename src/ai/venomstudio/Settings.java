package ai.venomstudio;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

/** Small settings store. The whole UI settings object is kept as one JSON string. */
public final class Settings {
    private static final String PREFS = "venom";
    private static final String KEY_SETTINGS = "settings_json";
    public static final String DEFAULT_WORKSPACE = "/storage/emulated/0/VenomStudio";
    public static final String GGUF_FOLDER = "GGUF";
    public static final String LITERT_FOLDER = "LiteRT-LM";

    private Settings() {}

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String defaultSettings() {
        return "{"
                + "\"onboarded\":false,"
                + "\"workspace\":\"" + DEFAULT_WORKSPACE + "\","
                + "\"theme\":\"custom\","
                + "\"accent\":\"#ff3b30\","
                + "\"bgImage\":\"1\","
                + "\"blur\":0,"
                + "\"dim\":35,"
                + "\"cardAlpha\":62,"
                + "\"fontSize\":14,"
                + "\"tabSize\":4,"
                + "\"temp\":0.7,"
                + "\"topP\":0.9,"
                + "\"maxTokens\":512,"
                + "\"systemPrompt\":\"\","
                + "\"template\":\"auto\","
                + "\"persona\":\"builder\","
                + "\"modelPath\":\"\","
                + "\"ctx\":4096,"
                + "\"threads\":4,"
                + "\"liveReload\":true,"
                + "\"sidebar\":true,"
                + "\"imageBackend\":\"auto\","
                + "\"focus\":false"
                + "}";
    }

    public static JSONObject load(Context c) {
        JSONObject out;
        try {
            out = new JSONObject(defaultSettings());
        } catch (Exception e) {
            out = new JSONObject();
        }
        try {
            String raw = prefs(c).getString(KEY_SETTINGS, null);
            if (raw != null) {
                JSONObject saved = new JSONObject(raw);
                java.util.Iterator<String> it = saved.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    out.put(k, saved.get(k));
                }
            }
        } catch (Exception ignored) {}
        try {
            String w0 = out.optString("workspace", DEFAULT_WORKSPACE);
            String w1 = migrateWorkspace(w0);
            if (!w1.equals(w0)) out.put("workspace", w1);
        } catch (Exception ignored) {}
        // Repair a saved model path that no longer exists (moved/renamed workspace folder).
        try {
            String mp = out.optString("modelPath", "");
            if (mp != null && !mp.isEmpty() && !new java.io.File(mp).isFile()) {
                String base = mp.substring(mp.lastIndexOf('/') + 1);
                if (!base.isEmpty()) {
                    String ws = out.optString("workspace", DEFAULT_WORKSPACE);
                    java.io.File modelsDir = new java.io.File(new java.io.File(ws), "models");
                    java.io.File[] candidates = new java.io.File[] {
                        new java.io.File(modelsDir, base),
                        new java.io.File(new java.io.File(modelsDir, "GGUF"), base),
                        new java.io.File(new java.io.File(modelsDir, "LiteRT-LM"), base),
                        new java.io.File(new java.io.File("/storage/emulated/0/Models", "coding"), base)
                    };
                    for (java.io.File cand : candidates) {
                        if (cand.isFile()) { out.put("modelPath", cand.getAbsolutePath()); break; }
                    }
                }
            }
        } catch (Exception ignored) {}
        try {
            migrateModelFolders(c);
        } catch (Exception ignored) {}
        return out;
    }

    /** Splits the model folder into GGUF / LiteRT-LM subfolders and cleans stale entries. */
    public static void migrateModelFolders(android.content.Context c) {
        java.io.File base = baseModelsDir(c);
        if (base == null || !base.isDirectory()) return;
        java.io.File gguf = ggufDir(c);
        java.io.File litert = litertDir(c);
        java.io.File[] top = base.listFiles();
        if (top == null) return;
        for (java.io.File f : top) {
            if (f.isDirectory()) continue;
            if (f.getName().equalsIgnoreCase(GGUF_FOLDER) || f.getName().equalsIgnoreCase(LITERT_FOLDER)) continue;
            String n = f.getName();
            String lower = n.toLowerCase(java.util.Locale.US);
            if (lower.contains(".xnnpack_cache")) {
                // Auto-place LiteRT cache files in LiteRT-LM folder (never treat as a model).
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
                continue;
            }
            String fmt = ModelStore.formatOf(n);
            if (fmt.equals("Unknown")) continue;
            try {
                if (java.util.Arrays.asList(LiteRTClient.loadedPath(), LlamaServer.loadedPath())
                        .contains(f.getAbsolutePath())) continue;
            } catch (Exception ignored) {}
            if (f.getParentFile() != null && f.getParentFile().getAbsolutePath().equals(gguf.getAbsolutePath())) continue;
            if (f.getParentFile() != null && f.getParentFile().getAbsolutePath().equals(litert.getAbsolutePath())) continue;
            java.io.File targetDir = ("GGUF".equals(fmt) || "Projector".equals(fmt)) ? gguf : litert;
            if (!targetDir.exists() && !targetDir.mkdirs()) continue;
            java.io.File target = new java.io.File(targetDir, f.getName());
            if (target.exists()) { try { f.delete(); } catch (Exception ignored) {} continue; }
            boolean moved = false;
            try { moved = f.renameTo(target); } catch (Exception ignored) {}
            if (!moved) {
                try {
                    java.io.FileInputStream fi = new java.io.FileInputStream(f);
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(target);
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] b = new byte[65536]; int k;
                    while ((k = fi.read(b)) > 0) bo.write(b, 0, k);
                    fi.close(); fo.write(bo.toByteArray()); fo.close();
                    f.delete();
                } catch (Exception ignored) {}
            }
        }
    }

    public static void save(Context c, JSONObject o) {
        try {
            prefs(c).edit().putString(KEY_SETTINGS, o.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** Selected app language code (empty if not saved yet). */
    public static String language(Context c) {
        try {
            String raw = prefs(c).getString(KEY_SETTINGS, null);
            if (raw != null) {
                String lang = new JSONObject(raw).optString("language", "").trim();
                if (!lang.isEmpty()) return lang;
            }
        } catch (Exception ignored) {}
        return "";
    }

    public static void patch(Context c, String key, Object value) {
        JSONObject o = load(c);
        try { o.put(key, value); } catch (Exception ignored) {}
        save(c, o);
    }

    /** Terminal shell: "android" (/system/bin/sh) or "linux" (real Termux via proot path mapping). */
    public static String shellMode(Context c) {
        try {
            String m = prefs(c).getString("shell_mode", "android");
            return "linux".equals(m) ? "linux" : "android";
        } catch (Exception e) { return "android"; }
    }

    public static void setShellMode(Context c, String mode) {
        prefs(c).edit().putString("shell_mode", "linux".equals(mode) ? "linux" : "android").apply();
    }

    /** Image runtime backend preference: auto | cpu | gpu | both. */
    public static String imageBackend(Context c) {
        try { return load(c).optString("imageBackend", "auto"); } catch (Exception e) { return "auto"; }
    }

    /** Focus mode: run the current task with maximum local resources. */
    public static boolean focus(Context c) {
        try { return load(c).optBoolean("focus", false); } catch (Exception e) { return false; }
    }

    /** Keeps the workspace pointing at the VenomStudio folder. */
    public static String migrateWorkspace(String w) {
        if (w == null) return DEFAULT_WORKSPACE;
        String t = w.trim();
        if (t.isEmpty()) return DEFAULT_WORKSPACE;
        return w;
    }

    public static String workspace(Context c) {
        String w = load(c).optString("workspace", DEFAULT_WORKSPACE);
        if (w == null || w.trim().isEmpty()) w = DEFAULT_WORKSPACE;
        w = migrateWorkspace(w);
        try { cachedWorkspace = w; } catch (Exception ignored) {}
        return w;
    }

    private static String cachedWorkspace = DEFAULT_WORKSPACE;

    public static java.io.File workspaceDir(Context c) {
        return new java.io.File(workspace(c));
    }

    public static java.io.File modelsDir(Context c) {
        return baseModelsDir(c);
    }

    private static java.io.File baseModelsDir(android.content.Context c) {
        String w = cachedWorkspace;
        if (w == null || w.trim().isEmpty()) w = DEFAULT_WORKSPACE;
        java.io.File d = new java.io.File(new java.io.File(w), "models");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static java.io.File ggufDir(Context c) {
        return subDir(modelsDir(c), GGUF_FOLDER);
    }

    public static java.io.File litertDir(Context c) {
        return subDir(modelsDir(c), LITERT_FOLDER);
    }

    private static java.io.File subDir(java.io.File parent, String name) {
        java.io.File d = new java.io.File(parent, name);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static boolean onboarded(Context c) {
        return load(c).optBoolean("onboarded", false);
    }

    public static java.io.File background(Context c) {
        return new java.io.File(c.getFilesDir(), "background.jpg");
    }
}
