package ai.venomstudio;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Installs the bundled native engine (llama.cpp + git) into app-private storage. */
public final class Engine {
    public static final String VERSION = "1.9.1-vulkan-opencl";
    private static final Object LOCK = new Object();

    public interface Progress { void onProgress(long done, long total, String file); }

    private Engine() {}

    public static File dir(Context c) {
        return new File(c.getFilesDir(), "engine");
    }

    public static File binDir(Context c) { return new File(dir(c), "bin"); }
    public static File libDir(Context c) { return new File(dir(c), "lib"); }
    public static File llamaServer(Context c) { return new File(binDir(c), "llama-server"); }
    public static File git(Context c) { return new File(binDir(c), "git"); }
    public static File sdCli(Context c) {
        File primary = new File(binDir(c), "sd-cli");
        if (primary.isFile()) return primary;
        for (File f : sdCliCandidates(c)) if (f.isFile()) return f;
        return primary;
    }

    /** Make sure bundled binaries are executable (updates can drop the exec bit). */
    public static void ensureExecutable(Context c) {
        try {
            File[] bins = new File[] {
                new File(binDir(c), "sd-cli"), new File(binDir(c), "sd-cli-vulkan"),
                new File(binDir(c), "sd-cli-opencl"), new File(binDir(c), "sd-cli-mnn"),
                llamaServer(c), git(c)
            };
            for (File f : bins) {
                if (f != null && f.isFile() && !f.canExecute()) {
                    f.setReadable(true, false);
                    f.setExecutable(true, false);
                }
            }
            File[] libs = libDir(c).listFiles();
            if (libs != null) for (File f : libs) if (f != null && f.isFile() && !f.canRead()) f.setReadable(true, false);
        } catch (Throwable ignored) {}
    }

    /** Ordered sd-cli variants to try (primary first). */
    public static File[] sdCliCandidates(Context c) {
        File b = binDir(c);
        return new File[] {
            new File(b, "sd-cli"),
            new File(b, "sd-cli-vulkan"),
            new File(b, "sd-cli-opencl"),
            new File(b, "sd-cli-mnn"),
        };
    }

    /** Pick best sd-cli for requested backend based on probe results. */
    public static File sdCliForBackend(Context c, String backendPref) {
        // For now prefer primary; generation probe will fallback. Keep simple and safe.
        File primary = sdCli(c);
        if (primary.isFile()) return primary;
        for (File f : sdCliCandidates(c)) if (f.isFile()) return f;
        return primary;
    }

    public static boolean installed(Context c) {
        return llamaServer(c).isFile() && llamaServer(c).length() > 1000;
    }

    public static boolean imageInstalled(Context c) {
        for (File f : sdCliCandidates(c)) {
            if (f != null && f.isFile() && f.length() > 1000) return true;
        }
        return false;
    }

    public static boolean gitInstalled(Context c) {
        return git(c).isFile() && git(c).length() > 1000;
    }

    public static void install(Context c, Progress p) throws IOException {
        synchronized (LOCK) {
            File marker0 = new File(dir(c), ".installed");
            boolean fresh = false;
            try {
                if (marker0.isFile()) {
                    byte[] bb = new byte[64];
                    java.io.FileInputStream fi = new java.io.FileInputStream(marker0);
                    int nn = fi.read(bb); fi.close();
                    fresh = nn > 0 && new String(bb, 0, nn, "UTF-8").trim().equals(VERSION);
                }
            } catch (Exception ignored) {}
            if (installed(c) && imageInstalled(c) && fresh) {
                ensureExecutable(c);
                if (p != null) p.onProgress(1, 1, "ready");
                return;
            }
            AssetManager am = c.getAssets();
            List<String> files = new ArrayList<>();
            walk(am, "engine", "", files);
            long total = files.size();
            long done = 0;
            File root = dir(c);
            if (!root.exists()) root.mkdirs();
            for (String rel : files) {
                File out = new File(root, rel);
                File parent = out.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                copy(am, "engine/" + rel, out);
                if (rel.startsWith("bin/") || rel.startsWith("libexec/") || rel.endsWith(".so")) {
                    out.setReadable(true, false);
                    out.setExecutable(true, false);
                    try { Runtime.getRuntime().exec(new String[]{"chmod", "755", out.getAbsolutePath()}).waitFor(); } catch (Exception ignored) {}
                }
                done++;
                if (p != null) p.onProgress(done, total, rel);
            }
            File marker = new File(root, ".installed");
            try (FileOutputStream fo = new FileOutputStream(marker)) {
                fo.write(VERSION.getBytes("UTF-8"));
            }
            try { ImageClient.clearProbeCache(); } catch (Throwable ignored) {}
            if (p != null) p.onProgress(total, total, "ready");
        }
    }

    private static void walk(AssetManager am, String base, String prefix, List<String> out) throws IOException {
        String path = prefix.isEmpty() ? base : base + "/" + prefix;
        String[] names = am.list(path);
        if (names == null) return;
        for (String n : names) {
            String rel = prefix.isEmpty() ? n : prefix + "/" + n;
            String[] children = am.list(base + "/" + rel);
            if (children != null && children.length > 0) {
                walk(am, base, rel, out);
            } else {
                out.add(rel);
            }
        }
    }

    private static void copy(AssetManager am, String asset, File out) throws IOException {
        InputStream in = am.open(asset, AssetManager.ACCESS_STREAMING);
        OutputStream os = new FileOutputStream(out);
        byte[] buf = new byte[65536];
        int n;
        try {
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            try { os.close(); } catch (Exception ignored) {}
        }
    }

    public static Map<String, String> env(Context c) {
        Map<String, String> e = new HashMap<>();
        File root = dir(c);
        File home = new File(c.getFilesDir(), "home");
        if (!home.exists()) home.mkdirs();
        String ld = libDir(c).getAbsolutePath()
                + ":/system/vendor/lib64:/vendor/lib64:/system/lib64:/system/lib64/egl";
        String prevLd = System.getenv("LD_LIBRARY_PATH");
        if (prevLd != null && !prevLd.isEmpty()) ld = ld + ":" + prevLd;
        e.put("LD_LIBRARY_PATH", ld);
        // Helps some Vulkan/OpenCL loaders on Android
        e.put("VK_ICD_FILENAMES", "/system/vendor/etc/vulkan/icd.d:/vendor/etc/vulkan/icd.d");
        e.put("GGML_VULKAN_DEVICE", "0");
        e.put("PATH", binDir(c).getAbsolutePath() + ":/system/bin:/system/xbin:/vendor/bin");
        e.put("HOME", home.getAbsolutePath());
        e.put("TMPDIR", c.getCacheDir().getAbsolutePath());
        e.put("GIT_EXEC_PATH", new File(root, "libexec/git-core").getAbsolutePath());
        e.put("GIT_TEMPLATE_DIR", new File(root, "share/git-core/templates").getAbsolutePath());
        e.put("GIT_SSL_CAINFO", new File(root, "etc/cert.pem").getAbsolutePath());
        e.put("GIT_TERMINAL_PROMPT", "0");
        e.put("GIT_AUTHOR_NAME", "VenomStudio");
        e.put("GIT_AUTHOR_EMAIL", "offline@venomstudio.local");
        e.put("GIT_COMMITTER_NAME", "VenomStudio");
        e.put("GIT_COMMITTER_EMAIL", "offline@venomstudio.local");
        return e;
    }

    public static void applyEnv(ProcessBuilder pb, Context c) {
        pb.environment().putAll(env(c));
    }
}
