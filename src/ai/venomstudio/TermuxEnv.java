package ai.venomstudio;

import android.content.Context;
import android.system.Os;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Installs the real Termux bootstrap (from the bundled zip asset) and runs
 * commands through proot with the Termux prefix path mapped to our app files.
 *
 * Termux hardcodes the prefix /data/data/com.termux/files/usr, so we cannot
 * install Termux directly. Instead the bootstrap is extracted into
 * <filesDir>/termux/usr and proot binds it over that path, so the Termux
 * binaries and scripts see their normal paths.
 */
public final class TermuxEnv {
    public static final String VERSION = "2026.12.13-r1+apt.android-7";
    private static final String SYMLINKS = "SYMLINKS.txt";
    private static final Object LOCK = new Object();
    private static volatile boolean repairedOnce = false;

    public interface Progress { void onProgress(long done, long total, String file); }

    private TermuxEnv() {}

    public static File dir(Context c) { return new File(c.getFilesDir(), "termux"); }
    public static File binDir(Context c) { return new File(dir(c), "bin"); }
    public static File usrDir(Context c) { return new File(dir(c), "usr"); }
    public static File homeDir(Context c) { return new File(dir(c), "home"); }
    private static File prootFile(Context c) { return new File(binDir(c), "proot"); }
    public static File proot(Context c) { return prootFile(c); }
    private static File marker(Context c) { return new File(dir(c), ".installed"); }

    private static final String TERMUX_PREFIX = "/data/data/com.termux/files/usr";
    private static final String TERMUX_HOME = "/data/data/com.termux/files/home";
    private static final String TERMUX_CACHE = "/data/data/com.termux/cache";

    public static boolean installed(Context c) {
        try {
            return new File(usrDir(c), "bin/bash").isFile()
                    && new File(usrDir(c), "bin/apt").isFile()
                    && proot(c).isFile() && proot(c).length() > 10000;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void install(Context c, Progress p) throws IOException {
        synchronized (LOCK) {
            if (installed(c) && isBootstrapVersion(c)) {
                // Repair installs extracted by older builds (missing exec bits / symlinks).
                repair(c);
                if (p != null) p.onProgress(1, 1, "ready");
                return;
            }
            installProot(c);
            extractBootstrap(c);
            if (!homeDir(c).isDirectory() && !homeDir(c).mkdirs()) {
                throw new IOException("Cannot create home dir");
            }
            writeDns(c, null);
            writeMarker(c);
            if (p != null) p.onProgress(1, 1, "ready");
        }
    }

    /** Copies the bundled proot helper binaries (proot, its loaders, libtalloc, libandroid-shmem). */
    private static void installProot(Context c) throws IOException {
        File bin = binDir(c);
        if (!bin.exists() && !bin.mkdirs()) throw new IOException("Cannot create " + bin);
        copyAsset(c, "linux/proot", new File(bin, "proot"));
        copyAsset(c, "linux/loader", new File(bin, "loader"));
        copyAsset(c, "linux/loader32", new File(bin, "loader32"));
        copyAsset(c, "linux/libtalloc.so.2", new File(bin, "libtalloc.so.2"));
        copyAsset(c, "linux/libandroid-shmem.so", new File(bin, "libandroid-shmem.so"));
        File[] bins = {new File(bin, "proot"), new File(bin, "loader"), new File(bin, "loader32")};
        for (File f : bins) if (f.isFile()) f.setExecutable(true, false);
    }

    private static boolean isBootstrapVersion(Context c) {
        try {
            byte[] b = new byte[64];
            FileInputStream in = new FileInputStream(marker(c));
            int n = in.read(b); in.close();
            return n > 0 && new String(b, 0, n, "UTF-8").trim().equals(VERSION);
        } catch (Exception e) {
            return false;
        }
    }

    private static void extractBootstrap(Context c) throws IOException {
        File usr = usrDir(c);
        if (usr.exists()) return;
        if (!usr.mkdirs()) throw new IOException("Cannot create " + usr);
        File zipFile = new File(dir(c), "termux-bootstrap.zip");
        copyAsset(c, "linux/termux-bootstrap.zip", zipFile);
        ZipFile zf = new ZipFile(zipFile);
        try {
            for (Enumeration<? extends ZipEntry> e = zf.entries(); e.hasMoreElements(); ) {
                ZipEntry en = e.nextElement();
                String n = en.getName();
                if (n.endsWith("/")) { new File(usr, n).mkdirs(); continue; }
                File out = new File(usr, n);
                if (out.getParentFile() != null && !out.getParentFile().exists()) out.getParentFile().mkdirs();
                InputStream is = zf.getInputStream(en);
                OutputStream os = new FileOutputStream(out);
                try {
                    byte[] b = new byte[1 << 16];
                    int r;
                    while ((r = is.read(b)) > 0) os.write(b, 0, r);
                } finally {
                    is.close(); os.close();
                }
                // Honor the unix exec bit stored in the zip (apt methods, helpers,
                // dpkg maintainer scripts live outside bin/). Reflection avoids
                // relying on ZipEntry.getExternalAttributes existing on old APIs.
                try {
                    java.lang.reflect.Method m = ZipEntry.class.getMethod("getExternalAttributes");
                    int mode = ((Integer) m.invoke(en)).intValue() >>> 16;
                    if ((mode & 0100) != 0) out.setExecutable(true, false);
                } catch (Throwable ignored) {}
            }
            // Termux bootstrap stores symlinks in SYMLINKS.txt: "target←link".
            ZipEntry sy = zf.getEntry(SYMLINKS);
            if (sy != null) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                InputStream is = zf.getInputStream(sy);
                byte[] b = new byte[1 << 16];
                int r;
                while ((r = is.read(b)) > 0) bo.write(b, 0, r);
                is.close();
                createSymlinks(usr, new String(bo.toByteArray(), "UTF-8"));
            }
        } finally {
            zf.close();
        }
        // Permissions: executables in bin/sbin/libexec; directories writable+executable.
        chmodRec(usr);
    }

    private static void chmodRec(File f) {
        try {
            if (f.isDirectory()) {
                f.setWritable(true, false);
                f.setExecutable(true, false);
                File[] kids = f.listFiles();
                if (kids != null) for (File k : kids) chmodRec(k);
            } else {
                f.setReadable(true, false);
                f.setWritable(true, false);
                String n = f.getAbsolutePath();
                if (n.contains("/bin/") || n.contains("/sbin/") || n.contains("/libexec/")
                        || n.contains("/lib/apt/methods/")
                        || n.endsWith("/lib/apt/apt-helper")
                        || n.endsWith("termux-bootstrap-second-stage.sh")
                        || (n.contains("/dpkg/info/") && (n.endsWith(".postinst") || n.endsWith(".preinst")
                            || n.endsWith(".postrm") || n.endsWith(".prerm")))) {
                    f.setExecutable(true, false);
                }
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Create the bootstrap symlinks exactly as SYMLINKS.txt describes them:
     * the raw target text (relative targets stay relative, absolute Termux
     * targets stay guest paths that proot resolves through the bind mount).
     * Existing links with a different target are replaced.
     */
    private static void createSymlinks(File usr, String txt) {
        for (String line : txt.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || !line.contains("←")) continue;
            int i = line.indexOf('←');
            String target = line.substring(0, i).trim();
            String link = line.substring(i + 1).trim();
            File linkFile = new File(usr, link);
            File parent = linkFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try {
                String cur = null;
                boolean isLink = true;
                try { cur = Os.readlink(linkFile.getAbsolutePath()); }
                catch (Exception ignored) { isLink = false; }
                if (isLink) {
                    if (target.equals(cur)) continue;
                    linkFile.delete();
                } else if (linkFile.exists()) {
                    continue; // a regular file already sits there; leave it
                }
                Os.symlink(target, linkFile.getAbsolutePath());
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Repair an already-extracted bootstrap: recreate symlinks from the
     * bundled zip and re-apply exec permissions. Runs once per process.
     */
    private static void repair(Context c) {
        try {
            File zipFile = new File(dir(c), "termux-bootstrap.zip");
            if (zipFile.isFile()) {
                ZipFile zf = new ZipFile(zipFile);
                try {
                    ZipEntry sy = zf.getEntry(SYMLINKS);
                    if (sy != null) {
                        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                        InputStream is = zf.getInputStream(sy);
                        byte[] b = new byte[1 << 16];
                        int r;
                        while ((r = is.read(b)) > 0) bo.write(b, 0, r);
                        is.close();
                        createSymlinks(usrDir(c), new String(bo.toByteArray(), "UTF-8"));
                    }
                } finally {
                    zf.close();
                }
            }
        } catch (Throwable ignored) {}
        try { chmodRec(usrDir(c)); } catch (Throwable ignored) {}
    }

    public static void writeDns(Context c, List<String> servers) {
        try {
            File f = new File(usrDir(c), "etc/resolv.conf");
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            List<String> lines = new ArrayList<>();
            if (servers != null) {
                for (String s : servers) if (s != null && !s.trim().isEmpty()) lines.add("nameserver " + s.trim());
            }
            if (lines.isEmpty()) { lines.add("nameserver 1.1.1.1"); lines.add("nameserver 8.8.8.8"); }
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append('\n');
            FileOutputStream os = new FileOutputStream(f);
            os.write(sb.toString().getBytes("UTF-8"));
            os.close();
        } catch (Throwable ignored) {}
    }

    /**
     * Build the proot command line that runs the Termux bash as a login shell.
     * The guest path /data/data/com.termux/files/usr is bound to our extracted copy.
     */
    public static ProcessBuilder processBuilder(Context c, String command, File hostCwd) throws IOException {
        if (!repairedOnce) {
            repairedOnce = true;
            synchronized (LOCK) { repair(c); }
        }
        File dir = dir(c);
        File usr = usrDir(c);
        File home = homeDir(c);
        // apt's cache lives outside the prefix in real Termux
        // (/data/data/com.termux/cache/apt). Bind a host dir over it too.
        File cache = new File(dir, "cache");
        new File(cache, "apt/archives/partial").mkdirs();
        File tmp = new File(dir, "tmp");
        if (!tmp.isDirectory() && !tmp.mkdirs()) throw new IOException("Cannot create tmp");
        File bin = binDir(c);
        if (!bin.isDirectory() && !bin.mkdirs()) throw new IOException("Cannot create bin");

        List<String> cmd = new ArrayList<>();
        cmd.add(proot(c).getAbsolutePath());
        cmd.add("--link2symlink");
        cmd.add("-r");
        cmd.add("/");
        cmd.add("-b");
        cmd.add(usr.getAbsolutePath() + ":" + TERMUX_PREFIX);
        cmd.add("-b");
        cmd.add(home.getAbsolutePath() + ":" + TERMUX_HOME);
        cmd.add("-b");
        cmd.add(cache.getAbsolutePath() + ":" + TERMUX_CACHE);
        cmd.add("-w");
        cmd.add(TERMUX_HOME);
        cmd.add("/data/data/com.termux/files/usr/bin/bash");
        cmd.add("-l");
        cmd.add("-c");
        cmd.add(command);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(hostCwd != null && hostCwd.isDirectory() ? hostCwd : home);
        pb.environment().remove("LD_PRELOAD");
        pb.environment().put("PROOT_TMP_DIR", tmp.getAbsolutePath());
        pb.environment().put("PROOT_NO_SECCOMP", "1");
        pb.environment().put("PROOT_LOADER", new File(bin, "loader").getAbsolutePath());
        pb.environment().put("PROOT_LOADER_32", new File(bin, "loader32").getAbsolutePath());
        String ldLib = bin.getAbsolutePath();
        String prev = pb.environment().get("LD_LIBRARY_PATH");
        pb.environment().put("LD_LIBRARY_PATH", prev == null || prev.isEmpty() ? ldLib : ldLib + ":" + prev);
        pb.environment().put("PREFIX", TERMUX_PREFIX);
        pb.environment().put("HOME", TERMUX_HOME);
        pb.environment().put("TMPDIR", TERMUX_PREFIX + "/tmp");
        pb.environment().put("PATH", TERMUX_PREFIX + "/bin");
        pb.environment().put("TERM", "xterm-256color");
        pb.redirectErrorStream(true);
        return pb;
    }

    private static void copyAsset(Context c, String asset, File out) throws IOException {
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        InputStream in = c.getAssets().open(asset);
        OutputStream os = new FileOutputStream(out);
        try {
            byte[] b = new byte[1 << 16];
            int r;
            while ((r = in.read(b)) > 0) os.write(b, 0, r);
        } finally {
            in.close(); os.close();
        }
    }

    private static String readMarker(Context c) {
        try {
            byte[] b = new byte[64];
            FileInputStream in = new FileInputStream(marker(c));
            int n = in.read(b); in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8").trim() : "";
        } catch (Exception e) {
            return "";
        }
    }



    public static void writeMarker(Context c) {
        try {
            FileOutputStream os = new FileOutputStream(marker(c));
            os.write(VERSION.getBytes("UTF-8"));
            os.close();
        } catch (Exception ignored) {}
    }
}
