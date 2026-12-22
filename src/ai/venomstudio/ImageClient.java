package ai.venomstudio;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Offline text-to-image generation through the bundled stable-diffusion.cpp CLI.
 *
 * The runtime supports SD1.x, SD2.x, SDXL, SD3, FLUX, Qwen-Image, Z-Image, Wan
 * and many other diffusion checkpoints converted to GGUF. It does NOT support
 * AuraFlow (the "aura" architecture), so those files are reported clearly
 * instead of failing with a cryptic loader error.
 */
public final class ImageClient {
    public interface Listener {
        void onProgress(JSONObject progress);
        void onDone(JSONObject result);
        void onError(String message);
    }

    private static volatile Process proc;
    private static volatile boolean cancelled;

    private ImageClient() {}

    public static File imagesDir(Context c) {
        File dir = new File(Settings.DEFAULT_WORKSPACE, "Images");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static synchronized boolean running() {
        Process p = proc;
        return p != null && p.isAlive();
    }

    public static void cancel() {
        cancelled = true;
        Process p = proc;
        if (p != null) {
            try { p.destroy(); } catch (Exception ignored) {}
        }
        proc = null;
    }

    /** path -> {mtime, size, architecture, kind}. Reading a GGUF header opens the
     *  file, so cache the result per file: rescanning a big model folder then only
     *  costs directory stats instead of reopening every checkpoint. */
    private static final java.util.concurrent.ConcurrentHashMap<String, String[]> MODEL_META =
            new java.util.concurrent.ConcurrentHashMap<String, String[]>();

    /** GGUF files that are plausible diffusion checkpoints, with support notes. */
    public static JSONArray models(Context c) {
        JSONArray out = new JSONArray();
        List<ModelStore.Info> infos = ModelStore.list(c);
        for (ModelStore.Info i : infos) {
            if (!"GGUF".equals(i.format)) continue;
            try {
                JSONObject o = i.json();
                String key = i.file.getAbsolutePath();
                String[] meta = MODEL_META.get(key);
                String arch, kind;
                if (meta != null && meta[0].equals(String.valueOf(i.modified))
                        && meta[1].equals(String.valueOf(i.size))) {
                    arch = meta[2];
                    kind = meta[3];
                } else {
                    JSONObject d = ModelInfo.describe(i.file);
                    arch = d.optString("architecture", "");
                    kind = kindOf(arch, i.name);
                    MODEL_META.put(key, new String[] {
                            String.valueOf(i.modified), String.valueOf(i.size), arch, kind
                    });
                }
                o.put("architecture", arch);
                o.put("kind", kind);
                if (kind.equals("image-unsupported")) {
                    o.put("note", "AuraFlow is not supported by the bundled diffusion engine. "
                            + "Use a single-file SD1.5 / SDXL / distilled SD GGUF instead.");
                } else if (kind.equals("image")) {
                    o.put("note", "Diffusion model — ready for image generation.");
                } else {
                    o.put("note", "Looks like a text model. Load it from the Models tab for chat.");
                }
                out.put(o);
            } catch (Throwable ignored) {}
        }
        return out;
    }


    /** Pick --backend spec. Empty string => let sd-cli auto-detect. */
    static String chooseBackend(String choice, boolean hasGpu) {
        String r = RustCore.chooseBackend(choice, hasGpu, "__JAVA__");
        if ("__AUTO__".equals(r)) return "";
        if (!"__JAVA__".equals(r)) return r == null ? "" : r;
        // Java fallback (original logic)
        String sel = choice == null ? "" : choice.trim().toLowerCase(java.util.Locale.US);
        if (sel.isEmpty() || "auto".equals(sel)) return "";
        if ("cpu".equals(sel)) return "cpu";
        if ("gpu".equals(sel)) return hasGpu ? "gpu" : "cpu";
        if ("both".equals(sel)) return hasGpu ? "diffusion=gpu,te=cpu,vae=cpu" : "cpu";
        return sel;
    }
    private static String kindOf(String arch, String name) {
        String java = kindOfJava(arch, name);
        return RustCore.imageKind(arch, name, java);
    }

    private static String kindOfJava(String arch, String name) {
        String a = arch == null ? "" : arch.toLowerCase(java.util.Locale.US);
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.US);
        if (a.equals("aura") || a.equals("auraflow") || n.contains("auraflow") || n.contains("base-v7"))
            return "image-unsupported";
        String[] hints = {"flux", "sdxl", "sd3", "sd1", "stable-diffusion", "stable_diffusion",
                "qwen-image", "qwen_image", "z-image", "z_image", "wan2", "wan_2", "pixart",
                "kolors", "hidream", "diffusion", "sd-turbo", "sdxs"};
        for (String h : hints) {
            if (a.contains(h) || n.contains(h)) return "image";
        }
        return "text";
    }

    public static void generate(final Context c, final JSONObject req, final Listener listener) {
        if (running()) {
            listener.onError("An image is already generating");
            return;
        }
        final File cli = Engine.sdCli(c);
        if (!cli.isFile()) {
            listener.onError("Image engine is not installed. Reinstall VenomStudio so the bundled image runtime is extracted.");
            return;
        }
        cancelled = false;
        Thread th = new Thread(new Runnable() {
            @Override public void run() {
                long t0 = System.currentTimeMillis();
                File outFile = null;
                try {
                    String model = req.optString("model", "");
                    String prompt = req.optString("prompt", "").trim();
                    if (model.isEmpty() || !new File(model).isFile())
                        throw new Exception("Choose an image model first");
                    if (prompt.isEmpty()) throw new Exception("Enter an image prompt");

                    int width = clamp(req.optInt("width", 512), 256, 1024);
                    int height = clamp(req.optInt("height", 512), 256, 1024);
                    int steps = clamp(req.optInt("steps", 20), 1, 60);
                    int seed = req.optInt("seed", -1);
                    int maxCores = Math.max(1, Runtime.getRuntime().availableProcessors());
                    int threads = clamp(req.optInt("threads", 10), 1, Math.max(16, maxCores));
                    double cfg = req.optDouble("cfg", 7.0);
                    String negative = req.optString("negative", "");
                    String sampling = req.optString("sampling", "");
                    String backend = req.optString("backend", Settings.imageBackend(c));

                    // Memory/storage safety guards
                    long freeStorage = storageFreeBytes(c);
                    if (freeStorage < 500L * 1024L * 1024L) {
                        throw new Exception("Not enough storage (" + ModelStore.human(freeStorage) + " free). Need at least 500 MB free.");
                    }
                    long freeRam = ramFreeBytes(c);
                    if (freeRam > 0 && freeRam < (1536L * 1024L * 1024L)) {
                        int capped = Math.min(width, 512);
                        int cappedH = Math.min(height, 512);
                        if (capped != width || cappedH != height) {
                            width = capped; height = cappedH;
                            try { JSONObject pr = new JSONObject(); pr.put("message", "Low RAM (" + ModelStore.human(freeRam) + " free) — capped to 512x512"); pr.put("phase","loading"); listener.onProgress(pr); } catch (Exception ignored) {}
                        }
                    }
                    // Thermal guard: if already throttling, reduce size by 25% (floor 512). If at floor, pause.
                    try {
                        int thermal = Bridge.currentThermalStatus();
                        if (Bridge.isThermalThrottling(thermal)) {
                            if (width <= 512 && height <= 512) {
                                throw new Exception("Paused due to thermal throttling. Let the device cool down, then retry.");
                            }
                            int nw = Math.max(512, (width * 75) / 100);
                            int nh = Math.max(512, (height * 75) / 100);
                            // round to multiple of 64 for sd-cli friendliness
                            nw = Math.max(256, (nw / 64) * 64);
                            nh = Math.max(256, (nh / 64) * 64);
                            width = nw; height = nh;
                            try { JSONObject pr = new JSONObject(); pr.put("message", "Thermal throttling — reduced to " + width + "x" + height); pr.put("phase","loading"); pr.put("throttled", true); listener.onProgress(pr); } catch (Exception ignored) {}
                        }
                    } catch (Exception e) {
                        if (e.getMessage() != null && e.getMessage().contains("Paused due to thermal")) throw e;
                    }

                    File dir = imagesDir(c);
                    if (!dir.exists()) dir.mkdirs();
                    cleanupTemp(c);
                    outFile = new File(dir, "image-" + System.currentTimeMillis() + ".png");

                    BackendChoice bc = resolveBackend(cli, c, backend, listener);
                    File useCli = (bc != null && bc.cli != null && bc.cli.isFile()) ? bc.cli : cli;
                    String effectiveBackend = (bc == null) ? null : bc.backendArg;
                    if (bc != null && bc.hasGpu) {
                        try { android.util.Log.i("VenomStudio", "Using sd-cli=" + useCli.getName() + " gpu=" + bc.gpuDev + " backend=" + effectiveBackend); } catch (Throwable ignored) {}
                    }
                    List<String> cmd = new ArrayList<String>();
                    cmd.add(useCli.getAbsolutePath());
                    cmd.add("-m"); cmd.add(model);
                    cmd.add("-p"); cmd.add(prompt);
                    if (!negative.isEmpty()) { cmd.add("-n"); cmd.add(negative); }
                    cmd.add("-W"); cmd.add(String.valueOf(width));
                    cmd.add("-H"); cmd.add(String.valueOf(height));
                    cmd.add("--steps"); cmd.add(String.valueOf(steps));
                    cmd.add("--cfg-scale"); cmd.add(String.valueOf(cfg));
                    cmd.add("-s"); cmd.add(String.valueOf(seed));
                    cmd.add("-t"); cmd.add(String.valueOf(threads));
                    if (!sampling.isEmpty()) { cmd.add("--sampling-method"); cmd.add(sampling); }
                    if (effectiveBackend != null && !effectiveBackend.trim().isEmpty()) {
                        cmd.add("--backend");
                        cmd.add(effectiveBackend.trim());
                    }
                    // Force Vulkan flash attention. ggml-vulkan's generic attention
                    // path produces structured noise on some mobile drivers (Mali),
                    // and on the engine's auto probe the first flash compile can
                    // time out on a slow phone GPU, silently leaving flash off. The
                    // generic path also materialises a QK^T matrix that at 512x512
                    // moves work to the CPU. Flash avoids both problems.
                    if (bc != null && bc.hasGpu && "vulkan".equals(bc.api)) {
                        cmd.add("--attn-type");
                        cmd.add("diffusion=flash");
                    }
                    cmd.add("-o"); cmd.add(outFile.getAbsolutePath());
                    cmd.add("-v");

                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    Engine.applyEnv(pb, c);
                    pb.directory(dir);
                    pb.redirectErrorStream(true);
                    // Initial structured progress so the UI can show 0% immediately.
                    try {
                        JSONObject pr0 = new JSONObject();
                        pr0.put("phase", "loading");
                        pr0.put("message", "Loading model…");
                        pr0.put("percent", 0);
                        pr0.put("step", 0);
                        pr0.put("totalSteps", steps);
                        pr0.put("width", width);
                        pr0.put("height", height);
                        pr0.put("elapsedMs", 0);
                        listener.onProgress(pr0);
                    } catch (Exception ignored) {}

                    Process p = pb.start();
                    proc = p;
                    BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String line;
                    StringBuilder log = new StringBuilder();
                    int lastStep = 0;
                    int stage = 0; // 0 = loading, 1 = denoising, 2 = VAE decoding
                    String phase = "loading";
                    long lastEmit = 0;
                    final boolean[] thermalPaused = new boolean[]{false};
                    while ((line = br.readLine()) != null) {
                        if (cancelled) break;
                        if (line.trim().isEmpty()) continue;
                        // Keep raw engine logs in logcat only (UI must stay clean).
                        try { android.util.Log.v("VenomStudio", "[sd] " + line); } catch (Throwable ignored) {}
                        if (log.length() < 12000) log.append(line).append('\n');

                        // Parse real sampling progress only. The engine also prints
                        // tensor counters like "loading 686/1130 tensors" and
                        // "686/686 - 491MB/s" load bars; treating those as steps made
                        // the UI jump to 686/686 and 100% before denoising started.
                        // Sampling lines look like "1/8 -  28.90s/it", "1/8 - ETA ...",
                        // "0/8 - first step" or an explicit "step 5/20".
                        int stepNow = -1;
                        int totalNow = steps;
                        String lower = line.toLowerCase(java.util.Locale.US);
                        try {
                            boolean samplingLine = lower.contains("s/it") || lower.contains("it/s")
                                    || lower.contains("first step");
                            java.util.regex.Matcher sm = java.util.regex.Pattern
                                    .compile("(?i)(?:steps?\\s*[:=]?\\s*)?(\\d{1,4})\\s*/\\s*(\\d{1,4})").matcher(line);
                            if (sm.find()) {
                                boolean explicitStep = lower.matches("(?s).*\\bsteps?\\s*[:=]?\\s*\\d{1,4}\\s*/\\s*\\d{1,4}\\b.*");
                                if (samplingLine || explicitStep) {
                                    stepNow = Integer.parseInt(sm.group(1));
                                    totalNow = Integer.parseInt(sm.group(2));
                                }
                            }
                        } catch (Exception ignored) {}
                        // Stage only moves forward: loading -> denoising -> decoding.
                        // The engine logs VAE graph/load lines while planning the model
                        // (before sampling) and "loading N/1130 tensors" again for the
                        // VAE after sampling, so naive keyword matching regressed the UI.
                        if (lower.contains("sampling started")) {
                            // New sampling pass: reset step so values from an earlier
                            // pass or model load never leak into this one.
                            if (stage < 1) stage = 1;
                            lastStep = 0;
                            try {
                                java.util.regex.Matcher tm = java.util.regex.Pattern
                                        .compile("(?i)steps\\s*=\\s*(\\d{1,4})\\s*,").matcher(line);
                                if (tm.find()) totalNow = Integer.parseInt(tm.group(1));
                                else {
                                    tm = java.util.regex.Pattern
                                            .compile("(?i)steps\\s*=\\s*(\\d{1,4})").matcher(line);
                                    if (tm.find()) totalNow = Integer.parseInt(tm.group(1));
                                }
                            } catch (Exception ignored) {}
                        }
                        if (stepNow >= 0) {
                            if (stage < 1) stage = 1;
                            if (stepNow > lastStep) lastStep = stepNow;
                        }
                        if (stage >= 1 && (lower.contains("sample completed")
                                || lower.contains("vae_decode") || lower.contains("vae build")
                                || lower.contains("vae compute"))) {
                            stage = 2;
                        }
                        phase = stage == 0 ? "loading" : (stage == 1 ? "denoising" : "decoding");
                        if (totalNow <= 0) totalNow = steps;

                        // Loading stays at 0%. Denoising steps fill 0-95% of the bar;
                        // VAE decode is 97%; the final 100% is only sent after the
                        // PNG is saved.
                        int pct;
                        if (stage == 0) {
                            pct = 0;
                        } else if (stage == 2) {
                            pct = 97;
                        } else {
                            pct = (lastStep > 0 && totalNow > 0)
                                    ? Math.min(95, Math.max(1, (lastStep * 95) / totalNow)) : 0;
                        }

                        long now = System.currentTimeMillis();
                        // Thermal guard during generation: if throttling sustained 30s, stop safely.
                        try {
                            Bridge.refreshThermalStatus(c);
                            if (Bridge.thermalThrottledFor30s()) {
                                try { JSONObject pr = new JSONObject(); pr.put("message","Thermal throttling — pausing generation"); pr.put("throttled", true); pr.put("phase", phase); listener.onProgress(pr); } catch (Exception ignored) {}
                                thermalPaused[0] = true;
                                try { p.destroy(); } catch (Exception ignored) {}
                                break;
                            }
                        } catch (Throwable ignored) {}
                        boolean important = (stepNow >= 0) || phase.equals("decoding") || phase.equals("loading") || pct == 100;
                        if (!important && (now - lastEmit) < 500) continue;
                        if ((now - lastEmit) < 500 && !important) continue;
                        // Throttle to max 2 updates/sec (>=500ms) unless this is the very first/last.
                        if (lastEmit != 0 && (now - lastEmit) < 500) continue;
                        lastEmit = now;

                        JSONObject pr = new JSONObject();
                        try {
                            pr.put("phase", phase);
                            pr.put("step", Math.max(0, lastStep));
                            pr.put("totalSteps", totalNow);
                            if (pct >= 0) pr.put("percent", pct);
                            pr.put("elapsedMs", now - t0);
                            pr.put("width", width);
                            pr.put("height", height);
                            // Clean user-facing message (no raw engine spam)
                            String msg;
                            if ("decoding".equals(phase)) msg = "Decoding VAE…";
                            else if ("loading".equals(phase)) msg = "Loading model…";
                            else if (lastStep > 0) msg = "Denoising… step " + lastStep + "/" + totalNow;
                            else msg = "Generating…";
                            pr.put("message", msg);
                        } catch (Exception ignored) {}
                        listener.onProgress(pr);
                    }
                    try { br.close(); } catch (Exception ignored) {}
                    int code = p.waitFor();
                    proc = null;
                    if (thermalPaused[0]) {
                        if (outFile != null && outFile.exists()) try { outFile.delete(); } catch (Exception ignored) {}
                        throw new Exception("Paused due to thermal throttling. Let the device cool down, then retry.");
                    }
                    if (cancelled) {
                        if (outFile.exists()) outFile.delete();
                        JSONObject r = new JSONObject();
                        r.put("cancelled", true);
                        listener.onDone(r);
                        return;
                    }
                    if (code != 0 || !outFile.isFile() || outFile.length() < 100) {
                        String tail = log.length() > 1600 ? log.substring(log.length() - 1600) : log.toString();
                        throw new Exception(tail.trim().isEmpty()
                                ? "Image engine exited with code " + code : tail.trim());
                    }
                    // Final 100% progress
                    try {
                        JSONObject prDone = new JSONObject();
                        prDone.put("phase", "done");
                        prDone.put("step", steps);
                        prDone.put("totalSteps", steps);
                        prDone.put("percent", 100);
                        prDone.put("elapsedMs", System.currentTimeMillis() - t0);
                        prDone.put("width", width);
                        prDone.put("height", height);
                        prDone.put("message", "Done");
                        listener.onProgress(prDone);
                    } catch (Exception ignored) {}
                    JSONObject r = new JSONObject();
                    r.put("path", outFile.getAbsolutePath());
                    r.put("name", outFile.getName());
                    r.put("width", width);
                    r.put("height", height);
                    r.put("steps", steps);
                    r.put("seed", seed);
                    r.put("ms", System.currentTimeMillis() - t0);
                    r.put("dataUrl", pngDataUrl(outFile));
                    listener.onDone(r);
                } catch (OutOfMemoryError oom) {
                    proc = null;
                    try { if (outFile != null && outFile.exists()) outFile.delete(); } catch (Exception ignored) {}
                    try { System.gc(); } catch (Exception ignored) {}
                    cleanupTemp(c);
                    String msg = "Out of memory during image generation. Try smaller size/fewer steps.";
                    try { android.widget.Toast.makeText(c.getApplicationContext(), msg, android.widget.Toast.LENGTH_LONG).show(); } catch (Exception ignored) {}
                    if (cancelled) {
                        try { JSONObject r = new JSONObject(); r.put("cancelled", true); listener.onDone(r); } catch (Exception ignored) {}
                    } else {
                        listener.onError(msg);
                    }
                } catch (Throwable e) {
                    proc = null;
                    try { if (outFile != null && outFile.exists() && outFile.length() < 100) outFile.delete(); } catch (Exception ignored) {}
                    cleanupTemp(c);
                    if (cancelled) {
                        try { JSONObject r = new JSONObject(); r.put("cancelled", true); listener.onDone(r); }
                        catch (Exception ignored) {}
                    } else {
                        String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                        if (msg.toLowerCase(java.util.Locale.US).contains("out of memory") || msg.contains("OOM")) {
                            try { System.gc(); } catch (Exception ignored) {}
                            try { android.widget.Toast.makeText(c.getApplicationContext(), "Out of memory — try smaller size/steps.", android.widget.Toast.LENGTH_LONG).show(); } catch (Exception ignored) {}
                        }
                        listener.onError(msg);
                    }
                } finally {
                    try { cleanupTemp(c); } catch (Exception ignored) {}
                }
            }
        }, "venom-image");
        th.setPriority(Thread.MAX_PRIORITY);
        th.start();
    }

    /**
     * Maps the UI backend choice to a real sd-cli --backend spec and to the sd-cli
     * variant that can actually provide it. Supported: auto | cpu | gpu | vulkan |
     * opencl | both. "gpu" is kept as an alias of auto for old saved settings.
     */
    static class BackendChoice {
        File cli;
        String backendArg; // null => omit --backend (engine picks best device)
        boolean hasGpu;
        String gpuDev;
        String api;
        String note;
    }

    private static String normalizeBackend(String choice) {
        String sel = choice == null ? "auto" : choice.trim().toLowerCase(java.util.Locale.US);
        if (sel.isEmpty()) sel = "auto";
        if (sel.equals("gpu") || sel.equals("auto")) return "auto";
        if (!sel.equals("cpu") && !sel.equals("vulkan") && !sel.equals("opencl") && !sel.equals("both")) return "auto";
        return sel;
    }

    private static boolean isMaliVulkan(Dev d) {
        return d != null && "vulkan".equals(d.api) && d.name != null
                && d.name.toLowerCase(java.util.Locale.US).contains("mali");
    }

    private static void cpuFallback(BackendChoice bc, String note) {
        bc.cli = null;
        bc.backendArg = "cpu";
        bc.hasGpu = false;
        bc.gpuDev = "CPU";
        bc.api = "cpu";
        bc.note = note;
    }

    private static BackendChoice resolveBackend(File defaultCli, Context c, String choice, Listener listener) {
        BackendChoice bc = new BackendChoice();
        bc.cli = defaultCli;
        bc.backendArg = null;
        bc.hasGpu = false;
        bc.gpuDev = "CPU";
        bc.api = "cpu";
        bc.note = "";
        String sel = normalizeBackend(choice);
        if (sel.equals("cpu")) {
            bc.backendArg = "cpu";
            bc.note = "CPU only";
            try { android.util.Log.i("VenomStudio", "Backend CPU: all ops on CPU"); } catch (Throwable ignored) {}
            return bc;
        }

        java.util.List<Dev> devs = probeDevices(c);
        Dev vulkan = null, opencl = null, firstGpu = null;
        for (Dev d : devs) {
            if (!d.gpu()) continue;
            if (firstGpu == null) firstGpu = d;
            if (vulkan == null && "vulkan".equals(d.api)) vulkan = d;
            if (opencl == null && "opencl".equals(d.api)) opencl = d;
        }

        // Auto: omitting --backend lets the engine pick its best device (it already
        // prefers a GPU, then iGPU, then CPU). This also survives probe timeouts.
        if (sel.equals("auto")) {
            if (firstGpu != null) {
                bc.hasGpu = true;
                bc.gpuDev = firstGpu.name;
                bc.api = firstGpu.api;
                boolean maliVulkan = isMaliVulkan(firstGpu);
                // Mali Vulkan diffusion produces corrupted images on some drivers
                // (measured on Mali-G57 / MT6789: graph-level numeric drift turns the
                // output to noise). Prefer OpenCL on Mali when present; otherwise run
                // on CPU so Image Studio never ships a corrupt default result.
                if (maliVulkan && opencl != null) {
                    bc.cli = opencl.cli;
                    bc.gpuDev = opencl.name;
                    bc.api = opencl.api;
                    bc.backendArg = "diffusion=" + opencl.id + ",te=cpu,vae=cpu";
                    bc.note = "Auto: " + opencl.name + " (OPENCL) diffusion, TE/VAE on CPU (Mali Vulkan workaround)";
                } else if (maliVulkan) {
                    cpuFallback(bc, "Auto: CPU (Mali Vulkan diffusion output is unreliable; OpenCL unavailable)");
                } else {
                    bc.note = "Auto: " + firstGpu.name + " (" + firstGpu.api.toUpperCase(java.util.Locale.US) + ")";
                }
            } else {
                String sysGpu = detectSystemGpuName();
                boolean sysMali = sysGpu != null && sysGpu.toLowerCase(java.util.Locale.US).contains("mali");
                if (sysMali) {
                    // The probe timed out or listed nothing, but the system GPU is Mali.
                    // Do not let sd-cli auto-select the known-broken Vulkan path.
                    cpuFallback(bc, "Auto: CPU (Mali Vulkan diffusion disabled; probe listed no device)");
                } else {
                    bc.note = "Auto: CPU" + (sysGpu != null ? " (system GPU present but sd-cli probe listed no device)" : "");
                }
            }
            try { android.util.Log.i("VenomStudio", "Backend Auto: " + bc.note + " devices=" + devs.size()); } catch (Throwable ignored) {}
            return bc;
        }

        if (sel.equals("both")) {
            Dev target = vulkan != null ? vulkan : opencl;
            // Prefer OpenCL on Mali: Vulkan diffusion is known-broken on some Mali drivers.
            boolean maliBlocked = isMaliVulkan(target);
            if (maliBlocked) target = opencl;
            if (target != null) {
                bc.cli = target.cli;
                bc.hasGpu = true;
                bc.gpuDev = target.name;
                bc.api = target.api;
                bc.backendArg = "diffusion=" + target.id + ",te=cpu,vae=cpu";
                bc.note = "Both: diffusion on " + target.name + " (" + target.api.toUpperCase(java.util.Locale.US) + "), text encoder/VAE on CPU";
                if ("opencl".equals(target.api) && maliBlocked) bc.note += " (Mali Vulkan workaround)";
                notify(listener, bc.note);
            } else {
                cpuFallback(bc, maliBlocked
                        ? "Both: CPU (Mali Vulkan diffusion is disabled; OpenCL unavailable)"
                        : "Both: no GPU device reported by sd-cli - using CPU");
                notify(listener, bc.note);
            }
            try { android.util.Log.i("VenomStudio", "Backend Both: " + bc.note + " arg=" + bc.backendArg); } catch (Throwable ignored) {}
            return bc;
        }

        Dev target = null;
        if (sel.equals("vulkan")) target = vulkan;
        if (sel.equals("opencl")) target = opencl;
        if (isMaliVulkan(target)) {
            cpuFallback(bc, "Vulkan diffusion is disabled on Mali (known corrupted output); using CPU");
            notify(listener, bc.note);
            try { android.util.Log.w("VenomStudio", "Backend Vulkan: " + bc.note); } catch (Throwable ignored) {}
            return bc;
        }
        if (target != null) {
            bc.cli = target.cli;
            bc.hasGpu = true;
            bc.gpuDev = target.name;
            bc.api = target.api;
            bc.backendArg = target.id;
            bc.note = "Using " + target.api.toUpperCase(java.util.Locale.US) + " device: " + target.name + " (" + target.id + ")";
            notify(listener, bc.note);
            try { android.util.Log.i("VenomStudio", "Backend " + target.api + ": dev=" + target.id + " cli=" + target.cli.getName()); } catch (Throwable ignored) {}
            return bc;
        }

        // Requested API exists on the system but the probe did not list it. For
        // OpenCL we can safely defer to the OpenCL-only binary (it can only pick
        // OpenCL or CPU). For Vulkan/generic, omit --backend so the engine picks.
        if (sel.equals("opencl")) {
            File ocl = new File(Engine.binDir(c), "sd-cli-opencl");
            if (ocl.isFile()) {
                bc.cli = ocl;
                bc.backendArg = null;
                bc.note = "OpenCL probe listed no device - trying the OpenCL engine (auto)";
            } else {
                bc.backendArg = "cpu";
                bc.note = "OpenCL engine not installed - using CPU";
            }
        } else {
            String sysGpu = detectSystemGpuName();
            boolean sysMali = sysGpu != null && sysGpu.toLowerCase(java.util.Locale.US).contains("mali");
            if (sel.equals("vulkan") && sysMali) {
                cpuFallback(bc, "Vulkan diffusion is disabled on Mali (known corrupted output); using CPU");
            } else {
                bc.backendArg = null;
                bc.note = "Vulkan probe listed no device - letting sd-cli auto-select";
            }
        }
        notify(listener, bc.note);
        try { android.util.Log.w("VenomStudio", "Backend " + sel + ": " + bc.note); } catch (Throwable ignored) {}
        return bc;
    }

    private static String effectiveBackend(File cli, Context c, String choice, Listener listener) {
        BackendChoice bc = resolveBackend(cli, c, choice, listener);
        return bc.backendArg;
    }

    private static void notify(Listener listener, String msg) {
        if (listener == null || msg == null || msg.isEmpty()) return;
        try {
            JSONObject pr = new JSONObject();
            pr.put("message", msg);
            listener.onProgress(pr);
        } catch (Exception ignored) {}
    }

    private static int clamp(int v, int lo, int hi) {
        int java = Math.max(lo, Math.min(hi, v));
        return RustCore.clampI32(v, lo, hi, java);
    }

    private static int parsePercent(String line) {
        int java = parsePercentJava(line);
        return RustCore.parsePercent(line, java);
    }

    private static int parsePercentJava(String line) {
        int pct = -1;
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{1,3})\\s*%").matcher(line);
            if (m.find()) pct = Integer.parseInt(m.group(1));
        } catch (Exception ignored) {}
        return Math.max(-1, Math.min(100, pct));
    }

    /** One device reported by an sd-cli --list-devices probe. */
    static class Dev {
        String id = "CPU";     // Vulkan0 / OpenCL0 / CPU
        String name = "CPU";   // real name comes from the sd-cli probe
        String api = "cpu";    // vulkan / opencl / cuda / metal / cpu
        String engine = "";    // sd-cli / sd-cli-opencl ...
        File cli;
        boolean gpu() { return !"cpu".equals(api); }
    }

    private static final long PROBE_CACHE_MS = 600000L;   // 10 min: probing spawns sd-cli binaries
    private static final Object PROBE_LOCK = new Object();
    private static volatile boolean probeRunning = false;
    private static long probeCacheAt = 0L;
    private static java.util.List<Dev> probeCache = null;
    private static String probeCacheLog = "";

    private static String apiOf(String id) {
        String l = id == null ? "" : id.toLowerCase(java.util.Locale.US);
        if (l.startsWith("vulkan")) return "vulkan";
        if (l.startsWith("opencl")) return "opencl";
        if (l.startsWith("cuda")) return "cuda";
        if (l.startsWith("rocm")) return "rocm";
        if (l.startsWith("metal") || l.startsWith("mtl")) return "metal";
        if (l.startsWith("sycl")) return "sycl";
        if (l.startsWith("cpu")) return "cpu";
        return "gpu";
    }

    /** Run "sd-cli --list-devices" with a hard timeout (never blocks the WebView). */
    private static String runListDevices(File cli, Context c, int timeoutMs) {
        final StringBuilder sb = new StringBuilder();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cli.getAbsolutePath(), "--list-devices");
            Engine.applyEnv(pb, c);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process proc = p;
            Thread reader = new Thread(new Runnable() {
                @Override public void run() {
                    BufferedReader br = null;
                    try {
                        br = new BufferedReader(new InputStreamReader(proc.getInputStream(), "UTF-8"));
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (sb.length() < 4000) sb.append(line).append('\n');
                        }
                    } catch (Exception ignored) {
                    } finally {
                        try { if (br != null) br.close(); } catch (Exception ignored) {}
                    }
                }
            }, "venom-probe");
            reader.setDaemon(true);
            reader.start();
            try { p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Exception ignored) {}
            try { reader.join(700); } catch (Exception ignored) {}
            if (p.isAlive()) {
                try { p.destroy(); } catch (Exception ignored) {}
                try { p.waitFor(300, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Exception ignored) {}
                if (p.isAlive()) { try { p.destroyForcibly(); } catch (Exception ignored) {} }
            }
        } catch (Throwable e) {
            if (sb.length() < 4000) sb.append("ERR: ").append(e.getMessage() == null ? e.toString() : e.getMessage()).append('\n');
        } finally {
            if (p != null) { try { p.destroy(); } catch (Exception ignored) {} }
        }
        return sb.toString();
    }

    /** Invalidate the device probe cache (called after engine extraction/update). */
    public static void clearProbeCache() {
        probeCache = null;
        probeCacheAt = 0L;
        probeCacheLog = "";
    }

    /** True while a background sd-cli device probe is running. */
    public static boolean isProbeRunning() { return probeRunning; }

    /** Last known device list (may be stale). Never launches a process. */
    public static java.util.List<Dev> cachedDevices() {
        java.util.List<Dev> c = probeCache;
        return c == null ? null : new java.util.ArrayList<Dev>(c);
    }

    /** Start a device probe on a worker thread. Never blocks the WebView bridge. */
    public static void probeDevicesAsync(final Context c) {
        synchronized (PROBE_LOCK) {
            if (probeRunning) return;
            probeRunning = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { probeDevicesForced(c); }
                catch (Throwable ignored) {}
                finally { synchronized (PROBE_LOCK) { probeRunning = false; } }
            }
        }, "venom-probe-async");
        t.setDaemon(true);
        t.start();
    }

    /** Blocking probe for backend resolution. Uses the cached list when one exists. */
    static java.util.List<Dev> probeDevices(Context c) {
        java.util.List<Dev> cached = probeCache;
        if (cached != null) {
            if (System.currentTimeMillis() - probeCacheAt >= PROBE_CACHE_MS) probeDevicesAsync(c);
            return new java.util.ArrayList<Dev>(cached);
        }
        return probeDevicesForced(c);
    }

    /** Run the probe and update the cache. Serialized so probes never overlap. */
    static java.util.List<Dev> probeDevicesForced(Context c) {
        synchronized (PROBE_LOCK) {
        long now = System.currentTimeMillis();
        if (probeCache != null && (now - probeCacheAt) < 2000L) {
            return new java.util.ArrayList<Dev>(probeCache);
        }
        final File[] candidates = Engine.sdCliCandidates(c);
        final java.util.Map<String, String> outputs = new java.util.concurrent.ConcurrentHashMap<String, String>();
        java.util.List<Thread> threads = new java.util.ArrayList<Thread>();
        for (final File cand : candidates) {
            if (cand == null || !cand.isFile()) continue;
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    outputs.put(cand.getName(), runListDevices(cand, c, 4500));
                }
            }, "venom-probe-" + cand.getName());
            t.setDaemon(true);
            t.start();
            threads.add(t);
        }
        long deadline = System.currentTimeMillis() + 6000L;
        for (Thread t : threads) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) break;
            try { t.join(left); } catch (Exception ignored) {}
        }
        java.util.List<Dev> out = new java.util.ArrayList<Dev>();
        StringBuilder log = new StringBuilder();
        for (File cand : candidates) {
            if (cand == null || !cand.isFile()) continue;
            String text = outputs.get(cand.getName());
            if (text == null || text.trim().isEmpty()) continue;
            log.append("==").append(cand.getName()).append("==\n").append(text).append('\n');
            for (String raw : text.split("\n")) {
                raw = raw.trim();
                if (raw.isEmpty()) continue;
                String[] parts = raw.split("\\t");
                String id = parts[0].trim();
                if (id.isEmpty() || id.indexOf(' ') >= 0) continue;
                if (!id.matches("[A-Za-z][A-Za-z0-9_.-]{0,31}")) continue;
                String low = id.toLowerCase(java.util.Locale.US);
                if (low.startsWith("ggml") || low.startsWith("warning") || low.startsWith("error")) continue;
                String name = parts.length > 1 ? parts[1].trim() : id;
                if (name.isEmpty()) name = id;
                boolean dup = false;
                for (Dev d : out) {
                    if (d.id.equalsIgnoreCase(id)) { dup = true; break; }
                }
                if (dup) continue;
                Dev d = new Dev();
                d.id = id;
                d.name = name;
                d.api = apiOf(id);
                d.engine = cand.getName();
                d.cli = cand;
                out.add(d);
            }
        }
        probeCache = out;
        probeCacheAt = now;
        probeCacheLog = log.toString();
        try { android.util.Log.i("VenomStudio", "sd-cli device probe:\n" + log); } catch (Throwable ignored) {}
        return new java.util.ArrayList<Dev>(out);
        }
    }

    private static Dev firstOf(java.util.List<Dev> devs, String api) {
        for (Dev d : devs) if (d != null && api.equals(d.api)) return d;
        return null;
    }

    private static Dev firstGpu(java.util.List<Dev> devs) {
        for (Dev d : devs) if (d != null && d.gpu()) return d;
        return null;
    }

    /** Probe sd-cli devices. Returns {hasGpu, device, devices:[...], label, vulkan, opencl}.
     *  Non-blocking: returns the cached list and refreshes it on a worker thread. */
    public static JSONObject deviceInfo(Context c) { return deviceInfo(c, false); }

    public static JSONObject deviceInfo(Context c, boolean forceRefresh) {
        JSONObject out = new JSONObject();
        org.json.JSONArray devs = new org.json.JSONArray();
        try {
            File cli = Engine.sdCli(c);
            if (cli == null || !cli.isFile()) {
                out.put("hasGpu", false);
                out.put("device", "CPU");
                out.put("devices", devs);
                out.put("label", "CPU (engine not installed)");
                out.put("ready", false);
                return out;
            }
            if (forceRefresh) clearProbeCache();
            java.util.List<Dev> list = cachedDevices();
            boolean probing = false;
            if (list == null) {
                probeDevicesAsync(c);
                list = new java.util.ArrayList<Dev>();
                probing = true;
            } else if (forceRefresh
                    || System.currentTimeMillis() - probeCacheAt >= PROBE_CACHE_MS
                    || probeRunning) {
                probeDevicesAsync(c);
                probing = true;
            }
            for (Dev d : list) {
                JSONObject o = new JSONObject();
                o.put("id", d.id);
                o.put("name", d.name);
                o.put("api", d.api);
                o.put("gpu", d.gpu());
                o.put("engine", d.engine);
                devs.put(o);
            }
            Dev vk = firstOf(list, "vulkan");
            Dev cl = firstOf(list, "opencl");
            Dev gpu = firstGpu(list);
            Dev preferred = vk != null ? vk : (cl != null ? cl : gpu);
            boolean hasGpu = preferred != null;
            String label;
            if (hasGpu) {
                label = preferred.name + " (" + preferred.api.toUpperCase(java.util.Locale.US) + ")";
            } else {
                String sys = detectSystemGpuName();
                if (sys != null && !sys.isEmpty()) {
                    label = sys + " (system GPU; sd-cli probe listed no device)";
                } else {
                    String hint = detectSystemGpuHint();
                    label = hint != null && !hint.isEmpty()
                            ? "CPU (GPU libs: " + hint + "; sd-cli listed no device)"
                            : "CPU (no GPU device reported by sd-cli)";
                }
            }
            out.put("hasGpu", hasGpu);
            out.put("device", hasGpu ? preferred.name : "CPU");
            out.put("deviceId", hasGpu ? preferred.id : "CPU");
            out.put("api", hasGpu ? preferred.api : "cpu");
            out.put("devices", devs);
            out.put("label", label);
            out.put("ready", true);
            out.put("vulkanAvailable", vk != null);
            out.put("openclAvailable", cl != null);
            // Mali Vulkan diffusion produces corrupted images on current drivers.
            // The app blocks that path (OpenCL if present, otherwise CPU); expose it
            // so the UI can explain the fallback instead of claiming GPU generation.
            out.put("maliVulkanBlocked", isMaliVulkan(vk));
            out.put("probing", probing);
            if (vk != null) out.put("vulkanDevice", vk.name);
            if (cl != null) out.put("openclDevice", cl.name);
            String sys = detectSystemGpuName();
            if (sys != null) out.put("systemGpu", sys);
            String socv = socVendor();
            if (socv != null && !socv.isEmpty()) out.put("socVendor", socv);
            String socm = socModel();
            if (socm != null && !socm.isEmpty()) out.put("socModel", socm);
            out.put("probe", probeCacheLog);
            try { android.util.Log.i("VenomStudio", "deviceInfo hasGpu=" + hasGpu + " label=" + label); } catch (Throwable ignored) {}
        } catch (Throwable e) {
            try {
                out.put("hasGpu", false);
                out.put("device", "CPU");
                out.put("devices", devs);
                out.put("label", "CPU (probe failed: " + (e.getMessage() == null ? e.toString() : e.getMessage()) + ")");
                out.put("ready", true);
            } catch (Exception ignored) {}
            try { android.util.Log.w("VenomStudio", "deviceInfo probe failed", e); } catch (Throwable ignored) {}
        }
        return out;
    }

    private static String detectSystemGpuHint() {
        try {
            java.util.ArrayList<String> hints = new java.util.ArrayList<String>();
            String[] paths = {
                "/system/lib64/libvulkan.so", "/vendor/lib64/libvulkan.so", "/system/vendor/lib64/libvulkan.so",
                "/system/vendor/lib64/libOpenCL.so", "/vendor/lib64/libOpenCL.so", "/system/lib64/libOpenCL.so",
                "/system/vendor/lib64/libGLES_mali.so", "/vendor/lib64/libGLES_mali.so",
                "/system/lib64/egl/libGLES_mali.so"
            };
            for (String pth : paths) { if (new File(pth).exists()) hints.add(new File(pth).getName()); }
            try {
                String hw = android.os.Build.HARDWARE;
                String board = android.os.Build.BOARD;
                String soc = "";
                try { if (android.os.Build.VERSION.SDK_INT >= 31) soc = android.os.Build.SOC_MODEL; } catch (Throwable ignored) {}
                for (String v : new String[]{hw, board, soc}) {
                    if (v == null) continue;
                    String lv = v.toLowerCase(java.util.Locale.US);
                    if (lv.contains("mali") || lv.contains("adreno") || lv.contains("powervr")) { hints.add("hw=" + v); break; }
                }
            } catch (Throwable ignored) {}
            if (hints.isEmpty()) return null;
            java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<String>(hints);
            StringBuilder sb = new StringBuilder();
            for (String h : set) { if (sb.length()>0) sb.append(","); sb.append(h); }
            return sb.toString();
        } catch (Throwable e) { return null; }
    }

    /** SoC maker from platform props (never guessed from a single GPU driver file). */
    public static String socVendor() {
        try {
            String man = "";
            String model = "";
            try { if (android.os.Build.VERSION.SDK_INT >= 31) man = android.os.Build.SOC_MANUFACTURER == null ? "" : android.os.Build.SOC_MANUFACTURER; } catch (Throwable ignored) {}
            try { if (android.os.Build.VERSION.SDK_INT >= 31) model = android.os.Build.SOC_MODEL == null ? "" : android.os.Build.SOC_MODEL; } catch (Throwable ignored) {}
            String hw = android.os.Build.HARDWARE == null ? "" : android.os.Build.HARDWARE;
            String board = android.os.Build.BOARD == null ? "" : android.os.Build.BOARD;
            String all = (man + " " + model + " " + hw + " " + board).toLowerCase(java.util.Locale.US);
            if (all.contains("qualcomm") || hw.toLowerCase(java.util.Locale.US).startsWith("qcom")
                    || board.toLowerCase(java.util.Locale.US).startsWith("sm")
                    || board.toLowerCase(java.util.Locale.US).startsWith("msm")
                    || all.contains("adreno")) return "Qualcomm";
            if (all.contains("unisoc") || all.contains("spreadtrum")
                    || hw.toLowerCase(java.util.Locale.US).startsWith("ums")
                    || hw.toLowerCase(java.util.Locale.US).startsWith("sprd")
                    || board.toLowerCase(java.util.Locale.US).startsWith("ums")) return "Unisoc";
            if (all.contains("mediatek") || hw.toLowerCase(java.util.Locale.US).startsWith("mt")) return "MediaTek";
            if (all.contains("exynos")) return "Samsung";
            if (all.contains("tensor")) return "Google";
            if (all.contains("kirin") || all.contains("hisilicon")) return "HiSilicon";
            if (all.contains("unisoc") || all.contains("spreadtrum")) return "Unisoc";
            return man;
        } catch (Throwable e) { return ""; }
    }

    /** SoC model, e.g. "MT6789" or "SM8250". */
    public static String socModel() {
        try {
            String model = "";
            try { if (android.os.Build.VERSION.SDK_INT >= 31) model = android.os.Build.SOC_MODEL == null ? "" : android.os.Build.SOC_MODEL.trim(); } catch (Throwable ignored) {}
            if (!model.isEmpty()) return model;
            String board = android.os.Build.BOARD == null ? "" : android.os.Build.BOARD.trim();
            if (!board.isEmpty()) return board;
            String hw = android.os.Build.HARDWARE == null ? "" : android.os.Build.HARDWARE.trim();
            return hw;
        } catch (Throwable e) { return ""; }
    }

    /** Best-effort system GPU family from the SoC vendor (not from driver files). */
    public static String detectSystemGpuName() {
        try {
            String vendor = socVendor();
            String model = socModel();
            String board = (android.os.Build.BOARD == null ? "" : android.os.Build.BOARD).toLowerCase(java.util.Locale.US);
            String hw = (android.os.Build.HARDWARE == null ? "" : android.os.Build.HARDWARE).toLowerCase(java.util.Locale.US);
            String soc = model.isEmpty() ? "" : (" " + model);
            if ("Qualcomm".equals(vendor)) {
                if (new File("/vendor/lib64/libGLES_mali.so").exists() || new File("/system/vendor/lib64/libGLES_mali.so").exists()) {
                    return "Mali" + soc + " (Qualcomm)";
                }
                return "Adreno" + soc + " (Qualcomm)";
            }
            if ("MediaTek".equals(vendor)) return "Mali" + soc + " (MediaTek)";
            if ("Unisoc".equals(vendor)) return "Mali" + soc + " (Unisoc)";
            if ("Samsung".equals(vendor)) return "Xclipse/Mali" + soc + " (Samsung)";
            if ("Google".equals(vendor)) return "Mali" + soc + " (Google)";
            if ("HiSilicon".equals(vendor)) return "Mali" + soc + " (HiSilicon)";
            if (hw.contains("adreno")) return "Adreno" + soc;
            if (hw.contains("mali")) return "Mali" + soc;
            return null;
        } catch (Throwable e) { return null; }
    }

    /** Free bytes on the filesystem holding the Images dir. */
    public static long storageFreeBytes(Context c) {
        try {
            android.os.StatFs sf = new android.os.StatFs(imagesDir(c).getAbsolutePath());
            return sf.getAvailableBytes();
        } catch (Throwable e) {
            return Long.MAX_VALUE;
        }
    }

    /** Available RAM in bytes. */
    public static long ramFreeBytes(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            if (am != null) { am.getMemoryInfo(mi); return mi.availMem; }
        } catch (Throwable ignored) {}
        try {
            return Runtime.getRuntime().maxMemory() - (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        } catch (Throwable ignored) {}
        return 0;
    }

    public static long ramTotalBytes(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            if (am != null) { am.getMemoryInfo(mi); return mi.totalMem; }
        } catch (Throwable ignored) {}
        return Runtime.getRuntime().maxMemory();
    }

    /** Remove stale temp files left by interrupted generations. */
    public static void cleanupTemp(Context c) {
        try {
            File dir = imagesDir(c);
            File[] files = dir.listFiles();
            if (files == null) return;
            long now = System.currentTimeMillis();
            for (File f : files) {
                if (f == null || !f.isFile()) continue;
                String n = f.getName().toLowerCase(java.util.Locale.US);
                boolean tmp = n.endsWith(".tmp") || n.endsWith(".part") || n.contains(".tmp.");
                if (tmp && (now - f.lastModified()) > 60000) {
                    try { f.delete(); } catch (Exception ignored) {}
                }
            }
        } catch (Throwable ignored) {}
    }

    public static String pngDataUrl(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return "data:image/png;base64,"
                    + android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    /** MediaStore-free gallery: newest PNG/JPG files in the Images folder. */
    public static JSONArray gallery(Context c) {
        JSONArray out = new JSONArray();
        File[] files = imagesDir(c).listFiles();
        if (files == null) return out;
        java.util.Arrays.sort(files, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); }
        });
        for (File f : files) {
            String n = f.getName();
            boolean okImg = RustCore.isGalleryImageName(n, isGalleryImageNameJava(n));
            if (!okImg) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("name", f.getName());
                o.put("path", f.getAbsolutePath());
                o.put("size", f.length());
                o.put("sizeText", ModelStore.human(f.length()));
                o.put("modified", f.lastModified());
                out.put(o);
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static boolean isGalleryImageNameJava(String name) {
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.US);
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp");
    }

    public static boolean delete(String path) {
        try {
            File f = new File(path);
            return f.isFile() && f.delete();
        } catch (Throwable e) {
            return false;
        }
    }
}
