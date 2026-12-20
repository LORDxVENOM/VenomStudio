package ai.venomstudio;

import android.util.Log;

/**
 * Thin JNI door to the Rust core (libvenomcore.so, see rust/venomcore).
 * LiteRT-LM stays in Java/Kotlin; pure-logic units move here one by one.
 * Everything falls back gracefully if the native lib is missing.
 */
public final class RustCore {
    private static final boolean LOADED;
    static {
        boolean ok = false;
        try {
            System.loadLibrary("venomcore");
            ok = true;
            Log.i("VenomStudio", "RustCore loaded (libvenomcore.so)");
        } catch (Throwable e) {
            Log.w("VenomStudio", "RustCore not available: " + e.getMessage());
        }
        LOADED = ok;
    }

    private RustCore() {}

    public static native String nativeVersion();
    public static native String nativeSanitize(String s);
    public static native String nativeHuman(long bytes);
    public static native String nativeFormatOf(String s);
    public static native boolean nativeIsCacheFile(String s);
    /** Returns backend spec, or "" meaning auto/null. */
    public static native String nativeChooseBackend(String choice, boolean hasGpu);
    public static native boolean nativeIsImageRepo(String id, String pipelineTag, String tags);
    public static native boolean nativeIsImageFile(String name);
    public static native String nativeImageKind(String arch, String name);
    public static native String nativeDownloadBlockReason(boolean isCache, boolean exists, boolean activeSame);
    public static native String nativeNormalizeCacheName(String name);
    public static native boolean nativeIsGalleryImageName(String name);
    public static native int nativeClampI32(int v, int lo, int hi);
    public static native int nativeParsePercent(String line);
    public static native boolean nativeDownloadActiveMatch(String taskState, String taskName, String taskUrl, String wantedCleanName, String wantedUrl);
    public static native String nativeTemplateFor(String template, String model);
    public static native String nativeGgufArchSupport(String arch);
    public static native String nativeFitToContext(String prompt, int ctx, int maxTokens);
    public static native String nativeStopsJson(String template, String model);
    public static native String nativeCleanDisplayName(String name);
    public static native int nativeClampCtx(int v);
    public static native int nativeClampThreads(int v);
    public static native int nativeClampMaxTokens(int v, int def);
    public static native long nativeGedQuery(int queryType);
    public static native String hfParseSearch(String json);
    public static native String hfParseFiles(String json, String modelId);

    public static boolean isLoaded() { return LOADED; }

    /** True when the Rust core (libvenomcore.so) loaded successfully. */
    public static boolean rustHfAvailable() { return LOADED; }

    public static String versionOrOff() {
        if (!LOADED) return "off";
        try { return nativeVersion(); } catch (Throwable e) { return "off"; }
    }

    public static String sanitize(String s, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeSanitize(s); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static String formatOf(String s, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeFormatOf(s); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static boolean isCacheFile(String s, boolean fallback) {
        if (!LOADED) return fallback;
        try { return nativeIsCacheFile(s); } catch (Throwable e) { return fallback; }
    }

    public static String human(long bytes, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeHuman(bytes); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    /** @return null for auto, else backend spec; falls back to null on failure (caller keeps Java logic). */
    public static String chooseBackend(String choice, boolean hasGpu, String fallbackSentinel) {
        // fallbackSentinel is returned to signal "use Java path" on error/unloaded
        if (!LOADED) return fallbackSentinel;
        try {
            String r = nativeChooseBackend(choice, hasGpu);
            if (r == null) return fallbackSentinel;
            if (r.isEmpty()) return "__AUTO__"; // auto
            return r;
        } catch (Throwable e) { return fallbackSentinel; }
    }

    public static boolean isImageRepo(String id, String pipelineTag, String tags, boolean fallback) {
        if (!LOADED) return fallback;
        try { return nativeIsImageRepo(id, pipelineTag, tags); } catch (Throwable e) { return fallback; }
    }

    public static boolean isImageFile(String name, boolean fallback) {
        if (!LOADED) return fallback;
        try { return nativeIsImageFile(name); } catch (Throwable e) { return fallback; }
    }

    public static String imageKind(String arch, String name, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeImageKind(arch, name); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static String downloadBlockReason(boolean isCache, boolean exists, boolean activeSame, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeDownloadBlockReason(isCache, exists, activeSame); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static String normalizeCacheName(String name, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeNormalizeCacheName(name); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static boolean isGalleryImageName(String name, boolean fallback) {
        if (!LOADED) return fallback;
        try { return nativeIsGalleryImageName(name); } catch (Throwable e) { return fallback; }
    }

    public static int clampI32(int v, int lo, int hi, int fallback) {
        if (!LOADED) return fallback;
        try { return nativeClampI32(v, lo, hi); } catch (Throwable e) { return fallback; }
    }

    public static int parsePercent(String line, int fallback) {
        if (!LOADED) return fallback;
        try { return nativeParsePercent(line); } catch (Throwable e) { return fallback; }
    }

    public static boolean downloadActiveMatch(String taskState, String taskName, String taskUrl, String wantedCleanName, String wantedUrl, boolean fallback) {
        if (!LOADED) return fallback;
        try { return nativeDownloadActiveMatch(taskState, taskName, taskUrl, wantedCleanName, wantedUrl); } catch (Throwable e) { return fallback; }
    }

    public static String templateFor(String template, String model, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeTemplateFor(template, model); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static String ggufArchSupport(String arch, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeGgufArchSupport(arch); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static String fitToContext(String prompt, int ctx, int maxTokens, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeFitToContext(prompt, ctx, maxTokens); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static String stopsJson(String template, String model, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeStopsJson(template, model); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }

    public static String cleanDisplayName(String name, String fallback) {
        if (!LOADED) return fallback;
        try { String r = nativeCleanDisplayName(name); return r == null ? fallback : r; } catch (Throwable e) { return fallback; }
    }
    public static int clampCtx(int v, int fallback) { if (!LOADED) return fallback; try { return nativeClampCtx(v); } catch (Throwable e) { return fallback; } }
    public static int clampThreads(int v, int fallback) { if (!LOADED) return fallback; try { return nativeClampThreads(v); } catch (Throwable e) { return fallback; } }
    public static int clampMaxTokens(int v, int def, int fallback) { if (!LOADED) return fallback; try { return nativeClampMaxTokens(v, def); } catch (Throwable e) { return fallback; } }

    /** MediaTek GED bridge query (0 load %, 5 current kHz); fallback if unavailable. */
    public static long gedQuery(int queryType, long fallback) {
        if (!LOADED) return fallback;
        try {
            long v = nativeGedQuery(queryType);
            return v == Long.MIN_VALUE ? fallback : v;
        } catch (Throwable e) { return fallback; }
    }
}
