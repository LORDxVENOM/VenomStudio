package ai.venomstudio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Floating "Wifey" companions. Each wifey created in the Wifey screen can stay
 * on top of other apps as a small draggable pet. Tap her to chat, speak
 * replies if enabled, and open installed apps (asking once per app).
 */
public final class WifeyService extends Service {
    public static final String ACTION_SYNC = "ai.venomstudio.WIFEY_SYNC";
    public static final String ACTION_HIDE = "ai.venomstudio.WIFEY_HIDE";
    public static final String ACTION_OPEN_CHAT = "ai.venomstudio.WIFEY_OPEN_CHAT";
    public static final String EXTRA_ID = "id";

    private static final String CHANNEL = "venom_wifey";
    private static final String PREF_POS = "wifey_positions";
    private static final int NOTIF_ID = 1002;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private WindowManager wm;

    private final Map<String, Pet> pets = new HashMap<>();
    private final Map<String, List<Msg>> histories = new HashMap<>();
    private final Map<String, Boolean> thinking = new HashMap<>();
    private JSONArray appsCache;
    private long appsCacheAt;
    private JSONObject wifeyStrings;

    private String tr(String key, String... args) {
        String lang = "en";
        try { lang = Settings.language(this); } catch (Throwable ignored) {}
        if (lang == null || lang.trim().isEmpty()) lang = "en";
        JSONObject table = wifeyStrings();
        JSONObject row = table.optJSONObject(lang);
        String s = row == null ? null : row.optString(key, null);
        if (s == null || s.isEmpty()) {
            JSONObject en = table.optJSONObject("en");
            s = en == null ? key : en.optString(key, key);
        }
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                s = s.replace("{" + i + "}", args[i] == null ? "" : args[i]);
            }
        }
        return s;
    }

    private JSONObject wifeyStrings() {
        if (wifeyStrings != null) return wifeyStrings;
        try {
            java.io.InputStream in = getAssets().open("wifey-i18n.json");
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            try { in.close(); } catch (Throwable ignored) {}
            wifeyStrings = new JSONObject(new String(bo.toByteArray(), "UTF-8"));
        } catch (Throwable e) {
            wifeyStrings = new JSONObject();
        }
        return wifeyStrings;
    }

    private String chatId = null;
    private View chatPanel = null;
    private WindowManager.LayoutParams chatParams = null;
    private int chatBaseY = 0;
    private int chatIme = 0;
    private View imeMonitor = null;
    private LinearLayout chatMessages = null;
    private ScrollView chatScroll = null;
    private EditText chatInput = null;
    private TextView chatTitle = null;

    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady;
    private String pendingSpeak;
    private Locale ttsLocale;

    private static final class Msg {
        boolean user;
        String text;
        Msg(boolean u, String t) { user = u; text = t; }
    }

    // ------------------------------------------------------------ lifecycle

    public static void sync(Context c) {
        try {
            Intent i = new Intent(c, WifeyService.class);
            i.setAction(ACTION_SYNC);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {}
    }

    public static void hideAll(Context c) {
        try {
            Intent i = new Intent(c, WifeyService.class);
            i.setAction(ACTION_HIDE);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {}
    }

    public static void openChat(Context c, String id) {
        try {
            Intent i = new Intent(c, WifeyService.class);
            i.setAction(ACTION_OPEN_CHAT);
            i.putExtra(EXTRA_ID, id == null ? "" : id);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {}
    }

    private static void hideOnDestroy(Context c) {
        try {
            Intent i = new Intent(c, WifeyService.class);
            i.setAction(ACTION_HIDE);
            c.stopService(i);
        } catch (Throwable ignored) {}
    }

    @Override public void onCreate() {
        super.onCreate();
        try { wm = (WindowManager) getSystemService(WINDOW_SERVICE); } catch (Throwable ignored) {}
        createChannel();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        createChannel();
        startForeground(NOTIF_ID, buildNotification(tr("n_title"), tr("n_text")));
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (ACTION_HIDE.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }
        boolean overlayOk = true;
        if (Build.VERSION.SDK_INT >= 23) {
            try { overlayOk = android.provider.Settings.canDrawOverlays(this); } catch (Throwable ignored) {}
        }
        if (!overlayOk) {
            // Wait until the user grants "Display over other apps" in the Wifey screen.
            shutdown();
            return START_NOT_STICKY;
        }
        if (ACTION_OPEN_CHAT.equals(action)) {
            syncFromSettings();
            String id = intent == null ? "" : intent.getStringExtra(EXTRA_ID);
            if (id != null && !id.isEmpty()) openChat(id);
            return START_STICKY;
        }
        if (ACTION_SYNC.equals(action)) {
            syncFromSettings();
            if (pets.isEmpty() && chatPanel == null) {
                shutdown();
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }
        syncFromSettings();
        return START_STICKY;
    }

    private void shutdown() {
        try { closeChat(); } catch (Throwable ignored) {}
        try { removeAllPets(); } catch (Throwable ignored) {}
        try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Throwable ignored) {}
        tts = null; ttsReady = false;
        try { stopForeground(true); } catch (Throwable ignored) {}
        try { stopSelf(); } catch (Throwable ignored) {}
    }

    @Override public void onDestroy() {
        try { closeChat(); } catch (Throwable ignored) {}
        try { removeAllPets(); } catch (Throwable ignored) {}
        try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Throwable ignored) {}
        tts = null; ttsReady = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private int overlayType() {
        if (Build.VERSION.SDK_INT >= 26) return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    // ------------------------------------------------------------ overlay pets

    private static final class AssetSpec {
        String path;
        String options;
        String mode;
        String character;
        String accent;
        String behavior;
        String preview;
        String signature;
        boolean custom;
    }

    private static final class Pet {
        String id, name, character, asset, assetMode, preview, accent, behavior, signature;
        int size;
        PetView view;
        WindowManager.LayoutParams lp;
    }

    private static boolean isHexColor(String s) {
        return s != null && s.matches("^#[0-9a-fA-F]{6}$");
    }

    private static String validCharacter(String c) {
        if ("mochi".equals(c) || "luna".equals(c) || "ember".equals(c)) return c;
        return "";
    }

    private static String charAccent(String c) {
        if ("luna".equals(c)) return "#8B5CF6";
        if ("ember".equals(c)) return "#FF7A45";
        return "#FF6FA5";
    }

    private static String legacyCharacter(String look) {
        int l = 0;
        try { l = Integer.parseInt(String.valueOf(look)); } catch (Throwable ignored) {}
        switch (l) {
            case 2: return "ember";
            case 3:
            case 4: return "luna";
            default: return "mochi";
        }
    }

    private static String legacyAccent(String look) {
        int l = 0;
        try { l = Integer.parseInt(String.valueOf(look)); } catch (Throwable ignored) {}
        switch (l) {
            case 1: return "#FF4D7D";
            case 2: return "#E63946";
            case 3: return "#8B5CF6";
            case 4: return "#10B981";
            default: return "#FF5C8A";
        }
    }

    /** Upgrade old look/image wifey records without touching unrelated settings. */
    private JSONObject normalizeWifey(JSONObject w) {
        if (w == null) return null;
        try {
            JSONObject out = new JSONObject();
            String id = w.optString("id", "");
            out.put("id", id);
            String name = w.optString("name", "Wifey");
            if (name.trim().isEmpty()) name = "Wifey";
            out.put("name", name);
            int size = w.optInt("size", 100);
            out.put("size", Math.max(60, Math.min(200, size)));
            out.put("shown", w.optBoolean("shown", false));
            String mode = w.optString("assetMode", "");
            String asset = w.optString("asset", "").trim();
            String ch = validCharacter(w.optString("character", ""));
            boolean modern = w.has("assetMode") || w.has("character") || w.has("asset");
            if (modern) {
                if (mode.isEmpty()) mode = asset.isEmpty() ? "builtin" : "file";
                if (!"builtin".equals(mode) && !asset.isEmpty()
                        && ("file".equals(mode) || "sheet".equals(mode) || "sequence".equals(mode))) {
                    String prev = w.optString("preview", "");
                    if (prev.isEmpty() && "file".equals(mode)) prev = asset;
                    String ac = w.optString("accent", "");
                    out.put("character", "");
                    out.put("asset", asset);
                    out.put("assetMode", mode);
                    out.put("assetOptions", w.optJSONObject("assetOptions") == null ? new JSONObject() : w.optJSONObject("assetOptions"));
                    out.put("preview", prev);
                    out.put("accent", isHexColor(ac) ? ac : "#FF6FA5");
                } else {
                    if (ch.isEmpty()) ch = legacyCharacter(w.optString("look", "0"));
                    String ac = w.optString("accent", "");
                    out.put("character", ch);
                    out.put("asset", "");
                    out.put("assetMode", "builtin");
                    out.put("assetOptions", new JSONObject());
                    out.put("preview", "");
                    out.put("accent", isHexColor(ac) ? ac : charAccent(ch));
                }
            } else {
                String image = w.optString("image", "").trim();
                String look = w.optString("look", "0");
                if (!image.isEmpty()) {
                    out.put("character", "");
                    out.put("asset", image);
                    out.put("assetMode", "file");
                    out.put("assetOptions", new JSONObject());
                    out.put("preview", image);
                    out.put("accent", legacyAccent(look));
                } else {
                    String oldCh = legacyCharacter(look);
                    out.put("character", oldCh);
                    out.put("asset", "");
                    out.put("assetMode", "builtin");
                    out.put("assetOptions", new JSONObject());
                    out.put("preview", "");
                    out.put("accent", legacyAccent(look));
                }
            }
            String beh = w.optString("behavior", "idle").toLowerCase(Locale.US);
            if (!"wander".equals(beh) && !"bounce".equals(beh)) beh = "idle";
            out.put("behavior", beh);
            return out;
        } catch (Exception e) {
            return w;
        }
    }

    /** Copy the bundled sprite pack from APK assets to filesDir for the Rust decoder. */
    private File ensureBuiltinPack(String character) {
        String ch = validCharacter(character);
        if (ch.isEmpty()) ch = "mochi";
        File dir = new File(new File(getFilesDir(), "wifey_builtin"), ch);
        try {
            if (!dir.exists()) dir.mkdirs();
            String[] names = getAssets().list("wifey/" + ch);
            if (names == null || names.length == 0) return dir;
            byte[] buf = new byte[8192];
            for (String n : names) {
                File out = new File(dir, n);
                InputStream in = getAssets().open("wifey/" + ch + "/" + n);
                FileOutputStream fo = new FileOutputStream(out);
                int r;
                while ((r = in.read(buf)) > 0) fo.write(buf, 0, r);
                try { fo.close(); } catch (Throwable ignored) {}
                try { in.close(); } catch (Throwable ignored) {}
            }
        } catch (Throwable e) {
            Log.w("WifeyService", "Could not prepare built-in pack " + ch + ": " + e.getMessage());
        }
        return dir;
    }

    private AssetSpec buildSpec(JSONObject w) {
        AssetSpec s = new AssetSpec();
        String ch = validCharacter(w.optString("character", ""));
        if (ch.isEmpty()) ch = "mochi";
        s.character = ch;
        s.accent = w.optString("accent", "");
        if (!isHexColor(s.accent)) s.accent = charAccent(ch);
        String beh = w.optString("behavior", "idle").toLowerCase(Locale.US);
        if (!"wander".equals(beh) && !"bounce".equals(beh)) beh = "idle";
        s.behavior = beh;
        s.mode = w.optString("assetMode", "builtin");
        String asset = w.optString("asset", "").trim();
        s.preview = w.optString("preview", "");
        if (!"builtin".equals(s.mode) && !asset.isEmpty()
                && ("file".equals(s.mode) || "sheet".equals(s.mode) || "sequence".equals(s.mode))) {
            s.custom = true;
            try {
                JSONObject opts = w.optJSONObject("assetOptions");
                if (opts == null) opts = new JSONObject();
                JSONObject copy = new JSONObject(opts.toString());
                copy.put("kind", s.mode);
                s.options = copy.toString();
            } catch (Exception e) {
                s.options = "{\"kind\":\"" + s.mode + "\"}";
            }
            s.path = asset;
            s.signature = s.mode + "|" + asset + "|" + s.options;
        } else {
            s.custom = false;
            s.mode = "builtin";
            File dir = ensureBuiltinPack(ch);
            s.path = new File(dir, "pack.json").getAbsolutePath();
            s.options = "{\"kind\":\"pack\"}";
            s.preview = "";
            s.signature = "builtin|" + ch;
        }
        return s;
    }

    private void removeAllPets() {
        if (wm == null) return;
        for (Pet p : new ArrayList<>(pets.values())) {
            try { if (p.view != null) wm.removeView(p.view); } catch (Throwable ignored) {}
        }
        pets.clear();
    }

    private void syncFromSettings() {
        if (wm == null) {
            try { wm = (WindowManager) getSystemService(WINDOW_SERVICE); } catch (Throwable ignored) {}
            if (wm == null) return;
        }
        JSONObject st;
        try { st = Settings.load(this); } catch (Throwable e) { st = new JSONObject(); }
        JSONArray arr = st.optJSONArray("wifeyes");
        Map<String, JSONObject> wanted = new LinkedHashMap<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject raw = arr.optJSONObject(i);
                if (raw == null) continue;
                JSONObject w = normalizeWifey(raw);
                if (w == null) continue;
                String id = w.optString("id", "");
                if (id.isEmpty() || !w.optBoolean("shown", false)) continue;
                wanted.put(id, w);
            }
        }
        // Remove hidden/deleted wifeyes.
        for (Iterator<Map.Entry<String, Pet>> it = pets.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Pet> e = it.next();
            if (!wanted.containsKey(e.getKey())) {
                Pet p = e.getValue();
                try { if (p.view != null) { p.view.persistPositionNow(); wm.removeView(p.view); } } catch (Throwable ignored) {}
                it.remove();
                histories.remove(e.getKey());
            }
        }
        // Add or refresh shown wifeyes.
        int idx = 0;
        for (Map.Entry<String, JSONObject> e : wanted.entrySet()) {
            String id = e.getKey();
            JSONObject w = e.getValue();
            String name = w.optString("name", "Wifey");
            if (name.trim().isEmpty()) name = "Wifey";
            String character = w.optString("character", "mochi");
            String asset = w.optString("asset", "");
            String mode = w.optString("assetMode", "builtin");
            String preview = w.optString("preview", "");
            String accent = w.optString("accent", charAccent(character));
            String behavior = w.optString("behavior", "idle");
            int size = w.optInt("size", 100);
            if (size < 60) size = 60;
            if (size > 200) size = 200;
            AssetSpec spec = buildSpec(w);
            Pet existing = pets.get(id);
            if (existing != null && !spec.signature.equals(existing.signature)) {
                // Character or animation changed: rebuild this companion at its
                // current position (and keep the other pets untouched).
                try { existing.view.persistPositionNow(); wm.removeView(existing.view); } catch (Throwable ignored) {}
                pets.remove(id);
                existing = null;
            }
            if (existing == null) {
                addPet(id, w, spec, idx);
                idx++;
                continue;
            }
            boolean metaChanged = !name.equals(existing.name) || !accent.equals(existing.accent);
            boolean behChanged = !behavior.equals(existing.behavior);
            boolean sizeChanged = size != existing.size;
            existing.name = name;
            existing.accent = accent;
            existing.behavior = behavior;
            existing.character = character;
            existing.asset = asset;
            existing.assetMode = mode;
            existing.preview = preview;
            existing.signature = spec.signature;
            existing.size = size;
            if (existing.view != null) {
                if (metaChanged) existing.view.setMeta(name, accent);
                if (behChanged) existing.view.setBehavior(behavior);
                if (sizeChanged) {
                    int[] dims = petDims(size);
                    existing.lp.width = dims[0];
                    existing.lp.height = dims[1];
                    existing.view.resize(size, dims[0], dims[1]);
                    try { wm.updateViewLayout(existing.view, existing.lp); } catch (Throwable ignored) {}
                }
            }
            idx++;
        }
        // Update notification text.
        if (!wanted.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (JSONObject w : wanted.values()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(w.optString("name", "Wifey"));
            }
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            try { nm.notify(NOTIF_ID, buildNotification(tr("n_title"), sb.toString())); } catch (Throwable ignored) {}
        }
    }

    private int[] petDims(int size) {
        float f = Math.max(60, Math.min(200, size)) / 100f;
        return new int[]{Math.round(dp(92) * f), Math.round(dp(114) * f)};
    }

    private void addPet(final String id, final JSONObject w, final AssetSpec spec, int idx) {
        if (wm == null) return;
        final Pet p = new Pet();
        p.id = id;
        p.name = w.optString("name", "Wifey");
        p.character = spec.character;
        p.asset = w.optString("asset", "");
        p.assetMode = spec.mode;
        p.preview = spec.preview;
        p.accent = spec.accent;
        p.behavior = spec.behavior;
        p.signature = spec.signature;
        p.size = w.optInt("size", 100);
        if (p.size < 60) p.size = 60;
        if (p.size > 200) p.size = 200;
        int[] dims = petDims(p.size);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                dims[0], dims[1],
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        SharedPreferences pos = getSharedPreferences(PREF_POS, MODE_PRIVATE);
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        float density = getResources().getDisplayMetrics().density;
        float floorY = sh - dims[1] * 0.5f - 4f * density;
        int defaultCenterX = Math.max(dims[0] / 2 + dp(8), sw - Math.round(dims[0] * 0.5f) - dp(10) - (idx % 4) * dp(26));
        int defaultCenterY = Math.round(floorY);
        int defaultLpX = Math.round(defaultCenterX - dims[0] * 0.5f);
        int defaultLpY = Math.round(defaultCenterY - dims[1] * 0.5f);
        lp.x = pos.getInt("x_" + id, defaultLpX);
        lp.y = pos.getInt("y_" + id, defaultLpY);
        // Keep restored window positions reachable after rotation / size changes.
        lp.x = Math.max(-dims[0] + dp(24), Math.min(sw - dp(24), lp.x));
        lp.y = Math.max(-dims[1] + dp(24), Math.min(sh - dp(24), lp.y));
        p.lp = lp;

        final PetView pv = new PetView(this, p, spec);
        p.view = pv;
        pv.setMeta(p.name, p.accent);
        try {
            wm.addView(pv, lp);
            pets.put(id, p);
        } catch (Throwable e) {
            Log.w("WifeyService", "Could not add wifey view: " + e.getMessage());
        }
    }


    // ------------------------------------------------------------ chat panel

    private JSONObject wifeyInfo(String id) {
        try {
            JSONArray arr = Settings.load(this).optJSONArray("wifeyes");
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject w = arr.optJSONObject(i);
                if (w != null && id.equals(w.optString("id"))) return w;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void closeChat() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && chatInput != null) imm.hideSoftInputFromWindow(chatInput.getWindowToken(), 0);
        } catch (Throwable ignored) {}
        if (chatPanel != null && wm != null) {
            try { wm.removeView(chatPanel); } catch (Throwable ignored) {}
        }
        if (imeMonitor != null && wm != null) {
            try { wm.removeView(imeMonitor); } catch (Throwable ignored) {}
        }
        chatPanel = null; imeMonitor = null; chatMessages = null; chatScroll = null; chatInput = null; chatTitle = null;
        chatId = null;
    }

    private float[] accentColors(String accent) {
        // Returns {accent, bubbleUser, bubbleWifey}. Accepts #RRGGBB or a legacy look index.
        int accentColor;
        if (accent != null && accent.trim().startsWith("#")) {
            try { accentColor = Color.parseColor(accent.trim()); }
            catch (Throwable e) { accentColor = Color.parseColor("#FF6FA5"); }
        } else {
            int l = 0;
            try { l = Integer.parseInt(accent == null ? "0" : accent); } catch (Throwable ignored) {}
            switch (l) {
                case 1: accentColor = Color.parseColor("#FF4D7D"); break;
                case 2: accentColor = Color.parseColor("#E63946"); break;
                case 3: accentColor = Color.parseColor("#8B5CF6"); break;
                case 4: accentColor = Color.parseColor("#10B981"); break;
                default: accentColor = Color.parseColor("#FF5C8A"); break;
            }
        }
        float[] hsv = new float[3];
        Color.colorToHSV(accentColor, hsv);
        float h = hsv[0], sat = Math.max(0.25f, hsv[1] * 0.86f), val = Math.max(0.28f, hsv[2]);
        int bubbleUser = Color.HSVToColor(new float[]{h, sat, Math.max(0.18f, val * 0.82f)});
        int bubbleWifey = Color.HSVToColor(new float[]{h, Math.max(0.16f, sat * 0.68f), 0.20f});
        return new float[]{accentColor, bubbleUser, bubbleWifey};
    }

    private void openChat(String id) {
        if (id == null || id.isEmpty()) return;
        JSONObject info = wifeyInfo(id);
        if (info == null) return;
        JSONObject upgraded = normalizeWifey(info);
        if (upgraded != null) info = upgraded;
        final String name = info.optString("name", "Wifey");
        final String accentKey = info.optString("accent", charAccent(validCharacter(info.optString("character", ""))));
        if (chatPanel != null && id.equals(chatId)) {
            if (chatInput != null) {
                chatInput.requestFocus();
                showKeyboard(chatInput);
            }
            return;
        }
        closeChat();
        if (wm == null) return;
        chatId = id;

        float[] cols = accentColors(accentKey);
        final int accent = (int) cols[0], bubbleUser = (int) cols[1];

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF214121A);
        bg.setCornerRadius(dp(24));
        bg.setStroke(dp(2), accent);
        root.setBackground(bg);
        root.setElevation(dp(12));
        root.setClickable(true);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(name);
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        head.addView(title, tlp);
        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextColor(0xFFBDB6CC);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        close.setPadding(dp(10), dp(2), dp(6), dp(6));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeChat(); }
        });
        head.addView(close);
        root.addView(head);
        chatTitle = title;

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setFocusable(false);
        sv.setFocusableInTouchMode(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(6); slp.bottomMargin = dp(6);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(2), 0, dp(2));
        sv.addView(list, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        root.addView(sv, slp);
        chatScroll = sv;
        chatMessages = list;

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final EditText input = new EditText(this);
        input.setHint(tr("hint", name));
        input.setHintTextColor(0xFF8F879E);
        input.setTextColor(0xFFFFFFFF);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(0xFF262130);
        ibg.setCornerRadius(dp(18));
        input.setBackground(ibg);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(input, ilp);
        chatInput = input;

        final Button send = new Button(this);
        send.setText(tr("send"));
        send.setAllCaps(false);
        send.setTextColor(0xFFFFFFFF);
        send.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        send.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(accent); sbg.setCornerRadius(dp(18));
        send.setBackground(sbg);
        send.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(8);
        row.addView(send, blp);
        root.addView(row);

        final Runnable doSend = new Runnable() {
            @Override public void run() {
                String text = input.getText() == null ? "" : input.getText().toString().trim();
                if (text.isEmpty()) return;
                input.setText("");
                sendMessage(id, name, text);
                // Keep the caret in the message box so the user can keep chatting.
                input.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (chatInput == input) {
                            input.setFocusable(true);
                            input.setFocusableInTouchMode(true);
                            input.requestFocus();
                            showKeyboard(input);
                        }
                    }
                }, 60);
            }
        };
        send.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doSend.run(); }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    doSend.run();
                    return true;
                }
                return false;
            }
        });

        root.setOnKeyListener(new View.OnKeyListener() {
            @Override public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    closeChat();
                    return true;
                }
                return false;
            }
        });
        root.setFocusableInTouchMode(true);

        // Restore / greet for this wifey.
        List<Msg> hist = histories.get(id);
        if (hist == null) {
            hist = new ArrayList<>();
            histories.put(id, hist);
            hist.add(new Msg(false, tr("greet", name)));
        }
        for (Msg m : hist) appendBubble(m.user, m.text, false);

        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        int width = Math.min(dp(370), sw - dp(20));
        int height = Math.min(dp(450), sh - dp(130));
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                width, height,
                overlayType(),
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(22);
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        chatParams = lp;
        chatBaseY = lp.y;
        chatIme = 0;
        chatPanel = root;

        // Overlay windows are not resized by the system keyboard, so lift the
        // chat panel above the keyboard manually. A full-screen, non-touchable
        // monitor window stays in place and reports stable IME insets (moving
        // the chat window itself would reset its own insets and oscillate).
        final View monitor = new View(this);
        WindowManager.LayoutParams mlp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        mlp.gravity = Gravity.TOP | Gravity.START;
        mlp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
        if (Build.VERSION.SDK_INT >= 30) {
            monitor.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    try {
                        int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
                        applyChatIme(ime);
                    } catch (Throwable ignored) {}
                    return insets;
                }
            });
        } else {
            monitor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() {
                    if (imeMonitor != monitor) return;
                    try {
                        Rect r = new Rect();
                        monitor.getWindowVisibleDisplayFrame(r);
                        int screenH = getResources().getDisplayMetrics().heightPixels;
                        int hidden = screenH - r.bottom;
                        applyChatIme(hidden > dp(140) ? hidden : 0);
                    } catch (Throwable ignored) {}
                }
            });
        }
        try { wm.addView(monitor, mlp); imeMonitor = monitor; } catch (Throwable ignored) { imeMonitor = null; }
        try { wm.addView(root, lp); } catch (Throwable e) { closeChat(); return; }
        scrollBottom();
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (chatInput != null) {
                    chatInput.requestFocus();
                    showKeyboard(chatInput);
                }
            }
        }, 180);
    }

    private void applyChatIme(int ime) {
        ime = Math.max(0, ime);
        if (ime < dp(60)) ime = 0;
        if (chatParams == null || chatPanel == null || ime == chatIme) return;
        chatIme = ime;
        chatParams.y = chatBaseY + ime;
        try { wm.updateViewLayout(chatPanel, chatParams); } catch (Throwable ignored) {}
    }

    private void showKeyboard(View v) {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT);
        } catch (Throwable ignored) {}
    }

    private void appendBubble(boolean user, String text, boolean typing) {
        if (chatMessages == null) return;
        float[] cols = accentColors(currentAccentForChat());
        int accent = (int) cols[0], bubbleWifey = (int) cols[2];
        TextView tv = new TextView(this);
        tv.setText(text == null ? "" : text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTextColor(0xFFFFFFFF);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        tv.setLineSpacing(0, 1.1f);
        GradientDrawable g = new GradientDrawable();
        g.setColor(user ? accent : bubbleWifey);
        g.setCornerRadius(dp(16));
        tv.setBackground(g);
        tv.setMaxWidth(dp(272));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = user ? Gravity.END : Gravity.START;
        lp.setMargins(dp(2), dp(4), dp(2), dp(4));
        if (typing) tv.setTag("typing");
        chatMessages.addView(tv, lp);
        scrollBottom();
    }

    private void replaceLastTyping(String text) {
        if (chatMessages == null) return;
        for (int i = chatMessages.getChildCount() - 1; i >= 0; i--) {
            View v = chatMessages.getChildAt(i);
            if (v instanceof TextView && "typing".equals(v.getTag())) {
                ((TextView) v).setText(text == null ? "" : text);
                v.setTag(null);
                scrollBottom();
                return;
            }
        }
        appendBubble(false, text, false);
    }

    private String currentAccentForChat() {
        if (chatId == null) return "#FF6FA5";
        Pet p = pets.get(chatId);
        if (p != null && p.accent != null && isHexColor(p.accent)) return p.accent;
        JSONObject info = wifeyInfo(chatId);
        if (info == null) return "#FF6FA5";
        JSONObject up = normalizeWifey(info);
        return up == null ? "#FF6FA5" : up.optString("accent", "#FF6FA5");
    }

    private void scrollBottom() {
        if (chatScroll != null) {
            chatScroll.post(new Runnable() {
                @Override public void run() {
                    try { chatScroll.fullScroll(View.FOCUS_DOWN); } catch (Throwable ignored) {}
                }
            });
        }
    }

    // ------------------------------------------------------------ messages

    private void sendMessage(final String id, final String name, final String text) {
        List<Msg> hist = histories.get(id);
        if (hist == null) { hist = new ArrayList<>(); histories.put(id, hist); }
        hist.add(new Msg(true, text));
        appendBubble(true, text, false);

        JSONObject app = detectAppIntent(text);
        if (app != null) {
            final String appName = app.optString("name", "app");
            final String pkg = app.optString("pkg", "");
            if (isAppAllowed(pkg)) {
                openAppAndReply(id, appName, pkg);
            } else {
                askOpenPermission(id, name, appName, pkg);
            }
            return;
        }
        if (Boolean.TRUE.equals(thinking.get(id))) {
            wifeyReply(id, tr("thinking"));
            return;
        }
        askModel(id, name, text);
    }

    private void askOpenPermission(final String id, final String name, final String appName, final String pkg) {
        if (chatMessages == null) return;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2A2433);
        bg.setCornerRadius(dp(16));
        card.setBackground(bg);
        TextView tv = new TextView(this);
        tv.setText(tr("confirm", appName));
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        card.addView(tv);
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        final Button yes = new Button(this);
        yes.setText(tr("open")); yes.setAllCaps(false);
        final Button no = new Button(this);
        no.setText(tr("notnow")); no.setAllCaps(false);
        btns.addView(no);
        btns.addView(yes);
        card.addView(btns);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.START;
        lp.setMargins(dp(2), dp(4), dp(2), dp(4));
        chatMessages.addView(card, lp);
        scrollBottom();
        yes.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                card.setVisibility(View.GONE);
                allowApp(pkg);
                openAppAndReply(id, appName, pkg);
            }
        });
        no.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                card.setVisibility(View.GONE);
                wifeyReply(id, tr("denied", appName));
            }
        });
    }

    private void openAppAndReply(final String id, String appName, String pkg) {
        boolean ok = launchApp(pkg);
        wifeyReply(id, ok ? tr("opening", appName) : tr("openfail", appName));
        if (ok) {
            // Let the user use the app she just opened; the pet stays on screen.
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    if (id != null && id.equals(chatId)) closeChat();
                }
            }, 750);
        }
    }

    private void wifeyReply(String id, String text) {
        List<Msg> hist = histories.get(id);
        if (hist == null) { hist = new ArrayList<>(); histories.put(id, hist); }
        hist.add(new Msg(false, text));
        if (id.equals(chatId)) appendBubble(false, text, false);
        speak(text);
    }

    private void askModel(final String id, final String name, final String userText) {
        thinking.put(id, true);
        if (id.equals(chatId)) appendBubble(false, "…", true);
        final ChatClient.Listener listener = new ChatClient.Listener() {
            final StringBuilder sb = new StringBuilder();
            boolean finished = false;
            private void finish() {
                if (finished) return;
                finished = true;
                thinking.put(id, false);
                String reply = sb.toString().trim();
                if (reply.isEmpty()) reply = builtinReply(name, userText);
                List<Msg> hist = histories.get(id);
                if (hist == null) { hist = new ArrayList<>(); histories.put(id, hist); }
                hist.add(new Msg(false, reply));
                if (id.equals(chatId)) replaceLastTyping(reply);
                speak(reply);
            }
            @Override public void onToken(String token) {
                if (token != null) sb.append(token);
            }
            @Override public void onStats(JSONObject stats) {}
            @Override public void onDone(JSONObject stats) { ui.post(new Runnable() { @Override public void run() { finish(); } }); }
            @Override public void onError(String message) { ui.post(new Runnable() { @Override public void run() { finish(); } }); }
        };

        boolean hasModel = false;
        try { hasModel = LlamaServer.running() || LiteRTClient.running(); } catch (Throwable ignored) {}
        if (!hasModel) {
            final String reply = builtinReply(name, userText);
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    thinking.put(id, false);
                    List<Msg> hist = histories.get(id);
                    if (hist == null) { hist = new ArrayList<>(); histories.put(id, hist); }
                    hist.add(new Msg(false, reply));
                    if (id.equals(chatId)) replaceLastTyping(reply);
                    speak(reply);
                }
            }, 350);
            return;
        }
        try {
            JSONObject st = Settings.load(this);
            String lang = st.optString("language", "en");
            String sys = "You are " + name + ", a warm, playful, caring companion (wifey) living on the user's phone. "
                    + "Reply in 1-2 short, friendly sentences. Never say you are an AI model. "
                    + "App opening commands are handled automatically. "
                    + "Always reply in " + langName(lang) + " only. Do not add a language label.";
            JSONArray msgs = new JSONArray();
            List<Msg> hist = histories.get(id);
            if (hist == null) { hist = new ArrayList<>(); histories.put(id, hist); }
            int start = Math.max(0, hist.size() - 10);
            for (int i = start; i < hist.size(); i++) {
                JSONObject m = new JSONObject();
                m.put("role", hist.get(i).user ? "user" : "assistant");
                m.put("content", hist.get(i).text);
                msgs.put(m);
            }
            JSONObject req = new JSONObject();
            req.put("systemPrompt", sys);
            req.put("messages", msgs);
            req.put("temp", 0.8);
            req.put("topP", 0.9);
            req.put("maxTokens", 130);
            int ctx = st.optInt("ctx", 2048);
            req.put("ctx", Math.max(1024, ctx));
            if (LlamaServer.running()) ChatClient.generate(req, listener);
            else LiteRTClient.generate(req, listener);
        } catch (Throwable e) {
            final String reply = builtinReply(name, userText);
            ui.post(new Runnable() {
                @Override public void run() {
                    thinking.put(id, false);
                    List<Msg> hist = histories.get(id);
                    if (hist == null) { hist = new ArrayList<>(); histories.put(id, hist); }
                    hist.add(new Msg(false, reply));
                    if (id.equals(chatId)) replaceLastTyping(reply);
                    speak(reply);
                }
            });
        }
    }

    private String builtinReply(String name, String userText) {
        String t = userText == null ? "" : userText.toLowerCase(Locale.US).trim();
        if (hasAny(t, "hi", "hello", "hey", "yo", "hola", "hallo", "bonjour", "ciao", "salut",
                "namaste", "olá", "oi", "привет", "здравствуй", "你好", "嗨", "こんにちは", "やあ",
                "안녕", "merhaba", "xin chào", "chào", "สวัสดี", "হাই", "হ্যালো", "ہائے", "سلام",
                "درود", "cześć", "hej", "नमस्ते", "مرحبا")) {
            return tr("b_hello", name);
        }
        if (hasAny(t, "how are you", "how r u", "cómo estás", "como estas", "comment ça va",
                "wie geht", "come stai", "как дела", "你好吗", "元気", "어때", "nasılsın", "khỏe không",
                "สบายดี", "কেমন আছ", "کیسے ہو", "حال", "چطوری", "jak się masz", "कैसे हो")) {
            return tr("b_great");
        }
        if (hasAny(t, "your name", "who are you", "tu nombre", "quién eres", "ton nom", "qui es-tu",
                "dein name", "wer bist du", "il tuo nome", "chi sei", "твоё имя", "кто ты", "你叫什么",
                "你是谁", "名前", "이름", "누구", "adın", "kimsin", "tên", "là ai", "ชื่อ", "তোমার নাম",
                "কে তুমি", "نام", "کون", "نامت", "kim jesteś", "jak masz na imię", "तुम्हारा नाम",
                "कौन हो", "ما اسمك", "من أنت")) {
            return tr("b_who", name);
        }
        if (hasAny(t, "thank", "thanks", "gracias", "obrigad", "merci", "danke", "grazie",
                "спасибо", "谢谢", "感謝", "ありがと", "감사", "고마", "teşekkür", "sağol", "cảm ơn",
                "ขอบคุณ", "ধন্যবাদ", "شکریہ", "شكرا", "ممنون", "مرسی", "dzięki", "dziękuj",
                "धन्यवाद", "शुक्रिया", "terima kasih")) {
            return tr("b_thanks");
        }
        if (hasAny(t, "what time", "time is it", "hora", "heure", "uhrzeit", "che ora", "время",
                "几点", "何時", "時間", "몇 시", "saat", "mấy giờ", "กี่โมง", "সময়", "وقت", "ساعت",
                "godzina", "समय")) {
            try {
                return tr("b_time", new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
            } catch (Throwable ignored) {}
        }
        if (hasAny(t, "what can you do", "help", "ayuda", "aide", "hilfe", "aiuto", "помощь",
                "你能做什么", "帮助", "何ができる", "助け", "뭐 할 수", "도와", "yardım", "giúp", "ช่วย",
                "সাহায্য", "مدد", "کمک", "pomoc", "मदद")) {
            return tr("b_help");
        }
        return tr("b_default");
    }

    private static boolean hasAny(String hay, String... words) {
        if (hay == null || hay.isEmpty()) return false;
        for (String w : words) {
            if (w == null || w.isEmpty()) continue;
            boolean ascii = true;
            for (int i = 0; i < w.length(); i++) {
                if (w.charAt(i) > 127) { ascii = false; break; }
            }
            if (ascii) {
                try {
                    if (Pattern.compile("(?<![A-Za-z0-9])" + Pattern.quote(w) + "(?![A-Za-z0-9])",
                            Pattern.CASE_INSENSITIVE).matcher(hay).find()) return true;
                } catch (Throwable ignored) {}
            } else if (hay.contains(w)) {
                return true;
            }
        }
        return false;
    }

    private static String langName(String code) {
        switch (code == null ? "" : code) {
            case "es": return "Spanish";
            case "pt": return "Portuguese";
            case "fr": return "French";
            case "de": return "German";
            case "hi": return "Hindi";
            case "ar": return "Arabic";
            case "id": return "Indonesian";
            case "ru": return "Russian";
            case "zh": return "Simplified Chinese";
            case "ja": return "Japanese";
            case "ko": return "Korean";
            case "it": return "Italian";
            case "tr": return "Turkish";
            case "vi": return "Vietnamese";
            case "th": return "Thai";
            case "bn": return "Bengali";
            case "ur": return "Urdu";
            case "fa": return "Persian";
            case "pl": return "Polish";
            default: return "English";
        }
    }

    // ------------------------------------------------------------ apps

    private JSONObject detectAppIntent(String text) {
        String raw = text == null ? "" : text.trim();
        if (raw.isEmpty()) return null;
        String q = "";
        String lower = raw.toLowerCase(Locale.US);
        String[] verbs = {"open", "launch", "start", "run", "abre", "abrir", "inicia", "iniciar",
                "lanza", "lanzar", "ouvre", "ouvrir", "lance", "öffne", "oeffne", "starte", "öffnen",
                "apri", "aprire", "avvia", "aç", "açmak", "başlat", "başlatmak", "buka", "jalankan",
                "открой", "открыть", "запусти", "запустить", "otwórz", "uruchom", "खोलो", "चलाओ",
                "খোলো", "افتح", "شغل", "کھولو", "چلائیں", "باز کن", "اجرا", "打开", "启动", "開いて",
                "起動", "열어", "실행", "เปิด", "รัน", "mở", "chạy"};
        // Match longer verbs first ("açmak" before "aç").
        List<String> vs = new ArrayList<>();
        for (String v : verbs) vs.add(v);
        Collections.sort(vs, new Comparator<String>() {
            @Override public int compare(String a, String b) { return b.length() - a.length(); }
        });
        for (String v : vs) {
            if (lower.equals(v)) { q = ""; break; }
            if (!lower.startsWith(v)) continue;
            if (raw.length() <= v.length()) { q = ""; break; }
            char next = raw.charAt(v.length());
            char last = v.charAt(v.length() - 1);
            boolean latinLast = (last >= 'a' && last <= 'z') || (last >= 'A' && last <= 'Z');
            boolean latinNext = (next >= 'a' && next <= 'z') || (next >= 'A' && next <= 'Z');
            if (latinLast && latinNext) continue; // e.g. "opening" is not the verb "open"
            q = raw.substring(v.length()).trim();
            break;
        }
        if (q.isEmpty()) {
            // Short message that is just an app name, or contains an app name.
            if (raw.length() <= 32 && !raw.matches(".*[?？؟].*")) {
                JSONObject direct = findApp(raw);
                if (direct != null && direct.optBoolean("ok")) return direct;
                JSONArray apps = getApps();
                String best = null; JSONObject bestObj = null;
                for (int i = 0; i < apps.length(); i++) {
                    JSONObject a = apps.optJSONObject(i);
                    if (a == null) continue;
                    String nm = a.optString("name", "").toLowerCase(Locale.US);
                    if (nm.length() < 3) continue;
                    if (containsWord(lower, nm) && (best == null || nm.length() > best.length())) {
                        best = nm; bestObj = a;
                    }
                }
                if (bestObj != null) {
                    try { return new JSONObject().put("ok", true).put("name", bestObj.optString("name")).put("pkg", bestObj.optString("pkg")); } catch (Throwable ignored) {}
                }
            }
            return null;
        }
        q = q.replaceAll("^(?i)(the|a|an)\\s+", "")
                .replaceAll("(?i)\\s+(app|application|please|for me|now)$", "")
                .replaceAll("[.!?。！？]+$", "").trim();
        if (q.isEmpty()) return null;
        JSONObject found = findApp(q);
        return (found != null && found.optBoolean("ok")) ? found : null;
    }

    private static boolean containsWord(String hay, String needle) {
        try {
            return Pattern.compile("(^|[^\\p{L}\\p{N}])" + Pattern.quote(needle) + "($|[^\\p{L}\\p{N}])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(hay).find();
        } catch (Throwable e) {
            return hay.contains(needle);
        }
    }

    private JSONArray getApps() {
        long t = System.currentTimeMillis();
        if (appsCache != null && t - appsCacheAt < 60000) return appsCache;
        JSONArray out = new JSONArray();
        try {
            PackageManager pm = getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN, null);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<android.content.pm.ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            Map<String, JSONObject> seen = new HashMap<>();
            if (ris != null) for (android.content.pm.ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(getPackageName()) || seen.containsKey(pkg)) continue;
                CharSequence label = null;
                try { label = ri.loadLabel(pm); } catch (Throwable ignored) {}
                String name = label == null ? "" : label.toString().trim();
                if (name.isEmpty()) name = pkg;
                JSONObject o = new JSONObject();
                try {
                    o.put("name", name);
                    o.put("pkg", pkg);
                    o.put("activity", ri.activityInfo.name == null ? "" : ri.activityInfo.name);
                } catch (Throwable ignored) {}
                seen.put(pkg, o);
                out.put(o);
            }
            List<JSONObject> list = new ArrayList<>();
            for (int i = 0; i < out.length(); i++) {
                JSONObject o = out.optJSONObject(i);
                if (o != null) list.add(o);
            }
            Collections.sort(list, new Comparator<JSONObject>() {
                @Override public int compare(JSONObject a, JSONObject b) {
                    return a.optString("name", "").compareToIgnoreCase(b.optString("name", ""));
                }
            });
            JSONArray sorted = new JSONArray();
            for (JSONObject o : list) sorted.put(o);
            out = sorted;
        } catch (Throwable ignored) {}
        appsCache = out;
        appsCacheAt = t;
        return out;
    }

    private JSONObject findApp(String query) {
        try {
            String q = query == null ? "" : query.trim();
            String ql = q.toLowerCase(Locale.US);
            JSONArray apps = getApps();
            JSONObject exact = null, starts = null, contains = null;
            for (int i = 0; i < apps.length(); i++) {
                JSONObject a = apps.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                String nl = name.toLowerCase(Locale.US);
                String pkg = a.optString("pkg", "");
                if (!ql.isEmpty() && (nl.equals(ql) || pkg.equalsIgnoreCase(q))) { if (exact == null) exact = a; }
                else if (!ql.isEmpty() && nl.startsWith(ql)) { if (starts == null) starts = a; }
                else if (!ql.isEmpty() && nl.contains(ql)) { if (contains == null) contains = a; }
            }
            JSONObject best = exact != null ? exact : (starts != null ? starts : contains);
            JSONObject o = new JSONObject();
            if (best != null) {
                o.put("ok", true);
                o.put("name", best.optString("name"));
                o.put("pkg", best.optString("pkg"));
            } else {
                o.put("ok", false);
            }
            return o;
        } catch (Throwable e) {
            return null;
        }
    }

    private boolean isAppAllowed(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            JSONArray a = Settings.load(this).optJSONArray("wifeyAllowed");
            if (a != null) for (int i = 0; i < a.length(); i++) if (pkg.equals(a.optString(i))) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private void allowApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        try {
            JSONObject st = Settings.load(this);
            JSONArray a = st.optJSONArray("wifeyAllowed");
            if (a == null) a = new JSONArray();
            boolean found = false;
            for (int i = 0; i < a.length(); i++) if (pkg.equals(a.optString(i))) { found = true; break; }
            if (!found) a.put(pkg);
            st.put("wifeyAllowed", a);
            Settings.save(this, st);
        } catch (Throwable ignored) {}
    }

    private boolean launchApp(String pkg) {
        try {
            if (pkg == null || pkg.isEmpty()) return false;
            PackageManager pm = getPackageManager();
            Intent i = pm.getLaunchIntentForPackage(pkg);
            if (i == null) {
                JSONArray apps = getApps();
                for (int k = 0; k < apps.length(); k++) {
                    JSONObject a = apps.optJSONObject(k);
                    if (a != null && pkg.equals(a.optString("pkg"))) {
                        String act = a.optString("activity", "");
                        if (!act.isEmpty()) {
                            i = new Intent(Intent.ACTION_MAIN);
                            i.addCategory(Intent.CATEGORY_LAUNCHER);
                            i.setClassName(pkg, act);
                        }
                        break;
                    }
                }
            }
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    // ------------------------------------------------------------ TTS

    private Locale appLocale() {
        try {
            String code = Settings.language(this);
            if (code != null && !code.trim().isEmpty()) {
                String tag = code.trim();
                if (tag.equals("zh")) tag = "zh-CN";
                Locale loc = Locale.forLanguageTag(tag);
                if (loc != null && loc.getLanguage() != null && !loc.getLanguage().isEmpty()) return loc;
            }
        } catch (Throwable ignored) {}
        return Locale.getDefault();
    }

    private boolean applyTtsLocale(Locale want) {
        if (tts == null) return false;
        Locale loc = want == null ? Locale.getDefault() : want;
        int lang = tts.setLanguage(loc);
        if (lang == android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                || lang == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) {
            loc = Locale.getDefault();
            lang = tts.setLanguage(loc);
            if (lang == android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                    || lang == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) {
                loc = Locale.US;
                lang = tts.setLanguage(loc);
            }
        }
        if (lang == android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                || lang == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) return false;
        pickOfflineVoice(tts, loc);
        applySavedVoice(tts, loc);
        ttsLocale = loc;
        return true;
    }

    private void pickOfflineVoice(android.speech.tts.TextToSpeech t, Locale loc) {
        try {
            java.util.Set<android.speech.tts.Voice> voices = t.getVoices();
            if (voices == null || loc == null) return;
            android.speech.tts.Voice best = null; boolean bestExact = false;
            for (android.speech.tts.Voice v : voices) {
                if (v == null || v.isNetworkConnectionRequired()) continue;
                Locale vl = v.getLocale();
                if (vl == null || !loc.getLanguage().equalsIgnoreCase(vl.getLanguage())) continue;
                boolean exact = loc.getCountry().equalsIgnoreCase(vl.getCountry());
                if (best == null || (exact && !bestExact)) { best = v; bestExact = exact; }
            }
            if (best != null) t.setVoice(best);
        } catch (Throwable ignored) {}
    }

    private void applySavedVoice(android.speech.tts.TextToSpeech t, Locale loc) {
        try {
            String saved = Settings.load(this).optString("ttsVoice", "");
            if (saved == null || saved.trim().isEmpty()) return;
            java.util.Set<android.speech.tts.Voice> voices = t.getVoices();
            if (voices == null) return;
            for (android.speech.tts.Voice v : voices) {
                if (v == null || !saved.equals(v.getName()) || v.isNetworkConnectionRequired()) continue;
                Locale vl = v.getLocale();
                if (vl != null && loc != null && loc.getLanguage().equalsIgnoreCase(vl.getLanguage())) t.setVoice(v);
                return;
            }
        } catch (Throwable ignored) {}
    }

    private void resetTts() {
        ttsReady = false; ttsLocale = null; pendingSpeak = null;
        android.speech.tts.TextToSpeech old = tts;
        tts = null;
        if (old != null) {
            try { old.stop(); } catch (Throwable ignored) {}
            try { old.shutdown(); } catch (Throwable ignored) {}
        }
    }

    private void speak(String text) {
        try {
            JSONObject st = Settings.load(this);
            if (!st.optBoolean("wifeySpeak", true)) return;
        } catch (Throwable ignored) {}
        if (text == null || text.trim().isEmpty()) return;
        final String clean = speechClean(text);
        if (clean.isEmpty()) return;
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    if (tts != null && ttsReady) {
                        Locale want = appLocale();
                        if (ttsLocale == null || !ttsLocale.getLanguage().equals(want.getLanguage())) {
                            if (!applyTtsLocale(want)) { resetTts(); return; }
                        }
                        doSpeak(clean);
                        return;
                    }
                    pendingSpeak = clean;
                    if (tts == null) {
                        tts = new android.speech.tts.TextToSpeech(WifeyService.this, new android.speech.tts.TextToSpeech.OnInitListener() {
                            @Override public void onInit(int status) {
                                if (status != android.speech.tts.TextToSpeech.SUCCESS) { resetTts(); return; }
                                try {
                                    if (tts == null) return;
                                    if (!applyTtsLocale(appLocale())) { resetTts(); return; }
                                    tts.setSpeechRate(1.0f);
                                    ttsReady = true;
                                    if (pendingSpeak != null) {
                                        String p = pendingSpeak; pendingSpeak = null; doSpeak(p);
                                    }
                                } catch (Throwable e) { resetTts(); }
                            }
                        });
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    private void doSpeak(String text) {
        try {
            if (tts == null || !ttsReady) return;
            tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "venom-wifey");
        } catch (Throwable ignored) {}
    }

    private static String speechClean(String raw) {
        String s = raw == null ? "" : raw;
        try {
            s = s.replaceAll("(?s)```.*?```", " code block. ");
            s = s.replaceAll("`([^`]*)`", "$1");
            s = s.replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)", " image ");
            s = s.replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1");
            s = s.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
            s = s.replaceAll("(?m)^\\s*[-*+]\\s+", "");
            s = s.replaceAll("[*_>#|~]", " ");
            s = s.replaceAll("\\s+", " ").trim();
            if (s.length() > 3000) s = s.substring(0, 3000) + "…";
        } catch (Throwable ignored) {}
        return s;
    }

    // ------------------------------------------------------------ notification

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Wifey", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(tr("n_desc"));
            try { if (nm != null) nm.createNotificationChannel(ch); } catch (Throwable ignored) {}
        }
    }

    private Notification buildNotification(String title, String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 2, open, flags);

        Intent hide = new Intent(this, WifeyService.class);
        hide.setAction(ACTION_HIDE);
        int hf = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) hf |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent hidePi = PendingIntent.getService(this, 3, hide, hf);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL);
        else b = new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_myplaces)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, tr("n_hide"), hidePi);
        return b.build();
    }

    // ------------------------------------------------------------ pet view

    /**
     * Renders frames, transforms and particles computed by the Rust Wifey
     * engine. All motion decisions live in rust/venomcore/src/wifey.rs; this
     * view only forwards touches, applies the returned window position and
     * draws once per vsync.
     */
    private final class PetView extends View implements Choreographer.FrameCallback {
        private final Pet pet;
        private AssetSpec spec;
        private int size;
        private int winW, winH;
        private String accent;
        private String behavior;

        private long assetHandle, petHandle;
        private int srcW, srcH, frameCount;
        private Bitmap[] frames;
        private Bitmap fallbackBmp;
        private boolean fallback;
        private boolean attached;

        private int frameIdx;
        private float sx = 1f, sy = 1f, rot = 0f, flip = 1f;
        private float petScreenX, petScreenY;
        private float shadowScale = 1f, shadowAlpha = 0.30f;
        private JSONArray particles;
        private long nowMs;

        private boolean touching, moved, pressed;
        private float downRawX, downRawY;
        private int startLpX, startLpY;
        private long lastSavedAt;
        private boolean released;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Handler handler = new Handler(Looper.getMainLooper());

        private final Runnable openChatRunnable = new Runnable() {
            @Override public void run() {
                if (pet != null && pets.containsKey(pet.id)) {
                    try { openChat(pet.id); } catch (Throwable ignored) {}
                }
            }
        };
        private final Runnable saveRunnable = new Runnable() {
            @Override public void run() { persistPositionNow(); }
        };

        PetView(Context c, Pet p, AssetSpec sp) {
            super(c);
            this.pet = p;
            this.spec = sp;
            this.size = p.size;
            this.winW = p.lp.width;
            this.winH = p.lp.height;
            this.accent = sp.accent;
            this.behavior = sp.behavior;
            this.nowMs = SystemClock.uptimeMillis();
            this.lastSavedAt = nowMs;
            paint.setFilterBitmap(true);
            float cx = p.lp.x + winW * 0.5f;
            float cy = p.lp.y + winH * 0.5f;
            loadAsset(sp, cx, cy);
        }

        void setMeta(String name, String accent) {
            if (accent != null) this.accent = accent;
            invalidate();
        }

        void setBehavior(String b) {
            if (b == null) return;
            this.behavior = b;
            if (petHandle != 0) {
                RustCore.wifeySetBehavior(petHandle, b, SystemClock.uptimeMillis());
            }
            invalidate();
        }

        void resize(int newSize, int newW, int newH) {
            this.size = newSize;
            if (newW > 0) this.winW = newW;
            if (newH > 0) this.winH = newH;
            invalidate();
        }

        void persistPositionNow() {
            if (pet == null || pet.lp == null || pet.id == null) return;
            lastSavedAt = SystemClock.uptimeMillis();
            try {
                getSharedPreferences(PREF_POS, MODE_PRIVATE).edit()
                        .putInt("x_" + pet.id, pet.lp.x)
                        .putInt("y_" + pet.id, pet.lp.y)
                        .apply();
            } catch (Throwable ignored) {}
        }

        private JSONObject parseJson(String s) {
            if (s == null) return null;
            try { return new JSONObject(s); } catch (Exception e) { return null; }
        }

        // -------------------------------------------------------- asset loading

        private void releaseHandles() {
            if (petHandle != 0) { try { RustCore.wifeyDestroy(petHandle); } catch (Throwable ignored) {} petHandle = 0; }
            if (assetHandle != 0) { try { RustCore.wifeyAssetClose(assetHandle); } catch (Throwable ignored) {} assetHandle = 0; }
            if (frames != null) {
                for (Bitmap b : frames) {
                    if (b != null) { try { b.recycle(); } catch (Throwable ignored) {} }
                }
                frames = null;
            }
            if (fallbackBmp != null) {
                try { fallbackBmp.recycle(); } catch (Throwable ignored) {}
                fallbackBmp = null;
            }
            frameCount = 0;
            particles = null;
        }

        private void loadAsset(AssetSpec sp, float cx, float cy) {
            releaseHandles();
            fallback = false;
            frameIdx = 0;
            shadowScale = 1f;
            shadowAlpha = 0.30f;
            particles = new JSONArray();
            if (RustCore.wifeyAvailable()) {
                JSONObject info = parseJson(RustCore.wifeyAssetInfo(sp.path, sp.options));
                if ((info == null || !info.optBoolean("ok", false)) && sp.custom) {
                    // A user file may have been removed between sessions; keep
                    // the companion visible using a bundled pack instead.
                    String ch = validCharacter(sp.character);
                    if (ch.isEmpty()) ch = "mochi";
                    File dir = ensureBuiltinPack(ch);
                    info = parseJson(RustCore.wifeyAssetInfo(
                            new File(dir, "pack.json").getAbsolutePath(), "{\"kind\":\"pack\"}"));
                }
                if (info != null && info.optBoolean("ok", false)) {
                    long ah = info.optLong("handle", 0);
                    int w = info.optInt("width", 0);
                    int h = info.optInt("height", 0);
                    int fc = info.optInt("frameCount", 0);
                    if (ah != 0 && w > 0 && h > 0 && fc > 0 && (long) w * h * 4 <= 32L * 1024 * 1024) {
                        JSONObject cfg = new JSONObject();
                        try {
                            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                            cfg.put("x", cx);
                            cfg.put("y", cy);
                            cfg.put("screenW", dm.widthPixels);
                            cfg.put("screenH", dm.heightPixels);
                            cfg.put("density", dm.density);
                            cfg.put("winW", winW);
                            cfg.put("winH", winH);
                            cfg.put("behavior", behavior == null ? "idle" : behavior);
                            cfg.put("now", SystemClock.uptimeMillis());
                        } catch (Exception ignored) {}
                        long ph = RustCore.wifeyCreate(ah, cfg.toString());
                        if (ph != 0) {
                            assetHandle = ah;
                            petHandle = ph;
                            srcW = w;
                            srcH = h;
                            frameCount = fc;
                            frames = new Bitmap[fc];
                            fallback = false;
                            return;
                        }
                        RustCore.wifeyAssetClose(ah);
                    } else if (ah != 0) {
                        RustCore.wifeyAssetClose(ah);
                    }
                }
            }
            loadFallback(sp, cx, cy);
        }

        private void loadFallback(AssetSpec sp, float cx, float cy) {
            fallback = true;
            petScreenX = cx;
            petScreenY = cy;
            Bitmap bmp = null;
            try {
                if (sp.custom && sp.preview != null && !sp.preview.isEmpty()) {
                    bmp = BitmapFactory.decodeFile(sp.preview);
                }
                if (bmp == null && sp.custom && "file".equals(sp.mode) && sp.path != null) {
                    bmp = BitmapFactory.decodeFile(sp.path);
                }
            } catch (Throwable ignored) {}
            if (bmp == null) {
                String ch = validCharacter(sp.character);
                if (ch.isEmpty()) ch = "mochi";
                try {
                    InputStream in = getAssets().open("wifey/" + ch + "/preview.png");
                    try { bmp = BitmapFactory.decodeStream(in); } finally { try { in.close(); } catch (Throwable ignored) {} }
                } catch (Throwable ignored) {}
            }
            if (bmp == null) {
                try {
                    InputStream in = getAssets().open("wifey/mochi/preview.png");
                    try { bmp = BitmapFactory.decodeStream(in); } finally { try { in.close(); } catch (Throwable ignored) {} }
                } catch (Throwable ignored) {}
            }
            fallbackBmp = bmp;
        }

        private Bitmap frameBitmap(int idx) {
            if (frames == null || frames.length == 0 || srcW <= 0 || srcH <= 0) return null;
            if (idx < 0) idx = 0;
            if (idx >= frames.length) idx %= frames.length;
            Bitmap cached = frames[idx];
            if (cached != null && !cached.isRecycled()) return cached;
            byte[] rgba = RustCore.wifeyAssetFrame(assetHandle, idx);
            if (rgba == null || rgba.length < srcW * srcH * 4) return null;
            try {
                Bitmap bmp = Bitmap.createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888);
                bmp.setPremultiplied(true);
                bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(rgba));
                frames[idx] = bmp;
                return bmp;
            } catch (Throwable e) {
                return null;
            }
        }

        // -------------------------------------------------------- lifecycle

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            attached = true;
            Choreographer.getInstance().postFrameCallback(this);
        }

        @Override protected void onDetachedFromWindow() {
            attached = false;
            try { Choreographer.getInstance().removeFrameCallback(this); } catch (Throwable ignored) {}
            handler.removeCallbacks(openChatRunnable);
            handler.removeCallbacks(saveRunnable);
            persistPositionNow();
            releaseHandles();
            super.onDetachedFromWindow();
        }

        @Override public void doFrame(long frameTimeNanos) {
            if (!attached) return;
            nowMs = frameTimeNanos / 1_000_000L;
            if (!fallback && petHandle != 0) updateFromEngine();
            invalidate();
            Choreographer.getInstance().postFrameCallback(this);
        }

        private void updateFromEngine() {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            JSONObject st = parseJson(RustCore.wifeyUpdate(petHandle, nowMs, dm.widthPixels, dm.heightPixels,
                    dm.density, winW, winH));
            if (st == null || !st.optBoolean("ok", false)) return;
            petScreenX = (float) st.optDouble("x", petScreenX);
            petScreenY = (float) st.optDouble("y", petScreenY);
            frameIdx = st.optInt("frame", frameIdx);
            sx = (float) st.optDouble("sx", 1.0);
            sy = (float) st.optDouble("sy", 1.0);
            rot = (float) st.optDouble("rot", 0.0);
            flip = st.optDouble("flip", 1.0) >= 0.0 ? 1f : -1f;
            shadowScale = (float) st.optDouble("shadowScale", 1.0);
            shadowAlpha = (float) st.optDouble("shadowAlpha", 0.30);
            JSONArray par = st.optJSONArray("particles");
            particles = par == null ? new JSONArray() : par;

            int nx = Math.round(petScreenX - winW * 0.5f);
            int ny = Math.round(petScreenY - winH * 0.5f);
            if (nx != pet.lp.x || ny != pet.lp.y) {
                pet.lp.x = nx;
                pet.lp.y = ny;
                try { wm.updateViewLayout(this, pet.lp); } catch (Throwable ignored) {}
                if (!touching && nowMs - lastSavedAt > 700) persistPositionNow();
            }
        }

        // -------------------------------------------------------- touch

        private int clampInt(int v, int lo, int hi) {
            if (hi < lo) return lo;
            return Math.max(lo, Math.min(hi, v));
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (pet == null || pet.lp == null) return false;
            long now = SystemClock.uptimeMillis();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    handler.removeCallbacks(openChatRunnable);
                    handler.removeCallbacks(saveRunnable);
                    touching = true;
                    moved = false;
                    pressed = true;
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    startLpX = pet.lp.x;
                    startLpY = pet.lp.y;
                    if (petHandle != 0) {
                        try { RustCore.wifeyPointerDown(petHandle, downRawX, downRawY, now); } catch (Throwable ignored) {}
                    }
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (!touching) return false;
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    if (!moved && Math.hypot(dx, dy) > dp(7)) moved = true;
                    if (moved) {
                        if (petHandle != 0) {
                            try { RustCore.wifeyPointerMove(petHandle, ev.getRawX(), ev.getRawY(), now); } catch (Throwable ignored) {}
                        } else {
                            int sw = getResources().getDisplayMetrics().widthPixels;
                            int sh = getResources().getDisplayMetrics().heightPixels;
                            pet.lp.x = clampInt(startLpX + Math.round(dx), -winW + dp(24), sw - dp(24));
                            pet.lp.y = clampInt(startLpY + Math.round(dy), -winH + dp(24), sh - dp(24));
                            try { wm.updateViewLayout(this, pet.lp); } catch (Throwable ignored) {}
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (!touching) return false;
                    touching = false;
                    pressed = false;
                    if (petHandle != 0) {
                        try { RustCore.wifeyPointerUp(petHandle, now); } catch (Throwable ignored) {}
                        if (!moved) {
                            try { RustCore.wifeyTap(petHandle, now); } catch (Throwable ignored) {}
                        }
                    }
                    if (!moved) {
                        handler.removeCallbacks(openChatRunnable);
                        handler.postDelayed(openChatRunnable, 260);
                    } else {
                        handler.removeCallbacks(saveRunnable);
                        handler.postDelayed(saveRunnable, 260);
                        if (fallback) persistPositionNow();
                    }
                    invalidate();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (touching) {
                        touching = false;
                        pressed = false;
                        if (petHandle != 0) {
                            try { RustCore.wifeyPointerUp(petHandle, now); } catch (Throwable ignored) {}
                        }
                        handler.removeCallbacks(saveRunnable);
                        handler.postDelayed(saveRunnable, 260);
                    }
                    invalidate();
                    return true;
            }
            return false;
        }

        // -------------------------------------------------------- drawing

        private int accentColor() {
            try { return Color.parseColor(accent); } catch (Throwable e) { return Color.parseColor("#FF6FA5"); }
        }

        private void drawHeart(Canvas canvas, float cx, float cy, float r, int color) {
            Path p = new Path();
            p.moveTo(cx, cy + r);
            p.cubicTo(cx - r * 1.8f, cy - r * 0.35f, cx - r * 0.75f, cy - r * 1.65f, cx, cy - r * 0.45f);
            p.cubicTo(cx + r * 0.75f, cy - r * 1.65f, cx + r * 1.8f, cy - r * 0.35f, cx, cy + r);
            p.close();
            paint.setColor(color);
            canvas.drawPath(p, paint);
        }

        private void drawSparkle(Canvas canvas, float cx, float cy, float r, int color) {
            Path p = new Path();
            float inner = r * 0.34f;
            p.moveTo(cx, cy - r * 1.15f);
            p.quadTo(cx + inner * 0.4f, cy - inner, cx + r * 0.80f, cy);
            p.quadTo(cx + inner * 0.4f, cy + inner, cx, cy + r * 1.15f);
            p.quadTo(cx - inner * 0.4f, cy + inner, cx - r * 0.80f, cy);
            p.quadTo(cx - inner * 0.4f, cy - inner, cx, cy - r * 1.15f);
            p.close();
            paint.setColor(color);
            canvas.drawPath(p, paint);
        }

        private void drawParticles(Canvas canvas, float w, float h) {
            if (particles == null || particles.length() == 0) return;
            int accentC = accentColor();
            int soft = Color.rgb(Math.min(255, Color.red(accentC) + 70),
                    Math.min(255, Color.green(accentC) + 70), Math.min(255, Color.blue(accentC) + 70));
            for (int i = 0; i < particles.length(); i++) {
                JSONArray a = particles.optJSONArray(i);
                if (a == null) continue;
                float x = w * 0.5f + (float) a.optDouble(0, 0.0);
                float y = h * 0.5f + (float) a.optDouble(1, 0.0);
                float life = (float) a.optDouble(2, 0.0);
                if (life <= 0f) continue;
                float sz = (float) a.optDouble(3, 6.0);
                int kind = a.optInt(4, 2);
                float r = Math.max(1.6f, sz * 0.58f);
                paint.setShader(null);
                paint.setStyle(Paint.Style.FILL);
                paint.setAlpha(Math.round(Math.max(0f, Math.min(1f, life * 1.2f)) * 235f));
                if (kind == 0) {
                    drawHeart(canvas, x, y, r, accentC);
                } else if (kind == 1) {
                    drawSparkle(canvas, x, y, r, soft);
                } else {
                    paint.setColor(accentC);
                    canvas.drawCircle(x, y, r * 0.68f, paint);
                }
            }
            paint.setAlpha(255);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float base = Math.min(w, h) * 0.94f;
            float cx = w * 0.5f;
            float cy = h * 0.47f;
            float groundY = h * 0.83f;

            // Soft ground shadow: shrinks and fades while the pet is airborne.
            float ss = fallback ? 1f : Math.max(0.25f, shadowScale);
            float sa = fallback ? 0.24f : Math.max(0f, Math.min(0.55f, shadowAlpha));
            float shW = base * 0.36f * ss;
            float shH = Math.max(base * 0.045f, base * 0.085f * ss);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new RadialGradient(cx, groundY, Math.max(shW, 1f),
                    new int[]{Color.argb(Math.round(sa * 255f), 0, 0, 0),
                            Color.argb(Math.round(sa * 120f), 0, 0, 0),
                            Color.TRANSPARENT},
                    new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawOval(new RectF(cx - shW, groundY - shH, cx + shW, groundY + shH), paint);
            paint.setShader(null);

            Bitmap bmp = fallback ? fallbackBmp : frameBitmap(frameIdx);
            if (bmp != null && !bmp.isRecycled()) {
                canvas.save();
                canvas.translate(cx, cy);
                canvas.rotate((float) Math.toDegrees(rot));
                canvas.scale(flip * sx, sy);
                if (fallback && !touching) {
                    canvas.translate(0f, (float) Math.sin(nowMs / 520.0) * 2.8f *
                            getResources().getDisplayMetrics().density);
                }
                float bw = bmp.getWidth(), bh = bmp.getHeight();
                float sc = base / Math.max(bw, bh);
                paint.setAlpha(255);
                paint.setColorFilter(null);
                canvas.drawBitmap(bmp, null,
                        new RectF(-bw * sc * 0.5f, -bh * sc * 0.5f, bw * sc * 0.5f, bh * sc * 0.5f), paint);
                canvas.restore();
            } else if (fallbackBmp == null) {
                // Last-resort placeholder if even the bundled preview is gone.
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(accentColor());
                canvas.drawCircle(cx, cy, base * 0.28f, paint);
            }

            if (!fallback) drawParticles(canvas, w, h);
        }
    }
}
