package ai.venomstudio;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** Owns the llama.cpp server process. */
public final class LlamaServer {
    public static final int PORT = 8081;
    private static final Object LOCK = new Object();
    private static Process proc;
    private static String loadedPath = "";
    private static String loadedName = "";
    private static int loadedCtx = 4096;
    private static final StringBuilder log = new StringBuilder();
    private static FileOutputStream logFile;

    public interface Progress { void onProgress(String message, int percent); }

    public static final class Result {
        public boolean ok;
        public String error = "";
        public long loadMs;
        public String name = "";
    }

    private LlamaServer() {}

    public static synchronized boolean running() {
        Process p = proc;
        return p != null && p.isAlive();
    }

    public static synchronized String loadedPath() { return loadedPath; }
    public static synchronized String loadedName() { return loadedName; }
    public static synchronized int loadedCtx() { return loadedCtx; }

    public static Result start(Context c, String modelPath, int ctx, int threads, Progress cb) {
        synchronized (LOCK) {
            Result r = new Result();
            File model = new File(modelPath);
            if (!model.isFile()) {
                r.error = "Model file not found: " + modelPath;
                return r;
            }
            if (!Engine.installed(c)) {
                r.error = "Inference engine is not installed";
                return r;
            }
            stopInternal();
            long t0 = System.currentTimeMillis();
            try {
                List<String> cmd = new ArrayList<>();
                cmd.add(Engine.llamaServer(c).getAbsolutePath());
                cmd.add("-m"); cmd.add(model.getAbsolutePath());
                cmd.add("--host"); cmd.add("127.0.0.1");
                cmd.add("--port"); cmd.add(String.valueOf(PORT));
                cmd.add("-c"); cmd.add(String.valueOf(RustCore.clampCtx(ctx, Math.max(512, ctx))));
                cmd.add("-t"); cmd.add(String.valueOf(RustCore.clampThreads(threads, Math.max(1, threads))));
                cmd.add("-b"); cmd.add("256");
                cmd.add("-ngl"); cmd.add("0");
                cmd.add("--no-webui");
                ProcessBuilder pb = new ProcessBuilder(cmd);
                Engine.applyEnv(pb, c);
                pb.directory(Settings.workspaceDir(c));
                pb.redirectErrorStream(true);
                log.setLength(0);
                File lf = new File(c.getFilesDir(), "llama-server.log");
                logFile = new FileOutputStream(lf, false);
                proc = pb.start();
                final Process p = proc;
                Thread reader = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                            String line;
                            while ((line = br.readLine()) != null) {
                                synchronized (log) {
                                    log.append(line).append('\n');
                                    if (log.length() > 24000) log.delete(0, log.length() - 18000);
                                }
                                try {
                                    if (logFile != null) {
                                        logFile.write((line + "\n").getBytes("UTF-8"));
                                        logFile.flush();
                                    }
                                } catch (Exception ignored) {}
                                if (cb != null) {
                                    String m = line.trim();
                                    if (m.length() > 160) m = m.substring(0, 160);
                                    cb.onProgress(m, 0);
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                }, "llama-log");
                reader.setDaemon(true);
                reader.start();

                int waited = 0;
                if (!p.isAlive()) {
                    r.error = "Engine stopped while loading.\n" + tail(6);
                    stopInternal();
                    r.loadMs = System.currentTimeMillis() - t0;
                    return r;
                }
                JSONObject minfo = null;
                String arch = "";
                try { minfo = ModelInfo.describe(model); } catch (Exception ignored) {}
                try { arch = minfo == null ? "" : minfo.optString("architecture", ""); } catch (Exception ignored) {}
                String support = RustCore.ggufArchSupport(arch == null ? "" : arch, ggufArchSupportJava(arch));
                if (!"ok".equals(support)) {
                    stopInternal();
                    if ("auraflow".equals(support)) {
                        r.error = model.getName() + " is an image-generation diffusion model (AuraFlow), "
                                + "not a text chat model. The bundled image engine does not support AuraFlow; "
                                + "use a Stable Diffusion 1.5 / SDXL GGUF in the Images tab. Nothing was loaded.";
                    } else if ("diffusion".equals(support)) {
                        r.error = model.getName() + " is an image-generation diffusion model, not a text chat model. "
                                + "Open the Images tab to generate pictures with it. Nothing was loaded.";
                    } else {
                        r.error = "Could not load " + model.getName() + ": architecture '"
                                + (arch == null ? "" : arch.trim()) + "' is not supported by the bundled inference engine for text chat."
                                + " This looks like a model file that is not a text LLM — if you expected a chat model, "
                                + "please use a GGUF text model (for example Qwen, Llama or Gemma).";
                    }
                    r.error += "\nEngine output: " + tail(4);
                    r.loadMs = System.currentTimeMillis() - t0;
                    return r;
                }
                while (waited < 240000) {
                    if (!p.isAlive()) {
                        r.error = "Engine stopped while loading.\n" + tail(6);
                        stopInternal();
                        r.loadMs = System.currentTimeMillis() - t0;
                        return r;
                    }
                    if (health()) {
                        loadedPath = model.getAbsolutePath();
                        loadedName = model.getName();
                        loadedCtx = RustCore.clampCtx(ctx, Math.max(512, ctx));
                        r.ok = true;
                        r.name = loadedName;
                        r.loadMs = System.currentTimeMillis() - t0;
                        if (cb != null) cb.onProgress("Model loaded", 100);
                        return r;
                    }
                    try { Thread.sleep(450); } catch (InterruptedException ignored) {}
                    waited += 450;
                    if (cb != null && waited % 2700 < 450) cb.onProgress("Loading model…", Math.min(95, waited / 40));
                }
                r.error = "Timed out loading model.\n" + tail(8);
                stopInternal();
                r.loadMs = System.currentTimeMillis() - t0;
                return r;
            } catch (Throwable e) {
                r.error = "Could not start engine: " + e.getMessage() + "\n" + tail(6);
                stopInternal();
                r.loadMs = System.currentTimeMillis() - t0;
                return r;
            }
        }
    }

    public static void stop(Context c) {
        synchronized (LOCK) { stopInternal(); }
    }

    private static void stopInternal() {
        Process p = proc;
        proc = null;
        loadedPath = "";
        loadedName = "";
        if (p != null) {
            try { p.destroy(); } catch (Exception ignored) {}
            try { p.waitFor(); } catch (Exception ignored) {}
            try { if (p.isAlive()) p.destroyForcibly(); } catch (Exception ignored) {}
        }
        try { if (logFile != null) logFile.close(); } catch (Exception ignored) {}
        logFile = null;
    }


    private static String ggufArchSupportJava(String arch) {
        if (arch == null || arch.trim().isEmpty()) return "ok";
        String a = arch.trim().toLowerCase(java.util.Locale.US);
        if (a.equals("llama") || a.startsWith("gpt") || a.startsWith("falcon") || a.startsWith("qwen")
                || a.startsWith("mixtral") || a.startsWith("gemma") || a.startsWith("phi") || a.startsWith("smollm")
                || a.startsWith("yi") || a.startsWith("mpt") || a.startsWith("commandr") || a.startsWith("hunyuan")
                || a.startsWith("internlm") || a.startsWith("olmo")) return "ok";
        boolean diffusion = a.equals("aura") || a.equals("auraflow")
                || a.equals("sd") || a.startsWith("sd1") || a.startsWith("sd2")
                || a.equals("sdxl") || a.startsWith("sd3") || a.startsWith("sdxs")
                || a.startsWith("flux") || a.startsWith("qwen_image") || a.startsWith("qwen-image")
                || a.startsWith("z_image") || a.startsWith("z-image") || a.startsWith("wan")
                || a.startsWith("pixart") || a.startsWith("kolors") || a.startsWith("hidream");
        if (!diffusion) return "unsupported";
        if (a.equals("aura") || a.equals("auraflow")) return "auraflow";
        return "diffusion";
    }
    public static boolean health() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://127.0.0.1:" + PORT + "/health").openConnection();
            c.setConnectTimeout(900);
            c.setReadTimeout(900);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            return code == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public static synchronized String tail(int lines) {
        String s;
        synchronized (log) { s = log.toString(); }
        String[] parts = s.split("\n");
        StringBuilder out = new StringBuilder();
        int start = Math.max(0, parts.length - lines);
        for (int i = start; i < parts.length; i++) out.append(parts[i]).append('\n');
        return out.toString().trim();
    }
}
