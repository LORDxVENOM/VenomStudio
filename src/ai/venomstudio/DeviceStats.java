package ai.venomstudio;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Offline device telemetry for the Monitor screen and the optional floating HUD.
 *
 * Everything is read locally from Android services and /proc + /sys nodes; no
 * network, no root and no cloud calls. The same sources desktop-style Android
 * performance overlays use are tried in order:
 *   CPU  - /proc/stat aggregate + per-core deltas, cpufreq fallback
 *   GPU  - KGSL / Mali / Panfrost / MediaTek GED / devfreq busy or load nodes,
 *          plus MediaTek's /proc/ged GED ioctl when sysfs is SELinux-restricted
 *   RAM  - ActivityManager.MemoryInfo + /proc/meminfo swap
 *   VRAM - KGSL / DRM VRAM nodes when the kernel exposes them
 *   Temp - thermal_zone* (ranked by type) plus direct GPU temp nodes
 *   Battery / network - BatteryManager + power_supply, /proc/net/dev deltas
 *
 * Counters keep their previous sample so percentages are always deltas over
 * elapsed time. A short cache lets the screen and the HUD poll independently
 * without disturbing each other's deltas.
 */
public final class DeviceStats {
    private DeviceStats() {}

    private static final Object LOCK = new Object();
    private static JSONObject cached;
    private static long cachedAtMs;
    private static boolean primed;

    private static long prevCpuTotal = -1L, prevCpuIdle = -1L;
    private static long[] prevCoreTotal, prevCoreIdle;
    private static final Map<Integer, long[]> prevCoreStates = new HashMap<>();
    private static final Map<String, long[]> prevGpuInfo = new HashMap<>();
    private static long prevRx = -1L, prevTx = -1L, prevNetAtMs;
    private static long prevNetDown = -1L, prevNetUp = -1L;

    private static String gpuNameCache;
    private static List<String> gpuPercentPaths;
    private static List<String> gpuClockPaths;
    private static List<String> gpuInfoPaths;

    private static final String[] GPU_PERCENT_PATHS = {
            "/sys/module/ged/parameters/gpu_loading",
            "/sys/kernel/ged/hal/gpu_utilization",
            "/sys/class/kgsl/kgsl-3d0/gpubusy",
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/gpu_utilization",
            "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
            "/sys/class/kgsl/kgsl-3d0/gpuinfo",
            "/sys/class/misc/mali0/device/utilisation",
            "/sys/class/misc/mali0/device/utilization",
            "/sys/class/misc/mali0/device/gpuinfo",
            "/sys/devices/platform/mali/utilization",
            "/sys/devices/platform/gpusysfs/gpubusy",
            "/sys/devices/platform/gpusysfs/gpuinfo",
            "/sys/kernel/gpu/gpu_busy",
            "/sys/devices/platform/gpusysfs/gpu_busy",
            "/sys/class/misc/pvrsrvkm/device/utilisation",
            "/sys/class/pvr/utilisation",
            "/sys/class/pvr/gpu_utilisation",
            "/sys/class/drm/card0/device/gpu_busy_percent",
            "/sys/class/devfreq/gpu/load",
    };

    private static final String[] GPU_CLOCK_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/clock_mhz",
            "/sys/kernel/gpu/gpu_clock",
            "/sys/devices/platform/gpusysfs/gpu_clock",
            "/sys/class/misc/mali0/device/clock",
            "/sys/class/devfreq/gpu/cur_freq",
            "/sys/kernel/ged/hal/current_freqency",
            "/sys/kernel/ged/hal/gpu_clock",
    };

    private static final String[] GPU_NODE_TOKENS = {
            "gpu", "mali", "g3d", "kgsl", "panfrost", "pvr", "powervr", "xclipse", "sgpu",
    };

    private static final String[] GPU_NODE_FILES = {
            "load", "gpu_load", "utilisation", "utilization", "gpu_busy_percentage",
            "gpu_busy_percent", "gpu_busy", "gpuinfo",
    };

    private static final String[] GPU_INFO_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/gpuinfo",
            "/sys/class/misc/mali0/device/gpuinfo",
            "/sys/devices/platform/gpusysfs/gpuinfo",
    };

    private static final String[] GPU_TEMP_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/temp",
            "/sys/class/kgsl/kgsl-3d0/devfreq/temp",
            "/sys/class/misc/mali0/device/temp",
            "/sys/kernel/gpu/temp",
    };

    private static final String[] VRAM_USED_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/gpumem_mapped",
            "/sys/class/kgsl/kgsl-3d0/page_alloc",
            "/sys/class/kgsl/kgsl-3d0/mapped",
            "/sys/class/drm/card0/device/mem_info_vram_used",
    };

    private static final String[] VRAM_TOTAL_PATHS = {
            "/sys/class/drm/card0/device/mem_info_vram_total",
    };

    /** Take a fresh snapshot (or the last one if it is under 700 ms old). */
    public static JSONObject sample(Context context) {
        synchronized (LOCK) {
            long now = SystemClock.elapsedRealtime();
            if (cached != null && now - cachedAtMs < 700L) return cached;
            if (!primed) {
                primed = true;
                primeCounters();
                try { Thread.sleep(120L); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                now = SystemClock.elapsedRealtime();
            }
            JSONObject out = build(context, now);
            cached = out;
            cachedAtMs = now;
            return out;
        }
    }

    /** Reset deltas so the next sample does not average across a long pause. */
    public static void reset() {
        synchronized (LOCK) {
            cached = null;
            cachedAtMs = 0L;
            primed = false;
            prevCpuTotal = prevCpuIdle = -1L;
            prevCoreTotal = prevCoreIdle = null;
            prevCoreStates.clear();
            prevGpuInfo.clear();
            prevRx = prevTx = -1L;
            prevNetAtMs = 0L;
            prevNetDown = prevNetUp = -1L;
        }
    }

    private static void primeCounters() {
        long[] cpu = readAggregateCpu();
        if (cpu != null) { prevCpuTotal = cpu[0]; prevCpuIdle = cpu[1]; }
        readPerCoreCpu(new int[0]);
        long[] net = readNetTotals();
        if (net != null) {
            prevRx = net[0]; prevTx = net[1];
            prevNetAtMs = SystemClock.elapsedRealtime();
        }
    }

    private static JSONObject build(Context context, long now) {
        JSONObject o = new JSONObject();
        try {
            // ---------------- CPU
            int cpuPercent = -1;
            long[] cpu = readAggregateCpu();
            if (cpu != null) {
                if (prevCpuTotal >= 0 && cpu[0] >= prevCpuTotal) {
                    long dt = cpu[0] - prevCpuTotal;
                    long di = Math.max(0L, cpu[1] - prevCpuIdle);
                    if (dt > 0L) cpuPercent = clampPercent((int) Math.round((dt - Math.min(dt, di)) * 100.0 / dt));
                }
                prevCpuTotal = cpu[0];
                prevCpuIdle = cpu[1];
            }
            int cores = Runtime.getRuntime().availableProcessors();
            int[] perCorePct = readPerCoreCpu(new int[cores]);
            int[] perCoreClock = readCoreClocks(now);
            int maxClock = 0;
            JSONArray coreArr = new JSONArray();
            for (int i = 0; i < cores; i++) {
                int pct = i < perCorePct.length ? perCorePct[i] : -1;
                if (pct < 0) pct = clockPercent(i);
                int mhz = i < perCoreClock.length ? perCoreClock[i] : 0;
                if (mhz > maxClock) maxClock = mhz;
                JSONObject c = new JSONObject();
                c.put("pct", pct);
                c.put("mhz", mhz);
                coreArr.put(c);
            }
            if (cpuPercent < 0) cpuPercent = frequencyCpuPercent();
            o.put("cpuPercent", cpuPercent);
            o.put("cpuClockMhz", maxClock > 0 ? maxClock : JSONObject.NULL);
            o.put("cores", coreArr);
            o.put("coreCount", cores);

            // ---------------- Thermals
            int[] cpuTemp = new int[] { -1 };
            int[] gpuTemp = new int[] { -1 };
            readTemperatures(cpuTemp, gpuTemp);
            int[] gpuDirect = { -1 };
            for (String p : GPU_TEMP_PATHS) {
                int v = readTempC(p);
                if (v > 0) { gpuDirect[0] = v; break; }
            }
            if (gpuDirect[0] > 0) gpuTemp[0] = gpuDirect[0];
            o.put("cpuTempC", cpuTemp[0] > 0 ? cpuTemp[0] : JSONObject.NULL);
            o.put("gpuTempC", gpuTemp[0] > 0 ? gpuTemp[0] : JSONObject.NULL);

            // ---------------- GPU
            int gpuPercent = readGpuPercent(now);
            o.put("gpuPercent", gpuPercent >= 0 ? gpuPercent : JSONObject.NULL);
            int gpuClock = readGpuClockMhz();
            o.put("gpuClockMhz", gpuClock > 0 ? gpuClock : JSONObject.NULL);
            o.put("gpuName", gpuName());

            // ---------------- Memory
            long ramTotal = 0L, ramUsed = 0L;
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                ramTotal = Math.max(0L, mi.totalMem);
                ramUsed = Math.max(0L, mi.totalMem - mi.availMem);
            }
            int ramPercent = ramTotal > 0L ? (int) Math.round(ramUsed * 100.0 / ramTotal) : -1;
            o.put("ramTotal", ramTotal);
            o.put("ramUsed", ramUsed);
            o.put("ramPercent", ramPercent);
            long[] swap = readSwapBytes();
            o.put("swapUsed", swap == null ? JSONObject.NULL : swap[0]);
            o.put("swapTotal", swap == null ? JSONObject.NULL : swap[1]);
            long vramUsed = readFirstBytes(VRAM_USED_PATHS);
            long vramTotal = readFirstBytes(VRAM_TOTAL_PATHS);
            o.put("vramUsed", vramUsed > 0 ? vramUsed : JSONObject.NULL);
            o.put("vramTotal", vramTotal > 0 ? vramTotal : JSONObject.NULL);

            // ---------------- Battery
            addBattery(context, o);

            // ---------------- Network
            long[] net = readNetTotals();
            long down = -1L, up = -1L;
            if (net != null) {
                if (prevRx >= 0 && now > prevNetAtMs && net[0] >= prevRx && net[1] >= prevTx) {
                    long dt = now - prevNetAtMs;
                    down = (net[0] - prevRx) * 1000L / dt;
                    up = (net[1] - prevTx) * 1000L / dt;
                }
                prevRx = net[0];
                prevTx = net[1];
                prevNetAtMs = now;
            }
            if (down < 0 && prevNetDown >= 0) { down = prevNetDown; up = prevNetUp; }
            if (down >= 0) { prevNetDown = down; prevNetUp = up; }
            o.put("netDownBps", down >= 0 ? down : JSONObject.NULL);
            o.put("netUpBps", up >= 0 ? up : JSONObject.NULL);

            // ---------------- Device / display / thermal state
            o.put("gpuName", gpuName());
            o.put("soc", socLabel());
            o.put("device", (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER) + " "
                    + (Build.MODEL == null ? "" : Build.MODEL));
            o.put("android", Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE);
            o.put("refreshHz", displayRefreshHz(context));
            o.put("uptimeSec", SystemClock.elapsedRealtime() / 1000L);
            o.put("timeMs", System.currentTimeMillis());
            o.put("thermalStatus", thermalStatus(context));
        } catch (Throwable ignored) {}
        return o;
    }

    // ------------------------------------------------------------------ CPU

    private static long[] readAggregateCpu() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/stat"))) {
            String line = r.readLine();
            if (line == null || !line.startsWith("cpu ")) return null;
            String[] p = line.trim().split("\\s+");
            long total = 0L, idle = 0L;
            for (int i = 1; i < p.length; i++) {
                long v = Long.parseLong(p[i]);
                total += v;
                if (i == 4 || i == 5) idle += v;
            }
            return new long[] { total, idle };
        } catch (Throwable e) {
            return null;
        }
    }

    private static int[] readPerCoreCpu(int[] out) {
        int n = Math.max(out.length, Runtime.getRuntime().availableProcessors());
        if (out.length < n) {
            int[] grown = new int[n];
            System.arraycopy(out, 0, grown, 0, out.length);
            out = grown;
        }
        java.util.Arrays.fill(out, -1);
        if (prevCoreTotal == null || prevCoreTotal.length != n) {
            prevCoreTotal = new long[n];
            prevCoreIdle = new long[n];
            java.util.Arrays.fill(prevCoreTotal, -1L);
            java.util.Arrays.fill(prevCoreIdle, -1L);
        }
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/stat"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.startsWith("cpu")) break;
                if (line.length() < 4 || !Character.isDigit(line.charAt(3))) continue;
                String[] p = line.trim().split("\\s+");
                int core;
                try { core = Integer.parseInt(p[0].substring(3)); } catch (Exception e) { continue; }
                if (core < 0 || core >= n) continue;
                long total = 0L, idle = 0L;
                boolean ok = true;
                for (int i = 1; i < p.length; i++) {
                    try {
                        long v = Long.parseLong(p[i]);
                        total += v;
                        if (i == 4 || i == 5) idle += v;
                    } catch (NumberFormatException e) { ok = false; break; }
                }
                if (!ok) continue;
                long pt = prevCoreTotal[core], pi = prevCoreIdle[core];
                prevCoreTotal[core] = total;
                prevCoreIdle[core] = idle;
                if (pt >= 0 && total >= pt) {
                    long dt = total - pt, di = Math.max(0L, idle - pi);
                    if (dt > 0L) out[core] = clampPercent((int) Math.round((dt - Math.min(dt, di)) * 100.0 / dt));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static int clockPercent(int core) {
        try {
            Long cur = readLongLine("/sys/devices/system/cpu/cpu" + core + "/cpufreq/scaling_cur_freq");
            Long max = readLongLine("/sys/devices/system/cpu/cpu" + core + "/cpufreq/cpuinfo_max_freq");
            if (cur != null && max != null && max > 0L) {
                return clampPercent((int) Math.round(Math.max(0L, Math.min(cur, max)) * 100.0 / max));
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static int frequencyCpuPercent() {
        long sum = 0L, maxSum = 0L;
        int cores = Runtime.getRuntime().availableProcessors();
        for (int i = 0; i < cores; i++) {
            Long cur = readLongLine("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq");
            Long max = readLongLine("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
            if (cur != null && max != null && max > 0L) {
                sum += Math.max(0L, Math.min(cur, max));
                maxSum += max;
            }
        }
        return maxSum > 0L ? clampPercent((int) Math.round(sum * 100.0 / maxSum)) : -1;
    }

    private static int[] readCoreClocks(long now) {
        int cores = Runtime.getRuntime().availableProcessors();
        int[] out = new int[cores];
        for (int i = 0; i < cores; i++) {
            long khz = -1L;
            Long cur = readLongLine("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq");
            if (cur != null && cur > 0L) khz = cur;
            if (khz <= 0L) {
                Long cur2 = readLongLine("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_cur_freq");
                if (cur2 != null && cur2 > 0L) khz = cur2;
            }
            if (khz <= 0L) khz = averageKhzFromStates(i);
            out[i] = khz > 0L ? (int) (khz / 1000L) : 0;
        }
        return out;
    }

    /** Fallback average clock from cpufreq/stats/time_in_state deltas. */
    private static long averageKhzFromStates(int core) {
        LinkedHashMap<Long, Long> table = new LinkedHashMap<>();
        try (BufferedReader r = new BufferedReader(new FileReader(
                "/sys/devices/system/cpu/cpu" + core + "/cpufreq/stats/time_in_state"))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length < 2) continue;
                try { table.put(Long.parseLong(p[0]), Long.parseLong(p[1])); }
                catch (NumberFormatException ignored) {}
            }
        } catch (Throwable e) {
            return -1L;
        }
        if (table.isEmpty()) return -1L;
        long[] prev = prevCoreStates.get(core);
        long weighted = 0L, time = 0L;
        if (prev != null && prev.length == table.size()) {
            int idx = 0;
            for (Map.Entry<Long, Long> e : table.entrySet()) {
                long oldFreq = prev[idx * 2];
                long oldTime = prev[idx * 2 + 1];
                long dt = e.getValue() - oldTime;
                if (oldFreq == e.getKey() && dt > 0L) {
                    weighted += oldFreq * dt;
                    time += dt;
                }
                idx++;
            }
        }
        long[] flat = new long[table.size() * 2];
        int idx = 0;
        for (Map.Entry<Long, Long> e : table.entrySet()) {
            flat[idx++] = e.getKey();
            flat[idx++] = e.getValue();
        }
        prevCoreStates.put(core, flat);
        return time > 0L ? weighted / time : -1L;
    }

    // ------------------------------------------------------------------ GPU

    private static String gpuName() {
        if (gpuNameCache != null) return gpuNameCache;
        String name = null;
        try { name = ImageClient.detectSystemGpuName(); } catch (Throwable ignored) {}
        if (name == null || name.isEmpty()) {
            String hw = Build.HARDWARE == null ? "" : Build.HARDWARE;
            name = hw.toUpperCase(Locale.US);
        }
        gpuNameCache = name == null ? "" : name;
        return gpuNameCache;
    }

    private static String socLabel() {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                String s = Build.SOC_MODEL;
                if (s != null && !s.isEmpty() && !s.equalsIgnoreCase("unknown")) return s;
            }
        } catch (Throwable ignored) {}
        return Build.HARDWARE == null ? "" : Build.HARDWARE;
    }

    private static List<String> gpuPercentPathList() {
        if (gpuPercentPaths != null) return gpuPercentPaths;
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (String p : GPU_PERCENT_PATHS) if (new File(p).canRead()) found.add(p);

        // /sys/class/devfreq/*/load or utilization
        scanGpuDirs(new File("/sys/class/devfreq"), found, false);
        scanGpuDirs(new File("/sys/devices/virtual/devfreq"), found, false);
        // /sys/devices/platform/<gpu-like-node>/<file>
        scanGpuDirs(new File("/sys/devices/platform"), found, true);

        gpuPercentPaths = new ArrayList<>(found);
        return gpuPercentPaths;
    }

    private static void scanGpuDirs(File root, LinkedHashSet<String> found, boolean platform) {
        try {
            File[] nodes = root.listFiles(File::isDirectory);
            if (nodes == null) return;
            for (File node : nodes) {
                String name = node.getName().toLowerCase(Locale.US);
                boolean gpuLike = false;
                for (String t : GPU_NODE_TOKENS) if (name.contains(t)) { gpuLike = true; break; }
                if (!gpuLike) continue;
                File[] direct = { node, new File(node, "devfreq") };
                for (File base : direct) {
                    if (base == null || !base.isDirectory()) continue;
                    if (platform && base == node) {
                        for (String f : GPU_NODE_FILES) {
                            File file = new File(base, f);
                            if (file.canRead()) found.add(file.getPath());
                        }
                        for (String f : new String[] { "load", "cur_freq" }) {
                            File file = new File(new File(base, "devfreq"), f);
                            if (file.canRead()) found.add(file.getPath());
                        }
                    } else if (!platform) {
                        for (String f : GPU_NODE_FILES) {
                            File file = new File(base, f);
                            if (file.canRead()) found.add(file.getPath());
                        }
                        File cur = new File(base, "cur_freq");
                        if (cur.canRead()) found.add(cur.getPath());
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static int readGpuPercent(long now) {
        List<String> paths = gpuPercentPathList();
        for (String path : paths) {
            if (path.endsWith("/cur_freq")) continue;
            int pct = -1;
            String name = new File(path).getName();
            if (name.equals("gpubusy")) {
                Long[] pair = readTwoLongs(path);
                if (pair != null && pair[1] != null && pair[1] > 0L) {
                    pct = clampPercent((int) Math.round(pair[0] * 100.0 / pair[1]));
                }
            } else {
                Long v = name.equals("gpuinfo") ? readLastLongLine(path) : readLongLine(path);
                if (v != null) {
                    if (name.equals("gpuinfo")) {
                        // gpuinfo often ends in a cumulative GPU-busy millisecond counter.
                        long[] prev = prevGpuInfo.get(path);
                        prevGpuInfo.put(path, new long[] { v, now });
                        if (prev != null && now > prev[1] && v >= prev[0]) {
                            pct = clampPercent((int) Math.round((v - prev[0]) * 100.0 / (now - prev[1])));
                        }
                    } else {
                        pct = clampPercent(v.intValue());
                    }
                }
            }
            if (pct >= 0) return pct;
        }
        // MediaTek GED: /proc/ged is readable by the app SELinux domain even
        // when sysfs_ged nodes are denied. Query BRIDGE QUERY_INFO -> GED_LOADING.
        long ged = RustCore.gedQuery(0, -1L);
        if (ged >= 0L && ged <= 100L) return (int) ged;
        return -1;
    }

    private static int readGpuClockMhz() {
        if (gpuClockPaths == null) {
            LinkedHashSet<String> found = new LinkedHashSet<>();
            for (String p : GPU_CLOCK_PATHS) if (new File(p).canRead()) found.add(p);
            try {
                File root = new File("/sys/class/devfreq");
                File[] dirs = root.listFiles(File::isDirectory);
                if (dirs != null) {
                    for (File d : dirs) {
                        String name = d.getName().toLowerCase(Locale.US);
                        boolean gpuLike = false;
                        for (String t : GPU_NODE_TOKENS) if (name.contains(t)) { gpuLike = true; break; }
                        if (!gpuLike) continue;
                        File f = new File(d, "cur_freq");
                        if (f.canRead()) found.add(f.getPath());
                    }
                }
            } catch (Throwable ignored) {}
            gpuClockPaths = new ArrayList<>(found);
        }
        for (String p : gpuClockPaths) {
            Long raw = readLongLine(p);
            if (raw == null || raw <= 0L) continue;
            long mhz;
            if (raw >= 1_000_000L) mhz = raw / 1_000_000L;
            else if (raw >= 10_000L) mhz = raw / 1_000L;
            else mhz = raw;
            if (mhz >= 1L && mhz <= 3000L) return (int) mhz;
        }
        // MediaTek GED current GPU frequency in kHz (query type GED_CUR_FREQ=5).
        long gedKhz = RustCore.gedQuery(5, -1L);
        if (gedKhz > 0L) {
            long mhz = gedKhz / 1000L;
            if (mhz >= 1L && mhz <= 3000L) return (int) mhz;
        }
        return -1;
    }

    // ------------------------------------------------------------------ Temps

    private static void readTemperatures(int[] cpu, int[] gpu) {
        File[] roots = {
                new File("/sys/class/thermal"),
                new File("/sys/devices/virtual/thermal"),
        };
        int cpuRank = Integer.MAX_VALUE, gpuRank = Integer.MAX_VALUE;
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (File root : roots) {
            try {
                File[] zones = root.listFiles((d, n) -> n.startsWith("thermal_zone"));
                if (zones == null) continue;
                for (File zone : zones) {
                    String tempPath = new File(zone, "temp").getPath();
                    if (!seen.add(tempPath)) continue;
                    String type = readText(new File(zone, "type"));
                    if (type == null) continue;
                    type = type.trim().toLowerCase(Locale.US);
                    int t = readTempC(tempPath);
                    if (t <= 0) continue;
                    if (type.contains("gpu") || type.contains("g3d") || type.contains("kgsl")
                            || type.contains("mali") || type.contains("xclipse") || type.contains("sgpu")) {
                        int rank = type.contains("gpu-silicon") ? 0
                                : (type.contains("gpuss") || type.contains("mtktsgpu")) ? 1
                                : (type.contains("gpu-virt") || type.equals("gpu")) ? 2
                                : type.contains("g3d") ? 3
                                : type.contains("kgsl") ? 4
                                : type.contains("mali") ? 5 : 6;
                        if (rank < gpuRank) { gpuRank = rank; gpu[0] = t; }
                        continue;
                    }
                    int rank = Integer.MAX_VALUE;
                    if (type.contains("cpu-silicon")) rank = 0;
                    else if (type.contains("cpu-0")) rank = 1;
                    else if (type.contains("cpuss") || type.contains("mtktscpu") || type.contains("cpu")) rank = 2;
                    else if (type.contains("s5p-tmu")) rank = 3;
                    else if (type.contains("soc")) rank = 4;
                    else if (type.contains("cputop")) rank = 5;
                    else if (type.contains("tsens")) rank = 6;
                    else if (type.contains("cluster")) rank = 7;
                    else if (type.contains("big") || type.contains("little")) rank = 8;
                    if (rank < cpuRank) { cpuRank = rank; cpu[0] = t; }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static int readTempC(String path) {
        Long v = readLongLine(path);
        if (v == null) return -1;
        int c = v > 1000L ? (int) Math.round(v / 1000.0) : (int) (long) v;
        return (c >= 1 && c <= 150) ? c : -1;
    }

    private static String thermalStatus(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm == null) return "";
                switch (pm.getCurrentThermalStatus()) {
                    case PowerManager.THERMAL_STATUS_NONE: return "NONE";
                    case PowerManager.THERMAL_STATUS_LIGHT: return "LIGHT";
                    case PowerManager.THERMAL_STATUS_MODERATE: return "MODERATE";
                    case PowerManager.THERMAL_STATUS_SEVERE: return "SEVERE";
                    case PowerManager.THERMAL_STATUS_CRITICAL: return "CRITICAL";
                    case PowerManager.THERMAL_STATUS_EMERGENCY: return "EMERGENCY";
                    case PowerManager.THERMAL_STATUS_SHUTDOWN: return "SHUTDOWN";
                    default: return "UNKNOWN";
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    // ------------------------------------------------------------------ Memory

    private static long[] readSwapBytes() {
        long totalKb = -1L, freeKb = -1L;
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("SwapTotal:")) totalKb = meminfoKb(line);
                else if (line.startsWith("SwapFree:")) freeKb = meminfoKb(line);
                if (totalKb >= 0L && freeKb >= 0L) break;
            }
        } catch (Throwable e) {
            return null;
        }
        if (totalKb <= 0L) return null;
        long usedKb = Math.max(0L, totalKb - Math.max(0L, freeKb));
        return new long[] { usedKb * 1024L, totalKb * 1024L };
    }

    private static long meminfoKb(String line) {
        String[] p = line.trim().split("\\s+");
        if (p.length < 2) return -1L;
        try { return Long.parseLong(p[1]); } catch (Exception e) { return -1L; }
    }

    private static long readFirstBytes(String[] paths) {
        for (String p : paths) {
            Long v = readLongLine(p);
            if (v != null && v >= (1L << 20) && v <= 64L * (1L << 30)) return v;
        }
        return -1L;
    }

    // ------------------------------------------------------------------ Battery

    private static void addBattery(Context context, JSONObject o) {
        BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
        int percent = -1;
        boolean charging = false;
        boolean full = false;
        boolean discharging = false;
        int tempC = -1;
        int voltageMv = 0;
        int statusCode = BatteryManager.BATTERY_STATUS_UNKNOWN;
        try {
            if (bm != null) {
                int cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (cap >= 0 && cap <= 100) percent = cap;
            }
            Intent st = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (st != null) {
                int lvl = st.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = st.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (percent < 0 && lvl >= 0 && scale > 0) percent = Math.round(lvl * 100f / scale);
                statusCode = st.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
                charging = statusCode == BatteryManager.BATTERY_STATUS_CHARGING;
                full = statusCode == BatteryManager.BATTERY_STATUS_FULL;
                discharging = statusCode == BatteryManager.BATTERY_STATUS_DISCHARGING
                        || statusCode == BatteryManager.BATTERY_STATUS_NOT_CHARGING;
                int rawTemp = st.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
                if (rawTemp != 0) tempC = Math.round(rawTemp / 10f);
                voltageMv = st.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
            }
        } catch (Throwable ignored) {}
        if (charging || full) discharging = false;
        // Fall back to power_supply nodes when the sticky intent is unavailable.
        if (tempC <= 0) {
            Long t = readLongLine("/sys/class/power_supply/battery/temp");
            if (t != null) {
                int c = t > 1000L ? (int) Math.round(t / 1000.0) : (int) (long) t;
                if (c >= 1 && c <= 120) tempC = c;
            }
        }
        if (voltageMv <= 0) {
            Long uv = readLongLine("/sys/class/power_supply/battery/voltage_now");
            if (uv != null && uv > 0L) voltageMv = (int) (Math.abs(uv) / 1000L);
        }
        // Current: BatteryManager returns microamps on most devices; some kernels
        // expose milliamps or microamps directly through sysfs.
        long rawCurrent = 0L;
        try {
            if (bm != null) rawCurrent = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        } catch (Throwable ignored) {}
        if (rawCurrent == 0L || rawCurrent == Long.MIN_VALUE) {
            Long sys = readLongLine("/sys/class/power_supply/battery/current_now");
            if (sys != null) rawCurrent = sys;
        }
        float amps = rawToAmps(rawCurrent);
        float watts = -1f;
        if (amps > 0f && voltageMv > 0) watts = (voltageMv / 1000f) * amps;
        else {
            Long uw = readLongLine("/sys/class/power_supply/battery/power_now");
            if (uw != null && uw != 0L) watts = (float) (Math.abs(uw) / 1000000.0);
        }
        if (statusCode == BatteryManager.BATTERY_STATUS_UNKNOWN) {
            String st = readText(new File("/sys/class/power_supply/battery/status"));
            if (st != null) {
                st = st.trim().toLowerCase(Locale.US);
                charging = st.equals("charging");
                full = st.equals("full");
                discharging = st.equals("discharging");
            }
        }
        String status = full || percent >= 100 ? "full"
                : charging ? "charging"
                : discharging ? "discharging" : "unknown";
        try {
            o.put("batteryPercent", percent);
            o.put("batteryStatus", status);
            o.put("batteryCharging", charging);
            o.put("batteryTempC", tempC > 0 ? tempC : JSONObject.NULL);
            o.put("batteryWatts", watts > 0f ? Math.round(watts * 10f) / 10.0 : JSONObject.NULL);
            o.put("batteryVoltageMv", voltageMv > 0 ? voltageMv : JSONObject.NULL);
        } catch (Throwable ignored) {}
    }

    private static float rawToAmps(long raw) {
        if (raw == 0L || raw == Long.MIN_VALUE) return 0f;
        long a = Math.abs(raw);
        if (a < 20000L) return a / 1000f;
        return a / 1000000f;
    }

    // ------------------------------------------------------------------ Network

    private static long[] readNetTotals() {
        long rx = 0L, tx = 0L;
        boolean any = false;
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/net/dev"))) {
            String line;
            while ((line = r.readLine()) != null) {
                int colon = line.indexOf(':');
                if (colon < 0) continue;
                String iface = line.substring(0, colon).trim();
                if (iface.isEmpty() || iface.equals("lo")) continue;
                String[] f = line.substring(colon + 1).trim().split("\\s+");
                if (f.length < 9) continue;
                try {
                    rx += Long.parseLong(f[0]);
                    tx += Long.parseLong(f[8]);
                    any = true;
                } catch (NumberFormatException ignored) {}
            }
        } catch (Throwable e) {
            // /proc/net/dev is restricted on newer Android; fall through.
        }
        if (any) return new long[] { rx, tx };
        // TrafficStats needs no permission and reports device-wide byte totals.
        try {
            long rxT = TrafficStats.getTotalRxBytes();
            long txT = TrafficStats.getTotalTxBytes();
            if (rxT >= 0L && txT >= 0L) return new long[] { rxT, txT };
        } catch (Throwable ignored) {}
        return null;
    }

    // ------------------------------------------------------------------ Display

    private static float displayRefreshHz(Context context) {
        try {
            DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            if (dm != null) {
                Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
                if (d != null) return Math.round(d.getRefreshRate() * 10f) / 10f;
            }
        } catch (Throwable ignored) {}
        return 0f;
    }

    // ------------------------------------------------------------------ Small file helpers

    private static Long readLongLine(String path) {
        String s = readText(new File(path));
        if (s == null) return null;
        String[] p = s.trim().split("\\s+");
        if (p.length == 0) return null;
        try { return Long.parseLong(p[0]); } catch (Exception e) { return null; }
    }

    private static Long readLastLongLine(String path) {
        String s = readText(new File(path));
        if (s == null) return null;
        String[] p = s.trim().split("\\s+");
        if (p.length == 0) return null;
        try { return Long.parseLong(p[p.length - 1]); } catch (Exception e) { return null; }
    }

    private static Long[] readTwoLongs(String path) {
        String s = readText(new File(path));
        if (s == null) return null;
        String[] p = s.trim().split("\\s+");
        if (p.length < 2) return null;
        try {
            return new Long[] { Long.parseLong(p[0]), Long.parseLong(p[1]) };
        } catch (Exception e) {
            return null;
        }
    }

    private static String readText(File f) {
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line = r.readLine();
            return line == null ? null : line.trim();
        } catch (Throwable e) {
            return null;
        }
    }

    private static int clampPercent(int v) {
        return Math.max(0, Math.min(100, v));
    }
}
