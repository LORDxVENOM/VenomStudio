package ai.venomstudio;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads a folder or a zip archive and reports what is inside it:
 * AI model files (with header inspection) and Minecraft content
 * (worlds, resource/behavior packs, addons, mods, plugins, settings).
 */
public final class MinecraftScan {
    private static final int MAX_ENTRIES = 4000;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_MODEL_READS = 10;
    private static final long MAX_MODEL_HEADER = 8L * 1024 * 1024;

    private static final String[] MODEL_EXT = {
            ".gguf", ".litertlm", ".tflite", ".safetensors", ".onnx", ".ggml",
            ".pt", ".pth", ".ckpt", ".pkl", ".h5", ".pb", ".mlmodel", ".engine"
    };
    private static final String[] ARCHIVE_EXT = {
            ".zip", ".jar", ".mcpack", ".mcaddon", ".mcworld", ".mctemplate", ".gz", ".rar", ".7z"
    };

    private MinecraftScan() {}

    public static JSONObject scan(String path) {
        long t0 = System.currentTimeMillis();
        JSONObject out = new JSONObject();
        try {
            if (path == null || path.trim().isEmpty()) throw new Exception("Pick a folder or a zip first");
            File f = new File(path.trim());
            if (!f.exists()) throw new Exception("Not found: " + path);

            Collector col = new Collector();
            if (f.isDirectory()) walk(f, f, col, 0);
            else if (isArchive(f.getName())) zip(f, col);
            else throw new Exception("That is not a folder or a supported archive (.zip / .jar / .mcpack / .mcaddon)");

            out.put("ok", true);
            out.put("type", f.isDirectory() ? "folder" : "archive");
            out.put("path", f.getAbsolutePath());
            out.put("name", f.getName());
            out.put("files", col.files);
            out.put("size", col.size);
            out.put("sizeText", ModelStore.human(col.size));
            out.put("aiModels", col.models);
            out.put("minecraft", col.minecraftJson());
            out.put("other", col.otherJson(120));
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("text", summary(f, col));
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
            } catch (Exception ignored) {}
        }
        return out;
    }

    // ------------------------------------------------------------ walking

    private static void walk(File root, File dir, Collector col, int depth) {
        if (col.files >= MAX_ENTRIES || depth > MAX_DEPTH) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        // folders first so worlds/packs read naturally
        java.util.Arrays.sort(kids, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                boolean ad = a.isDirectory(), bd = b.isDirectory();
                if (ad != bd) return ad ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File k : kids) {
            if (col.files >= MAX_ENTRIES) return;
            String n = k.getName();
            if (n.startsWith(".") && !n.equals(".minecraft")) {
                if (k.isDirectory()) continue;
            }
            if (k.isDirectory()) {
                col.noteDir(k);
                walk(root, k, col, depth + 1);
            } else {
                col.add(k, rel(root, k));
            }
        }
    }

    private static String rel(File root, File f) {
        try {
            String r = root.getAbsolutePath();
            String a = f.getAbsolutePath();
            return a.startsWith(r + "/") ? a.substring(r.length() + 1) : f.getName();
        } catch (Exception e) { return f.getName(); }
    }

    private static void zip(File f, Collector col) {
        ZipFile zf = null;
        try {
            zf = new ZipFile(f);
            java.util.Enumeration<? extends ZipEntry> en = zf.entries();
            int reads = 0;
            while (en.hasMoreElements() && col.files < MAX_ENTRIES) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) { col.noteDirName(e.getName()); continue; }
                col.files++;
                long size = e.getSize();
                if (size > 0) col.size += size;
                String name = e.getName();
                String base = baseName(name);
                String group = classify(name, base);

                if (isModel(base) && reads < MAX_MODEL_READS && size <= MAX_MODEL_HEADER) {
                    reads++;
                    InputStream in = zf.getInputStream(e);
                    try {
                        JSONObject info = ModelInfo.describeStream(base, size > 0 ? size : 0, in);
                        info.put("entry", name);
                        col.models.put(info);
                    } catch (Throwable ignored) { col.noteModelName(base, size); }
                    finally { try { in.close(); } catch (Exception ignored) {} }
                } else if (isModel(base)) {
                    col.noteModelName(base, size);
                }

                if (group != null) col.noteMinecraft(group, name);
                else col.noteOther(name, size);
            }
        } catch (Throwable e) {
            try { col.error = e.getMessage(); } catch (Exception ignored) {}
        } finally {
            try { if (zf != null) zf.close(); } catch (Exception ignored) {}
        }
    }

    // -------------------------------------------------------- classification

    private static boolean isArchive(String n) {
        String l = n.toLowerCase(Locale.US);
        for (String e : ARCHIVE_EXT) if (l.endsWith(e)) return true;
        return false;
    }

    private static boolean isModel(String n) {
        String l = n.toLowerCase(Locale.US);
        for (String e : MODEL_EXT) if (l.endsWith(e)) return true;
        if (l.equals("config.json") || l.equals("tokenizer.json") || l.equals("tokenizer.model")
                || l.equals("gguf-config.json") || l.equals("model.index.json")) return true;
        return false;
    }

    private static String baseName(String path) {
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }

    /** Returns the Minecraft bucket for a path, or null when it is not Minecraft content. */
    private static String classify(String path, String base) {
        String l = path.toLowerCase(Locale.US);
        String b = base.toLowerCase(Locale.US);

        if (b.equals("level.dat") || b.equals("level.dat_old") || b.equals("session.lock")
                || b.endsWith(".mca") || b.endsWith(".mcr") || b.equals("village.dat")) return "worlds";
        if (l.contains("/region/") || l.contains("/poi/") || l.contains("/entities/")) return "worlds";

        if (b.equals("pack.mcmeta")) return "resourcePacks";
        if (b.equals("manifest.json")) return "behaviorPacks";
        if (b.endsWith(".mcpack")) return "resourcePacks";
        if (b.endsWith(".mcaddon") || b.endsWith(".mcworld") || b.endsWith(".mctemplate")) return "addons";

        if (l.contains("/mods/") && (b.endsWith(".jar") || b.endsWith(".zip"))) return "mods";
        if (l.contains("/plugins/") && (b.endsWith(".jar") || b.endsWith(".yml") || b.endsWith(".yaml"))) return "mods";
        if (l.contains("/resourcepacks/") || l.contains("/resource_packs/")) return "resourcePacks";
        if (l.contains("/behaviorpacks/") || l.contains("/behavior_packs/")) return "behaviorPacks";
        if (l.contains("/shaderpacks/")) return "mods";

        if (b.equals("options.txt") || b.equals("servers.dat") || b.equals("whitelist.json")
                || b.equals("ops.json") || b.equals("banned-players.json") || b.equals("banned-ips.json")
                || b.equals("server.properties") || b.equals("video-settings.txt")
                || b.equals("usernamecache.json") || b.equals("usercache.json")) return "settings";

        if (b.equals("mods.toml") || b.equals("fabric.mod.json") || b.equals("mcmod.info")
                || b.equals("neoforge.mods.toml")) return "mods";

        return null;
    }

    // ------------------------------------------------------------ collector

    private static final class Collector {
        int files;
        long size;
        String error;
        final JSONArray models = new JSONArray();
        final Map<String, List<String>> mc = new LinkedHashMap<>();
        final List<String> other = new ArrayList<>();
        long otherSize;

        void add(File f, String relPath) {
            files++;
            long len = f.length();
            size += len;
            String base = f.getName();
            String group = classify("/" + relPath.replace('\\', '/'), base);
            if (group == null) group = classify(relPath.replace('\\', '/'), base);

            if (isModel(base)) {
                if (models.length() < MAX_MODEL_READS && len <= MAX_MODEL_HEADER) {
                    try { models.put(ModelInfo.describe(f)); }
                    catch (Throwable t) { noteModelName(base, len); }
                } else noteModelName(base, len);
                return;
            }
            if (group != null) { noteMinecraft(group, relPath); return; }
            noteOther(relPath, len);
        }

        void noteModelName(String name, long len) {
            try {
                JSONObject o = new JSONObject();
                o.put("name", name);
                o.put("size", len);
                o.put("sizeText", ModelStore.human(len));
                o.put("format", ModelStore.formatOf(name));
                o.put("details", new JSONArray());
                models.put(o);
            } catch (Exception ignored) {}
        }

        void noteDir(File f) {
            String n = f.getName().toLowerCase(Locale.US);
            if (n.equals("mods") || n.equals("plugins") || n.equals("resourcepacks")
                    || n.equals("behaviorpacks") || n.equals("shaderpacks")) {
                noteMinecraft(n.equals("mods") || n.equals("plugins") || n.equals("shaderpacks") ? "mods"
                        : (n.equals("resourcepacks") ? "resourcePacks" : "behaviorPacks"), f.getAbsolutePath());
            }
        }

        void noteDirName(String path) {
            String n = baseName(path.replaceAll("/+$", "")).toLowerCase(Locale.US);
            if (n.isEmpty()) return;
            if (n.equals("mods") || n.equals("plugins")) noteMinecraft("mods", path);
            else if (n.equals("resourcepacks")) noteMinecraft("resourcePacks", path);
            else if (n.equals("behaviorpacks")) noteMinecraft("behaviorPacks", path);
        }

        void noteMinecraft(String group, String path) {
            List<String> l = mc.get(group);
            if (l == null) { l = new ArrayList<>(); mc.put(group, l); }
            if (!l.contains(path) && l.size() < 400) l.add(path);
        }

        void noteOther(String path, long len) {
            otherSize += len;
            if (other.size() < 120) other.add(path);
        }

        JSONObject minecraftJson() throws Exception {
            JSONObject o = new JSONObject();
            int total = 0;
            for (Map.Entry<String, List<String>> e : mc.entrySet()) {
                JSONArray a = new JSONArray();
                List<String> sorted = new ArrayList<>(e.getValue());
                Collections.sort(sorted);
                for (String s : sorted) a.put(s);
                o.put(e.getKey(), a);
                total += e.getValue().size();
            }
            o.put("total", total);
            return o;
        }

        JSONArray otherJson(int max) throws Exception {
            JSONArray a = new JSONArray();
            List<String> sorted = new ArrayList<>(other);
            Collections.sort(sorted);
            int n = 0;
            for (String s : sorted) { if (n++ >= max) break; a.put(s); }
            return a;
        }
    }

    // -------------------------------------------------------------- summary

    private static String summary(File f, Collector col) {
        StringBuilder sb = new StringBuilder();
        sb.append("Project \"").append(f.getName()).append("\" (")
          .append(f.isDirectory() ? "folder" : "archive").append("): ")
          .append(col.files).append(" files, ").append(ModelStore.human(col.size)).append(".");

        if (col.models.length() > 0) {
            sb.append("\nAI models found: ");
            for (int i = 0; i < col.models.length(); i++) {
                JSONObject m = col.models.optJSONObject(i);
                if (m == null) continue;
                if (i > 0) sb.append("; ");
                sb.append(m.optString("name")).append(" (").append(m.optString("format", "?"))
                  .append(", ").append(m.optString("sizeText", ""));
                String arch = m.optString("architecture", "");
                if (!arch.isEmpty()) sb.append(", ").append(arch);
                String q = m.optString("quant", "");
                if (!q.isEmpty()) sb.append(", ").append(q);
                sb.append(")");
            }
        } else {
            sb.append("\nNo AI model files detected.");
        }

        String[] groups = {"worlds", "resourcePacks", "behaviorPacks", "addons", "mods", "settings"};
        String[] labels = {"Minecraft worlds", "resource packs", "behavior packs", "addons", "mods/plugins", "world settings"};
        boolean any = false;
        for (int g = 0; g < groups.length; g++) {
            List<String> l = col.mc.get(groups[g]);
            if (l == null || l.isEmpty()) continue;
            if (!any) { sb.append("\nMinecraft content: "); any = true; }
            else sb.append("; ");
            sb.append(labels[g]).append(" (").append(l.size()).append("): ");
            for (int i = 0; i < Math.min(3, l.size()); i++) {
                if (i > 0) sb.append(", ");
                sb.append(l.get(i));
            }
            if (l.size() > 3) sb.append(" +").append(l.size() - 3).append(" more");
        }
        if (!any) sb.append("\nNo Minecraft worlds, packs or mods detected in this source.");
        return sb.toString();
    }
}
