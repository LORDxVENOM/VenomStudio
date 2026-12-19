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
import android.text.InputType;
import android.util.TypedValue;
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

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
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

    private static final class Pet {
        String id, name, look, image;
        int size;
        PetView view;
        WindowManager.LayoutParams lp;
    }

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
        Map<String, JSONObject> wanted = new HashMap<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject w = arr.optJSONObject(i);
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
                try { if (e.getValue().view != null) wm.removeView(e.getValue().view); } catch (Throwable ignored) {}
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
            String look = w.optString("look", "0");
            String image = w.optString("image", "");
            int size = w.optInt("size", 100);
            if (size < 60) size = 60;
            if (size > 200) size = 200;
            Pet existing = pets.get(id);
            if (existing != null) {
                boolean changed = !name.equals(existing.name) || !look.equals(existing.look)
                        || !image.equals(existing.image) || size != existing.size;
                existing.name = name; existing.look = look; existing.image = image; existing.size = size;
                if (existing.view != null && changed) {
                    existing.view.setWifey(name, look, image, size);
                    int[] dims = petDims(size);
                    existing.lp.width = dims[0];
                    existing.lp.height = dims[1];
                    try {
                        SharedPreferences pos = getSharedPreferences(PREF_POS, MODE_PRIVATE);
                        existing.lp.x = pos.getInt("x_" + id, existing.lp.x);
                        existing.lp.y = pos.getInt("y_" + id, existing.lp.y);
                        int sw2 = getResources().getDisplayMetrics().widthPixels;
                        int sh2 = getResources().getDisplayMetrics().heightPixels;
                        existing.lp.x = Math.max(-dp(40), Math.min(sw2 - dp(20), existing.lp.x));
                        existing.lp.y = Math.max(-dp(20), Math.min(sh2 - dp(30), existing.lp.y));
                        wm.updateViewLayout(existing.view, existing.lp);
                    } catch (Throwable ignored) {}
                }
                idx++;
                continue;
            }
            addPet(id, name, look, image, size, idx);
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

    private void addPet(final String id, final String name, final String look, final String image, final int size, int idx) {
        if (wm == null) return;
        final Pet p = new Pet();
        p.id = id; p.name = name; p.look = look; p.image = image; p.size = size;
        final PetView pv = new PetView(this, name, look, image, size);
        p.view = pv;
        int[] dims = petDims(size);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                dims[0], dims[1],
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        SharedPreferences pos = getSharedPreferences(PREF_POS, MODE_PRIVATE);
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        lp.x = pos.getInt("x_" + id, Math.max(dp(4), sw - dims[0] - dp(12)));
        lp.y = pos.getInt("y_" + id, Math.max(dp(80), sh / 4 + idx * dims[1]));
        p.lp = lp;
        pv.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;
            @Override public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX(); downY = ev.getRawY();
                        startX = p.lp.x; startY = p.lp.y; moved = false;
                        if (pv != null) pv.setPressedState(true);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = ev.getRawX() - downX, dy = ev.getRawY() - downY;
                        if (!moved && Math.hypot(dx, dy) > dp(7)) moved = true;
                        if (moved) {
                            int sw2 = getResources().getDisplayMetrics().widthPixels;
                            int sh2 = getResources().getDisplayMetrics().heightPixels;
                            p.lp.x = Math.max(-dp(40), Math.min(sw2 - dp(20), startX + (int) dx));
                            p.lp.y = Math.max(-dp(20), Math.min(sh2 - dp(30), startY + (int) dy));
                            try { wm.updateViewLayout(pv, p.lp); } catch (Throwable ignored) {}
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (pv != null) pv.setPressedState(false);
                        if (!moved) {
                            openChat(id);
                        } else {
                            SharedPreferences.Editor ed = getSharedPreferences(PREF_POS, MODE_PRIVATE).edit();
                            ed.putInt("x_" + id, p.lp.x).putInt("y_" + id, p.lp.y).apply();
                        }
                        return true;
                }
                return false;
            }
        });
        try {
            wm.addView(pv, lp);
            pets.put(id, p);
        } catch (Throwable ignored) {}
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

    private float[] accentColors(String look) {
        // Returns {accent, bubbleUser, bubbleWifey}
        int l = 0;
        try { l = Integer.parseInt(look); } catch (Throwable ignored) {}
        switch (l) {
            case 1: return new float[]{Color.parseColor("#FF4D7D"), Color.parseColor("#D93F6D"), Color.parseColor("#3A2230")};
            case 2: return new float[]{Color.parseColor("#E63946"), Color.parseColor("#C92F3B"), Color.parseColor("#3A2224")};
            case 3: return new float[]{Color.parseColor("#8B5CF6"), Color.parseColor("#6D46D6"), Color.parseColor("#292138")};
            case 4: return new float[]{Color.parseColor("#10B981"), Color.parseColor("#0E9A6D"), Color.parseColor("#1D342F")};
            default: return new float[]{Color.parseColor("#FF5C8A"), Color.parseColor("#E24473"), Color.parseColor("#35222D")};
        }
    }

    private void openChat(String id) {
        if (id == null || id.isEmpty()) return;
        JSONObject info = wifeyInfo(id);
        if (info == null) return;
        final String name = info.optString("name", "Wifey");
        final String look = info.optString("look", "0");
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

        float[] cols = accentColors(look);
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
        float[] cols = accentColors(currentLookForChat());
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

    private String currentLookForChat() {
        if (chatId == null) return "0";
        Pet p = pets.get(chatId);
        if (p != null) return p.look == null ? "0" : p.look;
        JSONObject info = wifeyInfo(chatId);
        return info == null ? "0" : info.optString("look", "0");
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

    private static final class PetView extends View {
        private String wifeyName;
        private String look = "0";
        private String imagePath = "";
        private int petSize = 100;
        private Bitmap photo;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Handler h = new Handler(Looper.getMainLooper());
        private boolean animating = true;
        private boolean pressed;
        private float pressAnim = 1f;
        private final Runnable tick = new Runnable() {
            @Override public void run() {
                if (pressed) pressAnim += (0.90f - pressAnim) * 0.35f;
                else pressAnim += (1f - pressAnim) * 0.22f;
                invalidate();
                if (animating) h.postDelayed(this, 33);
            }
        };

        PetView(Context c, String name, String look, String image, int size) {
            super(c);
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            setWifey(name, look, image, size);
            h.postDelayed(tick, 33);
        }

        void setWifey(String name, String look, String image, int size) {
            this.wifeyName = name == null ? "Wifey" : name;
            this.look = look == null ? "0" : look;
            this.petSize = size;
            String img = image == null ? "" : image;
            if (!img.equals(this.imagePath)) {
                this.imagePath = img;
                if (photo != null) { try { photo.recycle(); } catch (Throwable ignored) {} photo = null; }
                if (!img.isEmpty()) {
                    try { photo = BitmapFactory.decodeFile(img); } catch (Throwable ignored) { photo = null; }
                }
            }
            invalidate();
        }

        void setPressedState(boolean v) { pressed = v; invalidate(); }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            animating = false; h.removeCallbacks(tick);
            if (photo != null) { try { photo.recycle(); } catch (Throwable ignored) {} photo = null; }
        }

        private int color(String hex) { try { return Color.parseColor(hex); } catch (Throwable e) { return Color.WHITE; } }
        private static int mix(int a, int b, float f) {
            f = Math.max(0f, Math.min(1f, f));
            int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
            int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
            return Color.rgb((int) (ar + (br - ar) * f), (int) (ag + (bg - ag) * f), (int) (ab + (bb - ab) * f));
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), hgt = getHeight();
            float dp = getResources().getDisplayMetrics().density;
            float t = System.currentTimeMillis();
            float bob = (float) Math.sin(t / 520.0) * 2.8f * dp;
            float sway = (float) Math.sin(t / 900.0) * 2.4f;
            float breath = (float) Math.sin(t / 380.0);
            boolean blink = (t % 4300) < 140;
            float sf = Math.min(1.25f, Math.max(0.72f, w / (92f * dp)));

            int bodyC = color("#FFF7FB"), lineC = color("#E8CFE0"), accentC = color("#FF5C8A"),
                    eyeC = color("#2B1B2D"), blushC = color("#FF9FBF");
            int lk = 0; try { lk = Integer.parseInt(look); } catch (Throwable ignored) {}
            switch (lk) {
                case 1: bodyC = color("#FFE4EF"); lineC = color("#F3AFC8"); accentC = color("#FF4D7D"); blushC = color("#FF7FA8"); break;
                case 2: bodyC = color("#FFD9D9"); lineC = color("#E89999"); accentC = color("#E63946"); blushC = color("#FF8C8C"); break;
                case 3: bodyC = color("#EFE3FF"); lineC = color("#C4A7F0"); accentC = color("#8B5CF6"); blushC = color("#CBA9FF"); break;
                case 4: bodyC = color("#DFF8F0"); lineC = color("#9ADFCB"); accentC = color("#10B981"); blushC = color("#7EDDBB"); break;
                default: break;
            }

            float cx = w / 2f;
            float baseY = hgt * 0.82f;
            float scale = pressAnim;

            // 3D ground shadow (flattens and fades as the pet floats up)
            float lift = Math.max(0f, -bob) + 6f * dp;
            float shW = w * (0.34f - lift / (hgt * 3.2f));
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(cx, hgt * 0.845f, Math.max(w * 0.16f, shW * 1.5f),
                    new int[]{0x66000000, 0x30000000, 0x00000000}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawOval(new RectF(cx - shW * 1.5f, hgt * 0.815f, cx + shW * 1.5f, hgt * 0.885f), p);
            p.setShader(null);

            canvas.save();
            canvas.translate(0, bob);
            canvas.rotate(sway, cx, baseY);
            canvas.scale(scale, scale, cx, baseY);

            if (photo != null) {
                drawPhoto(canvas, w, hgt, dp, t, breath, accentC, lineC);
            } else {
                drawBlob(canvas, w, hgt, dp, t, breath, blink, bodyC, lineC, accentC, eyeC, blushC);
            }
            canvas.restore();

            // floating sparkles / hearts
            drawSparkles(canvas, w, hgt, dp, t, accentC);

            // name label under the pet
            String label = wifeyName == null ? "Wifey" : wifeyName.trim();
            if (label.isEmpty()) label = "Wifey";
            if (label.length() > 12) label = label.substring(0, 11) + "…";
            txtPaint.setTypeface(Typeface.DEFAULT_BOLD);
            txtPaint.setTextAlign(Paint.Align.CENTER);
            txtPaint.setTextSize(9.5f * getResources().getDisplayMetrics().scaledDensity * sf);
            txtPaint.setStyle(Paint.Style.STROKE);
            txtPaint.setStrokeWidth(2.8f * dp * sf);
            txtPaint.setColor(0xDD1A1420);
            float ty = hgt * 0.975f;
            canvas.drawText(label, w / 2f, ty, txtPaint);
            txtPaint.setStyle(Paint.Style.FILL);
            txtPaint.setColor(0xFFFFFFFF);
            canvas.drawText(label, w / 2f, ty, txtPaint);
        }

        private void drawSparkles(Canvas canvas, float w, float hgt, float dp, float t, int accentC) {
            float cyc = (t % 3600) / 3600f;
            float a = (float) Math.sin(cyc * Math.PI);
            float ox = (float) Math.sin(t / 700.0) * w * 0.08f;
            float px = w * 0.82f + ox, py = hgt * 0.10f - cyc * hgt * 0.04f + (float) Math.sin(t / 600.0) * 2f * dp;
            p.setStyle(Paint.Style.FILL);
            p.setColor(accentC); p.setAlpha((int) (170 * a));
            float r = 3.2f * dp;
            Path heart = new Path();
            heart.moveTo(px, py + r);
            heart.cubicTo(px - r * 1.7f, py - r * 0.4f, px - r * 0.7f, py - r * 1.6f, px, py - r * 0.5f);
            heart.cubicTo(px + r * 0.7f, py - r * 1.6f, px + r * 1.7f, py - r * 0.4f, px, py + r);
            heart.close();
            canvas.drawPath(heart, p);
            p.setAlpha(255);

            float s2 = 0.5f + 0.5f * (float) Math.sin(t / 300.0);
            float sx = w * 0.14f + (float) Math.cos(t / 850.0) * w * 0.03f, sy = hgt * 0.26f;
            p.setColor(0xFFFFFFFF); p.setAlpha((int) (140 * s2 + 50));
            canvas.drawCircle(sx, sy, 1.7f * dp, p);
            canvas.drawCircle(sx, sy, 3.2f * dp + s2 * 1.2f * dp, new Paint(Paint.ANTI_ALIAS_FLAG) {{ setStyle(Paint.Style.STROKE); setStrokeWidth(1f * dp); setColor(0xFFFFFFFF); setAlpha((int) (70 * s2)); }});
            p.setAlpha(255);
        }

        private void drawPhoto(Canvas canvas, float w, float hgt, float dp, float t, float breath, int accentC, int lineC) {
            float left = w * 0.13f, right = w * 0.87f, top = hgt * 0.07f, bottom = hgt * 0.76f;
            float rad = w * 0.22f;
            RectF box = new RectF(left, top, right, bottom);
            // glowing 3D frame
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(left, top, right, bottom,
                    new int[]{mix(accentC, Color.WHITE, 0.45f), accentC, mix(accentC, Color.BLACK, 0.35f)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(new RectF(left - dp * 3.2f, top - dp * 3.2f, right + dp * 3.2f, bottom + dp * 3.2f), rad + dp * 3f, rad + dp * 3f, p);
            p.setShader(null);

            // photo clipped into rounded 3D tile with breathing squash/stretch
            canvas.save();
            canvas.scale(1f - 0.012f * breath, 1f + 0.025f * breath, w / 2f, bottom);
            Path clip = new Path();
            clip.addRoundRect(box, rad, rad, Path.Direction.CW);
            canvas.clipPath(clip);
            imgPaint.setShader(null);
            imgPaint.setFilterBitmap(true);
            try {
                BitmapShader sh = new BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                float bw = photo.getWidth(), bh = photo.getHeight();
                float s = Math.max(box.width() / bw, box.height() / bh);
                Matrix m = new Matrix();
                m.setScale(s, s);
                m.postTranslate(box.centerX() - bw * s / 2f, box.centerY() - bh * s / 2f);
                sh.setLocalMatrix(m);
                imgPaint.setShader(sh);
                canvas.drawRect(box, imgPaint);
                imgPaint.setShader(null);
            } catch (Throwable ignored) {}
            // glossy 3D glass highlight
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(left, top, left + box.width() * 0.7f, top + box.height() * 0.62f,
                    new int[]{0x55FFFFFF, 0x18FFFFFF, 0x00FFFFFF}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawOval(new RectF(left + box.width() * 0.04f, top + box.height() * 0.03f, left + box.width() * 0.78f, top + box.height() * 0.46f), p);
            p.setShader(null);
            // rim shadow
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp * 1.2f);
            p.setColor(0x55000000);
            canvas.drawRoundRect(box, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
            canvas.restore();

            // endearing tiny bow / heart badge on top corner
            float bx = right - w * 0.02f, by = top + hgt * 0.02f;
            p.setColor(accentC);
            Path heart = new Path();
            float r = 4.2f * dp * Math.max(0.75f, w / (92f * dp));
            heart.moveTo(bx, by + r);
            heart.cubicTo(bx - r * 1.7f, by - r * 0.4f, bx - r * 0.7f, by - r * 1.6f, bx, by - r * 0.5f);
            heart.cubicTo(bx + r * 0.7f, by - r * 1.6f, bx + r * 1.7f, by - r * 0.4f, bx, by + r);
            heart.close();
            canvas.drawPath(heart, p);
            p.setColor(0x99FFFFFF);
            canvas.drawCircle(bx - r * 0.35f, by - r * 0.35f, r * 0.22f, p);
        }

        private void drawBlob(Canvas canvas, float w, float hgt, float dp, float t, float breath, boolean blink,
                              int bodyC, int lineC, int accentC, int eyeC, int blushC) {
            // soft squash & stretch anchored at the bottom
            canvas.save();
            canvas.scale(1f - 0.014f * breath, 1f + 0.026f * breath, w / 2f, hgt * 0.80f);

            float L = w * 0.15f, R = w * 0.85f, T = hgt * 0.10f, B = hgt * 0.79f;
            float r = w * 0.35f;
            Path body = new Path();
            body.moveTo(L, B);
            body.lineTo(L, T + r);
            body.cubicTo(L, T, L + w * 0.10f, T, w / 2f, T);
            body.cubicTo(R - w * 0.10f, T, R, T, R, T + r);
            body.lineTo(R, B);
            float wave = w * 0.14f;
            body.quadTo(R - wave * 0.5f, B + w * 0.075f, R - wave, B - w * 0.01f);
            body.quadTo(R - wave * 1.5f, B + w * 0.075f, R - wave * 2f, B - w * 0.01f);
            body.quadTo(R - wave * 2.5f, B + w * 0.075f, R - wave * 3f, B - w * 0.01f);
            body.quadTo(R - wave * 3.5f, B + w * 0.075f, R - wave * 4f, B - w * 0.01f);
            body.quadTo(R - wave * 4.5f, B + w * 0.075f, L, B - w * 0.01f);
            body.close();

            // drop shadow under the skirt for depth
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x22000000);
            canvas.drawOval(new RectF(L + w * 0.03f, B - hgt * 0.03f, R - w * 0.03f, B + hgt * 0.045f), p);
            // 3D shaded body
            p.setShader(new RadialGradient(w * 0.37f, hgt * 0.29f, w * 0.72f,
                    new int[]{mix(bodyC, Color.WHITE, 0.82f), mix(bodyC, Color.WHITE, 0.18f), bodyC, mix(bodyC, 0x000000, 0.28f)},
                    new float[]{0f, 0.28f, 0.62f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawPath(body, p);
            p.setShader(null);

            // inner rim light and outer line
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.6f * dp);
            p.setColor(lineC);
            canvas.drawPath(body, p);
            p.setColor(0x66FFFFFF);
            p.setStrokeWidth(2.2f * dp);
            Path rim = new Path();
            rim.moveTo(L + w * 0.05f, B - hgt * 0.08f);
            rim.lineTo(L + w * 0.05f, T + r * 0.95f);
            rim.quadTo(L + w * 0.08f, T + hgt * 0.035f, w * 0.42f, T + hgt * 0.02f);
            canvas.drawPath(rim, p);
            p.setStyle(Paint.Style.FILL);

            // belly sheen
            p.setShader(new RadialGradient(w * 0.46f, hgt * 0.63f, w * 0.24f,
                    new int[]{0x55FFFFFF, 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawOval(new RectF(w * 0.27f, hgt * 0.55f, w * 0.65f, hgt * 0.75f), p);
            p.setShader(null);

            // 3D bow on top with gradient + glint
            float bx = w * 0.66f, by = hgt * 0.14f;
            p.setShader(new LinearGradient(bx - w * 0.16f, by - hgt * 0.09f, bx + w * 0.16f, by + hgt * 0.08f,
                    new int[]{mix(accentC, Color.WHITE, 0.45f), accentC, mix(accentC, Color.BLACK, 0.28f)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            Path bowL = new Path();
            bowL.moveTo(bx, by);
            bowL.cubicTo(bx - w * 0.16f, by - hgt * 0.12f, bx - w * 0.20f, by + hgt * 0.09f, bx, by + 1f * dp);
            bowL.close();
            canvas.drawPath(bowL, p);
            Path bowR = new Path();
            bowR.moveTo(bx, by);
            bowR.cubicTo(bx + w * 0.16f, by - hgt * 0.12f, bx + w * 0.20f, by + hgt * 0.09f, bx, by + 1f * dp);
            bowR.close();
            canvas.drawPath(bowR, p);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.1f * dp);
            p.setColor(mix(accentC, Color.BLACK, 0.25f));
            canvas.drawPath(bowL, p);
            canvas.drawPath(bowR, p);
            p.setStyle(Paint.Style.FILL);
            canvas.drawCircle(bx, by + 1f * dp, w * 0.048f, p);
            p.setColor(0x99FFFFFF);
            canvas.drawCircle(bx - w * 0.015f, by - hgt * 0.006f, w * 0.017f, p);

            // 3D glossy blush
            float blx = w * 0.29f, bly = hgt * 0.535f, brr = w * 0.085f;
            p.setShader(new RadialGradient(blx, bly, brr,
                    new int[]{Color.argb(190, Color.red(blushC), Color.green(blushC), Color.blue(blushC)), 0x00FFFFFF},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            // use opaque edge color close to body for a soft fade
            p.setShader(new RadialGradient(blx - w * 0.26f, bly, brr,
                    new int[]{Color.argb(185, Color.red(blushC), Color.green(blushC), Color.blue(blushC)),
                            Color.argb(0, Color.red(bodyC), Color.green(bodyC), Color.blue(bodyC))},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            // (simple two-step alpha circles so it blends on every Android GPU path)
            p.setShader(null);
            p.setColor(blushC); p.setAlpha(165);
            canvas.drawCircle(w * 0.30f, hgt * 0.54f, w * 0.065f, p);
            p.setAlpha(255);
            p.setColor(blushC); p.setAlpha(90);
            canvas.drawCircle(w * 0.70f, hgt * 0.54f, w * 0.065f, p);
            p.setAlpha(255);

            // 3D eyes with gradient and big specular glints
            if (blink) {
                p.setColor(eyeC);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2f * dp);
                p.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawLine(w * 0.355f, hgt * 0.455f, w * 0.43f, hgt * 0.455f, p);
                canvas.drawLine(w * 0.57f, hgt * 0.455f, w * 0.645f, hgt * 0.455f, p);
                p.setStyle(Paint.Style.FILL);
            } else {
                drawEye(canvas, w * 0.395f, hgt * 0.45f, w * 0.043f, hgt * 0.062f, eyeC, dp);
                drawEye(canvas, w * 0.605f, hgt * 0.45f, w * 0.043f, hgt * 0.062f, eyeC, dp);
            }

            // smile
            p.setColor(eyeC);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f * dp);
            p.setStrokeCap(Paint.Cap.ROUND);
            Path smile = new Path();
            smile.moveTo(w * 0.435f, hgt * 0.565f);
            smile.quadTo(w * 0.50f, hgt * 0.63f, w * 0.565f, hgt * 0.565f);
            canvas.drawPath(smile, p);
            p.setStyle(Paint.Style.FILL);
            canvas.restore();
        }

        private void drawEye(Canvas canvas, float cx, float cy, float rx, float ry, int eyeC, float dp) {
            RectF oval = new RectF(cx - rx, cy - ry, cx + rx, cy + ry);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(cx - rx * 0.25f, cy - ry * 0.35f, ry * 1.15f,
                    new int[]{mix(eyeC, Color.WHITE, 0.28f), eyeC, mix(eyeC, Color.BLACK, 0.5f)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawOval(oval, p);
            p.setShader(null);
            p.setColor(0xFFFFFFFF);
            canvas.drawCircle(cx - rx * 0.32f, cy - ry * 0.38f, rx * 0.42f, p);
            p.setColor(0xBBFFFFFF);
            canvas.drawCircle(cx + rx * 0.34f, cy + ry * 0.34f, rx * 0.18f, p);
        }
    }
}
