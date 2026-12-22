package ai.venomstudio;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.net.wifi.WifiManager;
import android.app.NotificationManager;
import android.provider.DocumentsContract;

import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The bridge between the web UI and Android. */
public final class Bridge {
    public static final int REQ_MODEL = 201;
    public static final int REQ_IMAGE = 202;
    public static final int REQ_FOLDER = 203;
    public static final int REQ_FILE = 204;
    public static final int REQ_TAKE_PHOTO = 205;
    public static final int REQ_CHAT_IMAGE = 206;
    public static final int REQ_WIFEY_IMAGE = 207;
    public static final int REQ_MC_FOLDER = 208;
    public static final int REQ_MC_ZIP = 209;
    public static final int REQ_WIFEY_ANIM = 210;
    public static final int REQ_WIFEY_SHEET = 211;
    public static final int REQ_WIFEY_FOLDER = 212;
    public static final int REQ_CHAT_DOC = 213;
    public static final int REQ_PERM = 100;
    public static final int REQ_AUDIO = 101;

    private final MainActivity activity;
    private final Context c;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private volatile Process shellProc;

    // Focus Mode state (priority + pause own background work). 
    // Android does not allow killing other apps without root/system.
    // Focus Mode = prioritize VenomStudio + pause own background work + optional DND.
    private volatile boolean focusMode = false;
    private PowerManager.WakeLock focusWakeLock;
    private WifiManager.WifiLock focusWifiLock;
    private int prevDndFilter = -1;
    private volatile Process gitProc;
    private volatile boolean linuxInstalling;
    private volatile boolean loadingModel;
    private volatile boolean storagePending;

    private Uri pendingModelUri;
    private String pendingModelName;

    public Bridge(MainActivity a) {
        this.activity = a;
        this.c = a.getApplicationContext();
        Downloader.addListener(new Downloader.Listener() {
            @Override public void onEvent(JSONObject event) {
                emit("download", event);
                if ("done".equals(event.optString("state"))) {
                    invalidateModelCaches();
                    warmModelCaches();
                }
            }
        });
        Downloader.restore(c);
        VenomService.setExitFocusHandler(new Runnable() {
            @Override public void run() {
                // Called from service when user taps "Exit Focus" in notification.
                // Android does not allow killing other apps without root/system.
                // Focus Mode = prioritize VenomStudio + pause own background work + optional DND.
                focusMode = false;
                releaseFocusLocks();
                restoreDnd();
                Downloader.resumeFocusPaused(c);
                try { Settings.patch(c, "focus", false); } catch (Exception ignored) {}
                emit("focusChanged", obj("on", false));
                emit("toast", obj("message", "Focus Mode off"));
            }
        });
    }

    // ---------------------------------------------------------------- events

    public void emit(String type, JSONObject payload) {
        final JSONObject o = payload == null ? new JSONObject() : payload;
        try { o.put("type", type); } catch (Exception ignored) {}
        if (type != null && type.toLowerCase(Locale.US).contains("error")) {
            android.util.Log.e("VenomBridge", type + ": " + o.toString());
        }
        final String js = "window.VS&&window.VS.native(" + JSONObject.quote(o.toString()) + ");";
        ui.post(new Runnable() {
            @Override public void run() {
                try { activity.eval(js); } catch (Exception ignored) {}
            }
        });
    }

    public void emit(String type) { emit(type, new JSONObject()); }

    private void toast(final String msg) {
        ui.post(new Runnable() {
            @Override public void run() { Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show(); }
        });
    }

    // ---------------------------------------------------------------- voice

    private android.speech.SpeechRecognizer speech;
    private boolean voiceListening;
    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady;
    private String pendingSpeak;
    private java.util.Locale ttsLocale;

    /** Locale for the app's selected UI language (falls back to the system locale). */
    private java.util.Locale appLocale() {
        try {
            String code = Settings.language(c);
            if (code != null && !code.trim().isEmpty()) {
                String tag = code.trim();
                if (tag.equals("zh")) tag = "zh-CN";
                java.util.Locale loc = java.util.Locale.forLanguageTag(tag);
                if (loc != null && loc.getLanguage() != null && !loc.getLanguage().isEmpty()) return loc;
            }
        } catch (Throwable ignored) {}
        return java.util.Locale.getDefault();
    }

    /** Applies a locale to TTS, falling back to the system locale then US English. */
    private boolean applyTtsLocale(java.util.Locale want) {
        if (tts == null) return false;
        java.util.Locale loc = want == null ? java.util.Locale.getDefault() : want;
        int lang = tts.setLanguage(loc);
        if (lang == android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                || lang == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) {
            loc = java.util.Locale.getDefault();
            lang = tts.setLanguage(loc);
            if (lang == android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                    || lang == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) {
                loc = java.util.Locale.US;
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

    /** Apply the voice the user picked in Settings, but only if it matches the
     *  current reply language and is an offline voice. */
    private void applySavedVoice(android.speech.tts.TextToSpeech t, java.util.Locale loc) {
        try {
            String saved = Settings.load(c).optString("ttsVoice", "");
            if (saved == null || saved.trim().isEmpty()) return;
            java.util.Set<android.speech.tts.Voice> voices = t.getVoices();
            if (voices == null) return;
            for (android.speech.tts.Voice v : voices) {
                if (v == null || !saved.equals(v.getName()) || v.isNetworkConnectionRequired()) continue;
                java.util.Locale vl = v.getLocale();
                if (vl != null && loc != null && loc.getLanguage().equalsIgnoreCase(vl.getLanguage())) t.setVoice(v);
                return;
            }
        } catch (Throwable ignored) {}
    }

    /** List installed offline voices for the Settings picker. Initializes TTS
     *  on first use and pushes a "ttsVoices" event when the list is ready. */
    @JavascriptInterface
    public String listVoices() {
        if (tts != null && ttsReady) return voicesJson().toString();
        initTtsForVoices();
        return "[]";
    }

    private void initTtsForVoices() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    if (tts != null) return;
                    tts = new android.speech.tts.TextToSpeech(c, new android.speech.tts.TextToSpeech.OnInitListener() {
                        @Override public void onInit(int status) {
                            if (status != android.speech.tts.TextToSpeech.SUCCESS) {
                                resetTts();
                                emit("ttsVoices", obj("voices", new JSONArray()));
                                return;
                            }
                            ttsReady = true;
                            try { applyTtsLocale(appLocale()); } catch (Throwable ignored) {}
                            emit("ttsVoices", obj("voices", voicesJson()));
                        }
                    });
                } catch (Throwable e) {
                    emit("ttsVoices", obj("voices", new JSONArray()));
                }
            }
        });
    }

    private JSONArray voicesJson() {
        JSONArray out = new JSONArray();
        try {
            if (tts == null) return out;
            java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
            if (voices == null) return out;
            List<android.speech.tts.Voice> list = new ArrayList<>(voices);
            java.util.Collections.sort(list, new java.util.Comparator<android.speech.tts.Voice>() {
                @Override public int compare(android.speech.tts.Voice a, android.speech.tts.Voice b) {
                    boolean an = a != null && a.isNetworkConnectionRequired();
                    boolean bn = b != null && b.isNetworkConnectionRequired();
                    if (an != bn) return an ? 1 : -1;
                    String al = a == null || a.getLocale() == null ? "" : a.getLocale().toLanguageTag();
                    String bl = b == null || b.getLocale() == null ? "" : b.getLocale().toLanguageTag();
                    int c = al.compareToIgnoreCase(bl);
                    if (c != 0) return c;
                    return (a == null ? "" : a.getName()).compareToIgnoreCase(b == null ? "" : b.getName());
                }
            });
            for (android.speech.tts.Voice v : list) {
                if (v == null || v.isNetworkConnectionRequired()) continue;
                JSONObject o = new JSONObject();
                String tag = v.getLocale() == null ? "" : v.getLocale().toLanguageTag();
                String label = v.getName();
                if (tag != null && !tag.isEmpty()) label = tag + " · " + v.getName();
                o.put("name", v.getName());
                o.put("locale", tag == null ? "" : tag);
                o.put("label", label);
                o.put("network", v.isNetworkConnectionRequired());
                o.put("quality", v.getQuality());
                o.put("latency", v.getLatency());
                out.put(o);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** Save the user's chosen offline TTS voice (empty = automatic). */
    @JavascriptInterface
    public void setVoice(String name) {
        final String picked = name == null ? "" : name.trim();
        try { Settings.patch(c, "ttsVoice", picked); } catch (Throwable ignored) {}
        ui.post(new Runnable() {
            @Override public void run() {
                resetTts();
                emit("toast", obj("message", picked.isEmpty() ? "Voice set to automatic" : "Voice saved"));
            }
        });
    }

    /** Start offline speech-to-text input (user taps the mic button). */
    @JavascriptInterface
    public void startVoiceInput() {
        if (Build.VERSION.SDK_INT >= 23
                && activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ui.post(new Runnable() {
                @Override public void run() {
                    try {
                        activity.requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
                    } catch (Exception e) {
                        emit("voiceError", obj("message", "Could not request microphone permission"));
                    }
                }
            });
            return;
        }
        ui.post(new Runnable() { @Override public void run() { startVoiceOnUi(); } });
    }

    private void destroySpeech() {
        android.speech.SpeechRecognizer s = speech;
        speech = null;
        voiceListening = false;
        if (s == null) return;
        try { s.setRecognitionListener(null); } catch (Throwable ignored) {}
        try { s.cancel(); } catch (Throwable ignored) {}
        try { s.destroy(); } catch (Throwable ignored) {}
    }

    private void startVoiceOnUi() {
        try {
            destroySpeech();
            boolean onDevice = false;
            if (Build.VERSION.SDK_INT >= 31) {
                // API 31+: strictly use Android's on-device recognizer (offline only).
                boolean available = true;
                if (Build.VERSION.SDK_INT >= 33) {
                    try { available = android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(c); }
                    catch (Throwable t) { available = false; }
                }
                if (!available) {
                    emit("voiceError", obj("message", "Offline speech recognition isn't available. In Android Settings, download your language for on-device speech (Languages & input → On-device speech recognition), then try again."));
                    return;
                }
                try {
                    speech = android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(activity);
                    onDevice = speech != null;
                } catch (Throwable t) { speech = null; }
                if (speech == null) {
                    emit("voiceError", obj("message", "Offline speech recognition isn't available on this device. Download an on-device speech language in Android Settings, then try again."));
                    return;
                }
            } else {
                boolean avail;
                try { avail = android.speech.SpeechRecognizer.isRecognitionAvailable(c); } catch (Throwable t) { avail = false; }
                if (!avail) {
                    emit("voiceError", obj("message", "Speech recognition isn't available on this device. Enable a speech service with offline language data in Android settings."));
                    return;
                }
                try {
                    speech = android.speech.SpeechRecognizer.createSpeechRecognizer(activity);
                } catch (Throwable e) {
                    emit("voiceError", obj("message", "Speech recognition isn't available on this device."));
                    return;
                }
            }
            final boolean off = onDevice;
            speech.setRecognitionListener(new android.speech.RecognitionListener() {
                @Override public void onReadyForSpeech(android.os.Bundle params) { emit("voiceState", obj("state", "listening")); }
                @Override public void onBeginningOfSpeech() { emit("voiceState", obj("state", "speaking")); }
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() { emit("voiceState", obj("state", "processing")); }
                @Override public void onError(int error) {
                    voiceListening = false;
                    emit("voiceError", obj2("message", speechErrorMessage(error), "code", error));
                    destroySpeech();
                }
                @Override public void onResults(android.os.Bundle results) {
                    voiceListening = false;
                    ArrayList<String> matches = results == null ? null
                            : results.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                    String text = (matches != null && !matches.isEmpty() && matches.get(0) != null) ? matches.get(0).trim() : "";
                    if (text.isEmpty()) emit("voiceError", obj("message", "Didn't catch that — please try again."));
                    else emit("voiceResult", obj3("text", text, "final", true, "onDevice", off));
                    destroySpeech();
                }
                @Override public void onPartialResults(android.os.Bundle partial) {
                    ArrayList<String> matches = partial == null ? null
                            : partial.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                    String text = (matches != null && !matches.isEmpty() && matches.get(0) != null) ? matches.get(0).trim() : "";
                    if (!text.isEmpty()) emit("voicePartial", obj("text", text));
                }
                @Override public void onEvent(int eventType, android.os.Bundle params) {}
            });
            android.content.Intent i = new android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            String lang = appLocale().toLanguageTag();
            i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang);
            i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
            i.putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            i.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            // Preference hint for older devices; API 31+ already uses the on-device recognizer.
            i.putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            i.putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, c.getPackageName());
            speech.startListening(i);
            voiceListening = true;
            emit("voiceState", obj("state", "starting"));
        } catch (Throwable e) {
            voiceListening = false;
            destroySpeech();
            emit("voiceError", obj("message", "Could not start voice input: " + e.getMessage()));
        }
    }

    private static String speechErrorMessage(int error) {
        switch (error) {
            case 1: case 2: case 4: case 11:
                return "Offline speech recognition couldn't run. Download your language for on-device speech in Android Settings (Languages & input → On-device speech recognition), then try again.";
            case 3: return "Microphone audio error — check that no other app is using the mic.";
            case 5: return "Voice input was interrupted.";
            case 6: return "Didn't hear anything — tap the mic and speak.";
            case 7: return "Didn't catch that — please try again.";
            case 8: return "Speech recognizer is busy — try again in a moment.";
            case 9: return "Microphone permission is required for voice input.";
            case 10: return "Too many voice requests — try again in a moment.";
            case 12: case 13:
                return "Your language isn't available for offline speech. Download it in Android's on-device speech recognition settings.";
            default:
                return "Voice input failed (code " + error + "). Check that offline speech recognition is set up.";
        }
    }

    @JavascriptInterface
    public void stopVoiceInput() {
        ui.post(new Runnable() {
            @Override public void run() {
                destroySpeech();
                emit("voiceState", obj("state", "idle"));
            }
        });
    }

    /** Speak text aloud using the device's offline TTS engine. */
    @JavascriptInterface
    public void speak(final String text) {
        if (text == null || text.trim().isEmpty()) return;
        final String clean = speechClean(text);
        if (clean.isEmpty()) return;
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    if (tts != null && ttsReady) {
                        java.util.Locale want = appLocale();
                        if (ttsLocale == null || !ttsLocale.getLanguage().equals(want.getLanguage())
                                || !ttsLocale.getCountry().equals(want.getCountry())) {
                            if (!applyTtsLocale(want)) {
                                resetTts();
                                emit("voiceError", obj("message", "No offline voice is installed for speaking replies. Download a text-to-speech voice in Android Settings."));
                                return;
                            }
                        }
                        doSpeak(clean);
                        return;
                    }
                    pendingSpeak = clean;
                    if (tts == null) {
                        tts = new android.speech.tts.TextToSpeech(c, new android.speech.tts.TextToSpeech.OnInitListener() {
                            @Override public void onInit(int status) {
                                if (status != android.speech.tts.TextToSpeech.SUCCESS) {
                                    resetTts();
                                    emit("voiceError", obj("message", "Text-to-speech isn't available on this device."));
                                    return;
                                }
                                try {
                                    if (tts == null) return;
                                    if (!applyTtsLocale(appLocale())) {
                                        resetTts();
                                        emit("voiceError", obj("message", "No offline voice is installed for speaking replies. Download a text-to-speech voice in Android Settings."));
                                        return;
                                    }
                                    tts.setSpeechRate(1.0f);
                                    tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                                        @Override public void onStart(String utteranceId) {
                                            emit("voiceState", obj("state", "speaking_reply"));
                                        }
                                        @Override public void onDone(String utteranceId) {
                                            emit("voiceState", obj("state", "idle"));
                                        }
                                        @Override public void onError(String utteranceId) {
                                            emit("voiceState", obj("state", "idle"));
                                        }
                                    });
                                    ttsReady = true;
                                    if (pendingSpeak != null) {
                                        String p = pendingSpeak;
                                        pendingSpeak = null;
                                        doSpeak(p);
                                    }
                                } catch (Throwable e) {
                                    resetTts();
                                    emit("voiceError", obj("message", "Text-to-speech failed: " + e.getMessage()));
                                }
                            }
                        });
                    }
                } catch (Throwable e) {
                    resetTts();
                    emit("voiceError", obj("message", "Text-to-speech failed: " + e.getMessage()));
                }
            }
        });
    }

    /** Prefer a non-network voice in the requested language so replies stay offline. */
    private static void pickOfflineVoice(android.speech.tts.TextToSpeech tts, java.util.Locale loc) {
        try {
            java.util.Set<android.speech.tts.Voice> voices = tts.getVoices();
            if (voices == null || loc == null) return;
            android.speech.tts.Voice best = null;
            boolean bestExact = false;
            for (android.speech.tts.Voice v : voices) {
                if (v == null || v.isNetworkConnectionRequired()) continue;
                java.util.Locale vl = v.getLocale();
                if (vl == null || !loc.getLanguage().equalsIgnoreCase(vl.getLanguage())) continue;
                boolean exact = loc.getCountry().equalsIgnoreCase(vl.getCountry());
                if (best == null || (exact && !bestExact)) { best = v; bestExact = exact; }
            }
            if (best != null) tts.setVoice(best);
        } catch (Throwable ignored) {}
    }

    private void resetTts() {
        ttsReady = false;
        ttsLocale = null;
        pendingSpeak = null;
        android.speech.tts.TextToSpeech old = tts;
        tts = null;
        if (old != null) {
            try { old.stop(); } catch (Throwable ignored) {}
            try { old.shutdown(); } catch (Throwable ignored) {}
        }
    }

    private void doSpeak(String text) {
        try {
            if (tts == null || !ttsReady) return;
            tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "venom-reply");
        } catch (Throwable ignored) {}
    }

    @JavascriptInterface
    public void stopSpeak() {
        ui.post(new Runnable() {
            @Override public void run() {
                pendingSpeak = null;
                try { if (tts != null) tts.stop(); } catch (Throwable ignored) {}
                emit("voiceState", obj("state", "idle"));
            }
        });
    }

    /** Strip markdown/code so TTS reads clean sentences instead of symbols. */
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

    // ---------------------------------------------------------------- state

    /** Decoded background data URL, cached so a big image is not re-encoded on
     *  every state read (and never on the WebView's JS thread). */
    private static volatile String bgDataCache = null;
    private static volatile long bgDataCacheMtime = 0;

    @JavascriptInterface
    public String init() {
        JSONObject s = Settings.load(c);
        final boolean hasBg = Settings.background(c).isFile();
        final boolean modelsWarm = modelListCache != null;
        try {
            // Never walk shared storage on the WebView thread: if the list is not
            // cached yet, return an empty list and push it when the scan is done.
            s.put("models", modelsWarm ? cachedModelListObj() : new JSONArray());
            s.put("engine", Engine.installed(c));
            s.put("git", Engine.gitInstalled(c));
            s.put("server", serverJson());
            s.put("storageGranted", storageGranted());
            s.put("freeBytes", ModelStore.freeBytes(c));
            s.put("freeText", ModelStore.human(ModelStore.freeBytes(c)));
            s.put("paths", pathsJson());
            s.put("device", deviceJson());
            s.put("downloads", Downloader.list());
            s.put("hasBackground", hasBg);
            s.put("version", "1.9.4");
            String bg = bgDataCache;
            s.put("backgroundData", hasBg && bg != null ? bg : "");
        } catch (Exception ignored) {}
        // Repair/upgrade the bundled engine (including the LiteRT runtime) in the background.
        pool.execute(new Runnable() {
            @Override public void run() {
                try { Engine.install(c, null); } catch (Exception ignored) {}
            }
        });
        // Decode the background off the UI thread and push it when ready.
        if (hasBg && bgDataCache == null) {
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        String data = backgroundData();
                        if (data != null && !data.isEmpty()) {
                            JSONObject bg = new JSONObject();
                            bg.put("dataUrl", data);
                            bg.put("path", Settings.background(c).getAbsolutePath());
                            emit("background", bg);
                        }
                    } catch (Exception ignored) {}
                }
            });
        }
        // Scan the model folders and GGUF headers on a worker thread; the JS side
        // updates on modelsChanged instead of blocking the first frame.
        if (!modelsWarm) warmModelCaches();
        return s.toString();
    }

    @JavascriptInterface
    public String getState() { return init(); }

    /** Cheap state for hot screens (Image Studio): no background decode, no model scan. */
    @JavascriptInterface
    public String lightState() {
        JSONObject s = new JSONObject();
        try {
            s.put("engine", Engine.installed(c));
            s.put("git", Engine.gitInstalled(c));
            s.put("imageEngine", Engine.imageInstalled(c));
            s.put("server", serverJson());
            s.put("freeBytes", ModelStore.freeBytes(c));
            s.put("freeText", ModelStore.human(ModelStore.freeBytes(c)));
            s.put("device", deviceJson());
            s.put("rustCore", RustCore.versionOrOff());
            s.put("version", "1.9.4");
        } catch (Exception ignored) {}
        return s.toString();
    }

    @JavascriptInterface
    public void saveSettings(String json) {
        try {
            JSONObject patch = new JSONObject(json);
            JSONObject cur = Settings.load(c);
            String oldWorkspace = cur.optString("workspace", "");
            java.util.Iterator<String> it = patch.keys();
            while (it.hasNext()) {
                String k = it.next();
                cur.put(k, patch.get(k));
            }
            Settings.save(c, cur);
            if (!cur.optString("workspace", "").equals(oldWorkspace)) { invalidateModelCaches(); warmModelCaches(); }
            String w = cur.optString("workspace", Settings.DEFAULT_WORKSPACE);
            File wd = new File(w);
            if (!wd.exists()) wd.mkdirs();
            Settings.modelsDir(c).mkdirs();
            emit("settingsSaved", cur);
        } catch (Exception e) {
            emit("toast", obj("message", "Could not save settings: " + e.getMessage()));
        }
    }

    @JavascriptInterface
    public void setOnboarded(boolean v) {
        Settings.patch(c, "onboarded", v);
        emit("onboarded", obj("value", v));
    }

    @JavascriptInterface
    public void resetOnboarding() {
        Settings.patch(c, "onboarded", false);
        emit("onboardingReset");
    }

    @JavascriptInterface
    public String getWorkspace() { return Settings.workspace(c); }

    @JavascriptInterface
    public void setWorkspace(String path) {
        try {
            File f = new File(path);
            if (!f.isAbsolute()) throw new Exception("Use an absolute path");
            if (!f.exists() && !f.mkdirs()) throw new Exception("Could not create folder");
            Settings.patch(c, "workspace", Settings.migrateWorkspace(f.getAbsolutePath()));
            Settings.modelsDir(c).mkdirs();
            emit("workspaceChanged", pathsJson());
            emit("toast", obj("message", "Workspace set to " + f.getAbsolutePath()));
        } catch (Exception e) {
            emit("toast", obj("message", e.getMessage()));
        }
    }

    @JavascriptInterface
    public void pickFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            activity.startActivityForResult(i, REQ_FOLDER);
        } catch (Exception e) {
            emit("toast", obj("message", "Folder picker unavailable — type a path instead"));
        }
    }

    // ---------------------------------------------------------------- storage

    @JavascriptInterface
    public void pickMinecraftFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            activity.startActivityForResult(i, REQ_MC_FOLDER);
        } catch (Exception e) {
            emit("toast", obj("message", "Folder picker unavailable — type a path instead"));
        }
    }

    @JavascriptInterface
    public void pickMinecraftZip() {
        ui.post(new Runnable() {
            @Override public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "application/zip", "application/java-archive", "application/x-zip-compressed",
                        "application/octet-stream", "application/x-mmcworld", "application/x-mcpack"});
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    activity.startActivityForResult(i, REQ_MC_ZIP);
                } catch (Exception e) {
                    emit("toast", obj("message", "No file picker available"));
                }
            }
        });
    }

    /** Scans a folder or archive for AI model + Minecraft content and emits "minecraftScan". */
    @JavascriptInterface
    public void minecraftScan(final String path) {
        pool.execute(new Runnable() {
            @Override public void run() {
                emit("toast", obj("message", "Reading source…"));
                JSONObject r = MinecraftScan.scan(path);
                emit("minecraftScan", r);
            }
        });
    }

    @JavascriptInterface
    public boolean isStorageGranted() { return storageGranted(); }

    public boolean storageGranted() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    if (Environment.isExternalStorageManager()) return true;
                } catch (Throwable ignored) {}
            }
            File w = Settings.workspaceDir(c);
            if (!w.exists() && !w.mkdirs()) return false;
            File probe = new File(w, ".venom_write_test");
            FileOutputStream fo = new FileOutputStream(probe);
            fo.write(1);
            fo.close();
            probe.delete();
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    @JavascriptInterface
    public void requestStorage() {
        storagePending = true;
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 30) {
                        Intent i;
                        try {
                            i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + c.getPackageName()));
                        } catch (Exception e) {
                            i = new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                        }
                        activity.startActivity(i);
                    }
                    if (Build.VERSION.SDK_INT >= 33) {
                        // Android 13+: broad file access comes from "All files access".
                        // Also ask for notifications so the foreground service stays visible.
                        List<String> perms = new ArrayList<>();
                        if (activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                            perms.add(android.Manifest.permission.POST_NOTIFICATIONS);
                        if (c.getApplicationInfo().targetSdkVersion <= 29) {
                            if (activity.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                                perms.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
                            if (activity.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                                perms.add(android.Manifest.permission.READ_EXTERNAL_STORAGE);
                        }
                        if (!perms.isEmpty()) activity.requestPermissions(perms.toArray(new String[0]), REQ_PERM);
                    } else if (Build.VERSION.SDK_INT >= 23) {
                        List<String> perms = new ArrayList<>();
                        if (activity.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                            perms.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
                        if (activity.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                            perms.add(android.Manifest.permission.READ_EXTERNAL_STORAGE);
                        if (!perms.isEmpty()) activity.requestPermissions(perms.toArray(new String[0]), REQ_PERM);
                    }
                } catch (Exception e) {
                    emit("toast", obj("message", "Could not open permission settings"));
                }
                ui.postDelayed(new Runnable() {
                    @Override public void run() {
                        boolean g = storageGranted();
                        emit("permission", obj("granted", g));
                        storagePending = false;
                    }
                }, 1800);
            }
        });
    }

    @JavascriptInterface
    public void openAllFilesSettings() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i;
                    try {
                        i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + c.getPackageName()));
                    } catch (Exception e) {
                        i = new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                    }
                    activity.startActivity(i);
                } catch (Exception e) {
                    emit("toast", obj("message", "All files access is not available on this Android version"));
                }
            }
        });
    }

    public void onResume() {
        if (storagePending) {
            boolean g = storageGranted();
            emit("permission", obj("granted", g));
            storagePending = false;
        }
        // Sync focus banner if service notification exited focus.
        if (!VenomService.isFocusMode() && focusMode) {
            focusMode = false;
            releaseFocusLocks();
            restoreDnd();
            emit("focusChanged", obj("on", false));
        }
        try { emit("resumed", obj("overlay", hasOverlayPermission())); } catch (Throwable ignored) {}
        try {
            if (MonitorHudService.isEnabled(c) && hasOverlayPermission()) MonitorHudService.start(c);
        } catch (Throwable ignored) {}
    }

    // ---------------------------------------------------------------- device monitor

    /** Live local CPU / GPU / RAM / battery / network snapshot. */
    @JavascriptInterface
    public String monitorSnapshot() {
        return DeviceStats.sample(c).toString();
    }

    @JavascriptInterface
    public boolean isMonitorHudEnabled() {
        return MonitorHudService.isEnabled(c);
    }

    /**
     * Turn the floating performance HUD on/off. Returns false when overlay
     * permission is still needed (the settings screen is opened automatically).
     */
    @JavascriptInterface
    public boolean setMonitorHud(boolean on) {
        if (!on) {
            MonitorHudService.stop(c);
            return true;
        }
        if (!hasOverlayPermission()) {
            MonitorHudService.setEnabled(c, true);
            requestOverlayPermission();
            return false;
        }
        DeviceStats.reset();
        MonitorHudService.start(c);
        return true;
    }

    @JavascriptInterface
    public void resetMonitorStats() {
        DeviceStats.reset();
    }

    // ---------------------------------------------------------------- pickers

    @JavascriptInterface
    public void pickModelFile() {
        ui.post(new Runnable() {
            @Override public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                try {
                    activity.startActivityForResult(i, REQ_MODEL);
                } catch (Exception e) {
                    emit("toast", obj("message", "No file picker available"));
                }
            }
        });
    }

    @JavascriptInterface
    public void pickImage() {
        ui.post(new Runnable() {
            @Override public void run() {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("image/*");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    activity.startActivityForResult(i, REQ_IMAGE);
                } catch (Exception e) {
                    emit("toast", obj("message", "No gallery available"));
                }
            }
        });
    }

    @JavascriptInterface
    public void pickFile() {
        ui.post(new Runnable() {
            @Override public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    activity.startActivityForResult(i, REQ_FILE);
                } catch (Exception e) {
                    emit("toast", obj("message", "No file picker available"));
                }
            }
        });
    }

    @JavascriptInterface
    public void addPickedModel(final String uriString, final String name) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    Uri uri = pendingModelUri;
                    if (uri == null && uriString != null && !uriString.isEmpty()) uri = Uri.parse(uriString);
                    if (uri == null) throw new Exception("No file selected");
                    final String n = (name == null || name.trim().isEmpty()) ? pendingModelName : name;
                    ModelStore.Info info = ModelStore.importUri(c, uri, n, new ModelStore.Progress() {
                        @Override public void onProgress(long done, long total, String nm) {
                            emit("importProgress", obj3("done", done, "total", total, "name", nm));
                        }
                    });
                    emit("modelAdded", info.json());
                    invalidateModelCaches();
                    warmModelCaches();
                    emit("toast", obj("message", "Added " + info.name));
                } catch (Exception e) {
                    emit("importError", obj("message", e.getMessage() == null ? "Import failed" : e.getMessage()));
                }
            }
        });
    }

    @JavascriptInterface
    public void importModelPath(final String path) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    File src = new File(path);
                    if (!src.isFile()) throw new Exception("File not found");
                    ModelStore.Info info = ModelStore.importFile(c, src, new ModelStore.Progress() {
                        @Override public void onProgress(long done, long total, String nm) {
                            emit("importProgress", obj3("done", done, "total", total, "name", nm));
                        }
                    });
                    emit("modelAdded", info.json());
                    invalidateModelCaches();
                    warmModelCaches();
                } catch (Exception e) {
                    emit("importError", obj("message", e.getMessage() == null ? "Import failed" : e.getMessage()));
                }
            }
        });
    }

    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK) return;
        if (requestCode == REQ_MODEL) {
            if (data == null || data.getData() == null) return;
            Uri uri = data.getData();
            try { activity.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
            pendingModelUri = uri;
            pendingModelName = ModelStore.displayName(c, uri);
            long size = ModelStore.uriSize(c, uri);
            String fmt = ModelStore.formatOf(pendingModelName);
            emit("pickedModel", obj5("uri", uri.toString(), "name", pendingModelName, "format", fmt,
                    "size", size, "sizeText", ModelStore.human(size)));
        } else if (requestCode == REQ_IMAGE) {
            if (data == null || data.getData() == null) return;
            saveBackground(data.getData());
        } else if (requestCode == REQ_FOLDER) {
            if (data == null || data.getData() == null) return;
            String p = treePath(data.getData());
            if (p != null) emit("pickedFolder", obj("path", p));
            else emit("toast", obj("message", "Could not read that folder — type a path instead"));
        } else if (requestCode == REQ_MC_FOLDER) {
            if (data == null || data.getData() == null) return;
            String p = treePath(data.getData());
            if (p != null) emit("pickedMinecraft", obj2("path", p, "kind", "folder"));
            else emit("toast", obj("message", "Could not read that folder — type a path instead"));
        } else if (requestCode == REQ_MC_ZIP) {
            if (data == null || data.getData() == null) return;
            final Uri uri = data.getData();
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        String name = ModelStore.displayName(c, uri);
                        if (name == null || name.trim().isEmpty()) name = "archive.zip";
                        File target = uniqueWorkspaceFile(name);
                        InputStream in = c.getContentResolver().openInputStream(uri);
                        if (in == null) throw new Exception("Could not open file");
                        FileOutputStream fo = new FileOutputStream(target);
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                        in.close();
                        fo.close();
                        emit("pickedMinecraft", obj3("path", target.getAbsolutePath(), "kind", "zip",
                                "name", target.getName()));
                    } catch (Exception e) {
                        emit("toast", obj("message", "Could not open archive: " + e.getMessage()));
                    }
                }
            });
        } else if (requestCode == REQ_WIFEY_IMAGE) {
            if (data == null || data.getData() == null) return;
            final Uri uri = data.getData();
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        Bitmap bmp = decodeScaled(uri, 720);
                        if (bmp == null) throw new Exception("Could not decode image");
                        File dir = new File(c.getFilesDir(), "wifey_img");
                        if (!dir.exists()) dir.mkdirs();
                        File out = new File(dir, "wifey_" + System.currentTimeMillis() + ".jpg");
                        FileOutputStream fo = new FileOutputStream(out);
                        bmp.compress(Bitmap.CompressFormat.JPEG, 92, fo);
                        fo.close();
                        bmp.recycle();
                        emit("wifeyImagePicked", obj("path", out.getAbsolutePath()));
                    } catch (Exception e) { emit("toast", obj("message", "Could not open image")); }
                }
            });
        } else if (requestCode == REQ_WIFEY_ANIM || requestCode == REQ_WIFEY_SHEET) {
            if (data == null || data.getData() == null) return;
            final Uri uri = data.getData();
            final boolean sheet = requestCode == REQ_WIFEY_SHEET;
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        File out = copyWifeyAsset(uri);
                        JSONObject opts = new JSONObject();
                        opts.put("kind", sheet ? "sheet" : "file");
                        if (sheet) { opts.put("cols", 4); opts.put("rows", 4); opts.put("fps", 8); }
                        emitWifeyAsset(out, sheet ? "sheet" : "file", opts.toString(), null);
                    } catch (Exception e) {
                        emit("toast", obj("message", e.getMessage() == null ? "Could not open animation" : e.getMessage()));
                    }
                }
            });
        } else if (requestCode == REQ_WIFEY_FOLDER) {
            if (data == null || data.getData() == null) return;
            final String path = treePath(data.getData());
            if (path == null) { emit("toast", obj("message", "Could not read that folder")); return; }
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        JSONObject opts = new JSONObject();
                        opts.put("kind", "sequence");
                        opts.put("fps", 8);
                        emitWifeyAsset(new File(path), "sequence", opts.toString(), null);
                    } catch (Exception e) {
                        emit("toast", obj("message", "Could not read animation frames"));
                    }
                }
            });
        } else if (requestCode == REQ_CHAT_IMAGE) {
            if (data == null || data.getData() == null) return;
            final Uri uri = data.getData();
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        Bitmap bmp = decodeScaled(uri, 1280);
                        if (bmp == null) throw new Exception("Could not decode image");
                        ByteArrayOutputStream bo = new ByteArrayOutputStream();
                        bmp.compress(Bitmap.CompressFormat.JPEG, 85, bo);
                        bmp.recycle();
                        JSONObject o = new JSONObject();
                        o.put("kind", "image");
                        o.put("name", ModelStore.displayName(c, uri));
                        o.put("dataUrl", "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP));
                        emit("chatAttachment", o);
                    } catch (Exception e) { emit("toast", obj("message", "Could not attach image")); }
                }
            });
        } else if (requestCode == REQ_CHAT_DOC) {
            if (data == null || data.getData() == null) return;
            final Uri uri = data.getData();
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        String name = ModelStore.displayName(c, uri);
                        File dir = new File(Settings.workspaceDir(c), "attachments");
                        if (!dir.exists()) dir.mkdirs();
                        File target = new File(dir, name);
                        int n = 2;
                        while (target.exists()) { target = new File(dir, "(" + n + ")_" + name); n++; }
                        InputStream in = c.getContentResolver().openInputStream(uri);
                        FileOutputStream fo = new FileOutputStream(target);
                        byte[] buf = new byte[65536]; int k;
                        while ((k = in.read(buf)) > 0) fo.write(buf, 0, k);
                        in.close(); fo.close();
                        emitAttachmentFile(target);
                    } catch (Exception e) { emit("toast", obj("message", "Could not attach file")); }
                }
            });
        } else if (requestCode == REQ_TAKE_PHOTO) {
            if (data == null || data.getExtras() == null) return;
            Object raw = data.getExtras().get("data");
            if (!(raw instanceof Bitmap)) return;
            try {
                Bitmap bmp = (Bitmap) raw;
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, bo);
                JSONObject o = new JSONObject();
                o.put("kind", "image");
                o.put("name", "camera-photo.jpg");
                o.put("dataUrl", "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP));
                emit("chatAttachment", o);
            } catch (Exception ignored) {}
        } else if (requestCode == REQ_FILE) {
            if (data == null || data.getData() == null) return;
            final Uri uri = data.getData();
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        String name = ModelStore.displayName(c, uri);
                        File target = uniqueWorkspaceFile(name);
                        InputStream in = c.getContentResolver().openInputStream(uri);
                        if (in == null) throw new Exception("Could not open file");
                        FileOutputStream fo = new FileOutputStream(target);
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                        in.close(); fo.close();
                        emit("pickedFile", obj3("path", target.getAbsolutePath(), "name", target.getName(), "size", target.length()));
                    } catch (Exception e) {
                        emit("toast", obj("message", "Could not open file: " + e.getMessage()));
                    }
                }
            });
        }
    }

    private void emitAttachmentFile(File f) {
        try {
            JSONObject o = new JSONObject();
            o.put("kind", "file");
            o.put("name", f.getName());
            o.put("path", f.getAbsolutePath());
            o.put("size", f.length());
            if (f.length() <= 200 * 1024) {
                FileInputStream fi = new FileInputStream(f);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[65536]; int n;
                while ((n = fi.read(b)) > 0) bo.write(b, 0, n);
                fi.close();
                String text = new String(bo.toByteArray(), "UTF-8");
                boolean binary = text.indexOf('\0') >= 0;
                o.put("text", binary ? "" : text);
                o.put("binary", binary);
            } else {
                o.put("text", "");
                o.put("binary", true);
            }
            emit("chatAttachment", o);
        } catch (Exception e) {
            emit("toast", obj("message", "Could not attach file"));
        }
    }

    private File uniqueWorkspaceFile(String name) {
        File dir = Settings.workspaceDir(c);
        if (!dir.exists()) dir.mkdirs();
        name = ModelStore.sanitize(name);
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
        int i = 2;
        while (f.exists()) { f = new File(dir, base + " (" + i + ")" + ext); i++; }
        return f;
    }

    private String treePath(Uri uri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(uri);
            if (docId == null) return null;
            int colon = docId.indexOf(':');
            if (colon < 0) return null;
            String type = docId.substring(0, colon);
            String rel = docId.substring(colon + 1);
            String root;
            if (type.equalsIgnoreCase("primary")) root = Environment.getExternalStorageDirectory().getAbsolutePath();
            else if (type.equalsIgnoreCase("home")) root = Environment.getExternalStorageDirectory().getAbsolutePath() + "/Documents";
            else root = "/storage/" + type;
            return rel.isEmpty() ? root : root + "/" + rel;
        } catch (Exception e) {
            return null;
        }
    }

    @JavascriptInterface
    public void pickChatImage() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.setType("image/*");
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    activity.startActivityForResult(i, REQ_CHAT_IMAGE);
                } catch (Exception e) { emit("toast", obj("message", "No gallery available")); }
            }
        });
    }

    @JavascriptInterface
    public void pickWifeyImage() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.setType("image/*");
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    activity.startActivityForResult(i, REQ_WIFEY_IMAGE);
                } catch (Exception e) { emit("toast", obj("message", "No gallery available")); }
            }
        });
    }

    @JavascriptInterface
    public void pickWifeyAnimation() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                            "image/gif", "image/webp", "image/png", "image/jpeg", "image/apng", "image/*"});
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    activity.startActivityForResult(i, REQ_WIFEY_ANIM);
                } catch (Exception e) { emit("toast", obj("message", "No file picker available")); }
            }
        });
    }

    @JavascriptInterface
    public void pickWifeySheet() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("image/*");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    activity.startActivityForResult(i, REQ_WIFEY_SHEET);
                } catch (Exception e) { emit("toast", obj("message", "No gallery available")); }
            }
        });
    }

    @JavascriptInterface
    public void pickWifeyFolder() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    activity.startActivityForResult(i, REQ_WIFEY_FOLDER);
                } catch (Exception e) { emit("toast", obj("message", "No folder picker available")); }
            }
        });
    }

    /** Re-read a chosen animation after the user edits sheet columns/rows/fps. */
    @JavascriptInterface
    public void probeWifeyAsset(final String path, final String optionsJson, final String token) {
        if (path == null || path.trim().isEmpty()) return;
        final String opts = optionsJson == null || optionsJson.trim().isEmpty() ? "{}" : optionsJson;
        pool.execute(new Runnable() {
            @Override public void run() {
                String mode = "file";
                try { mode = new JSONObject(opts).optString("kind", "file"); } catch (Throwable ignored) {}
                if ("auto".equals(mode) || mode.isEmpty()) mode = "file";
                emitWifeyAsset(new File(path), mode, opts, token);
            }
        });
    }

    private File copyWifeyAsset(Uri uri) throws Exception {
        String name = ModelStore.displayName(c, uri);
        if (name == null || name.trim().isEmpty()) name = "animation";
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[^A-Za-z0-9._ -]", "_").trim();
        if (name.isEmpty()) name = "animation";
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        File dir = new File(c.getFilesDir(), "wifey_assets");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, stem + "_" + System.currentTimeMillis() + ext);
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("Could not open that file");
        FileOutputStream fo = new FileOutputStream(out);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
        try { in.close(); } catch (Throwable ignored) {}
        try { fo.close(); } catch (Throwable ignored) {}
        return out;
    }

    private File saveWifeyPreview(long handle, int w, int h) {
        if (handle == 0 || w <= 0 || h <= 0) return null;
        try {
            byte[] rgba = RustCore.wifeyAssetFrame(handle, 0);
            if (rgba == null || rgba.length < w * h * 4) return null;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(rgba));
            File dir = new File(c.getFilesDir(), "wifey_assets");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "preview_" + System.currentTimeMillis() + ".png");
            FileOutputStream fo = new FileOutputStream(out);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fo);
            try { fo.close(); } catch (Throwable ignored) {}
            bmp.recycle();
            return out;
        } catch (Throwable e) {
            return null;
        }
    }

    private void emitWifeyAsset(File file, String mode, String optionsJson, String token) {
        JSONObject info = null;
        long handle = 0;
        try {
            String raw = RustCore.wifeyAssetInfo(file.getAbsolutePath(), optionsJson);
            info = new JSONObject(raw == null ? "{}" : raw);
            if (!info.optBoolean("ok", false)) {
                String msg = info.optString("error", "Could not read that animation");
                if (token == null) emit("toast", obj("message", msg));
                else emit("wifeyAssetProbe", obj3("token", token, "ok", false, "error", msg));
                return;
            }
            handle = info.optLong("handle", 0);
            File prev = saveWifeyPreview(handle, info.optInt("width", 0), info.optInt("height", 0));
            info.remove("handle");
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("path", file.getAbsolutePath());
            out.put("mode", mode);
            out.put("preview", prev == null ? "" : prev.getAbsolutePath());
            out.put("info", info);
            try { out.put("options", new JSONObject(optionsJson)); } catch (Throwable ignored) {}
            if (token != null) out.put("token", token);
            emit(token == null ? "wifeyAssetPicked" : "wifeyAssetProbe", out);
        } catch (Throwable e) {
            String msg = e.getMessage() == null ? "Could not read that animation" : e.getMessage();
            if (token == null) emit("toast", obj("message", msg));
            else emit("wifeyAssetProbe", obj3("token", token, "ok", false, "error", msg));
        } finally {
            if (handle != 0) RustCore.wifeyAssetClose(handle);
        }
    }

    @JavascriptInterface
    public void pickChatDocument() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    activity.startActivityForResult(i, REQ_CHAT_DOC);
                } catch (Exception e) { emit("toast", obj("message", "No file picker available")); }
            }
        });
    }

    @JavascriptInterface
    public void takeChatPhoto() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                    activity.startActivityForResult(i, REQ_TAKE_PHOTO);
                } catch (Exception e) { emit("toast", obj("message", "No camera app available")); }
            }
        });
    }

    /** Attach a file already in the workspace (the "From Files" option). */
    @JavascriptInterface
    public void attachFilePath(final String path) {
        pool.execute(new Runnable() {
            @Override public void run() { emitAttachmentFile(new File(path)); }
        });
    }

    // ---------------------------------------------------------------- background image

    private void saveBackground(final Uri uri) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    Bitmap bmp = decodeScaled(uri, 1800);
                    if (bmp == null) throw new Exception("Could not decode image");
                    File out = Settings.background(c);
                    FileOutputStream fo = new FileOutputStream(out);
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, fo);
                    fo.close();
                    bmp.recycle();
                    Settings.patch(c, "bgImage", out.getAbsolutePath());
                    String data = backgroundData();
                    JSONObject bg = new JSONObject(); try { bg.put("dataUrl", data); bg.put("path", out.getAbsolutePath()); } catch (Exception ignored) {}
                    emit("background", bg);
                    emit("toast", obj("message", "Background updated"));
                } catch (Exception e) {
                    emit("toast", obj("message", "Could not set background: " + e.getMessage()));
                }
            }
        });
    }

    private Bitmap decodeScaled(Uri uri, int max) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        InputStream in = c.getContentResolver().openInputStream(uri);
        BitmapFactory.decodeStream(in, null, o);
        if (in != null) in.close();
        int scale = 1;
        while (o.outWidth / scale > max || o.outHeight / scale > max) scale *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = scale;
        in = c.getContentResolver().openInputStream(uri);
        Bitmap bmp = BitmapFactory.decodeStream(in, null, o2);
        if (in != null) in.close();
        if (bmp == null) return null;
        try {
            InputStream ex = c.getContentResolver().openInputStream(uri);
            ExifInterface ei = new ExifInterface(ex);
            int ori = ei.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            ex.close();
            Matrix m = new Matrix();
            if (ori == ExifInterface.ORIENTATION_ROTATE_90) m.postRotate(90);
            else if (ori == ExifInterface.ORIENTATION_ROTATE_180) m.postRotate(180);
            else if (ori == ExifInterface.ORIENTATION_ROTATE_270) m.postRotate(270);
            if (!m.isIdentity()) {
                Bitmap r = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (r != bmp) bmp.recycle();
                bmp = r;
            }
        } catch (Throwable ignored) {}
        return bmp;
    }

    @JavascriptInterface
    public String getBackground() {
        return backgroundData();
    }

    private String backgroundData() {
        try {
            File f = Settings.background(c);
            if (!f.isFile()) return "";
            long mt = f.lastModified();
            String cached = bgDataCache;
            if (cached != null && bgDataCacheMtime == mt) return cached;
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            String data = "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
            bgDataCache = data;
            bgDataCacheMtime = mt;
            return data;
        } catch (Exception e) {
            return "";
        }
    }

    @JavascriptInterface
    public void clearBackground() {
        try {
            File f = Settings.background(c);
            if (f.exists()) f.delete();
            bgDataCache = null;
            bgDataCacheMtime = 0;
            Settings.patch(c, "bgImage", "");
            JSONObject bg = new JSONObject(); try { bg.put("dataUrl", ""); bg.put("path", ""); } catch (Exception ignored) {}
            emit("background", bg);
        } catch (Exception ignored) {}
    }

    // ---------------------------------------------------------------- models
    // Heavy folder scans (ModelStore.list / ImageClient.models / ImageClient.gallery)
    // are cached for a short TTL so the Models screen and the Image Studio do not
    // each trigger a full re-scan (which froze the UI for many seconds).

    private static final long LIST_TTL_MS = 300000;

    private volatile String modelListCache = null;
    private volatile long modelListCacheTime = 0;
    private volatile String imageModelListCache = null;
    private volatile long imageModelListCacheTime = 0;
    private volatile String imageGalleryCache = null;
    private volatile long imageGalleryCacheTime = 0;
    private final java.util.concurrent.atomic.AtomicBoolean warmRunning =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** Scan model folders and GGUF headers on a worker thread, then push the
     *  result. Callers on the WebView thread only ever read the cache. */
    private void warmModelCaches() {
        if (!warmRunning.compareAndSet(false, true)) return;
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    long t0 = System.currentTimeMillis();
                    JSONArray a = ModelStore.json(ModelStore.list(c));
                    long t1 = System.currentTimeMillis();
                    modelListCache = a.toString();
                    modelListCacheTime = System.currentTimeMillis();
                    String img = ImageClient.models(c).toString();
                    long t2 = System.currentTimeMillis();
                    imageModelListCache = img;
                    imageModelListCacheTime = System.currentTimeMillis();
                    try { android.util.Log.i("VenomStudio", "model scan: list=" + (t1 - t0) + "ms image=" + (t2 - t1) + "ms models=" + a.length()); } catch (Throwable ignored) {}
                    emit("modelsChanged", obj("models", a));
                } catch (Exception ignored) {
                } finally {
                    warmRunning.set(false);
                }
            }
        });
    }

    /** Non-blocking: returns the cached list (possibly empty) and refreshes in
     *  the background when stale, so shared-storage scans never block the UI. */
    private JSONArray cachedModelListObj() {
        long now = System.currentTimeMillis();
        if (modelListCache != null && now - modelListCacheTime < LIST_TTL_MS) {
            try { return new JSONArray(modelListCache); } catch (Exception ignored) { }
            return new JSONArray();
        }
        warmModelCaches();
        if (modelListCache != null) {
            try { return new JSONArray(modelListCache); } catch (Exception ignored) { }
        }
        return new JSONArray();
    }

    private String cachedModelList() {
        return cachedModelListObj().toString();
    }

    /** Non-blocking: same contract as cachedModelListObj(). */
    private String cachedImageModels() {
        long now = System.currentTimeMillis();
        if (imageModelListCache != null && now - imageModelListCacheTime < LIST_TTL_MS) {
            return imageModelListCache;
        }
        warmModelCaches();
        return imageModelListCache == null ? "[]" : imageModelListCache;
    }

    private String cachedImageGallery() {
        long now = System.currentTimeMillis();
        if (imageGalleryCache != null && now - imageGalleryCacheTime < LIST_TTL_MS) return imageGalleryCache;
        String s;
        try { s = ImageClient.gallery(c).toString(); } catch (Exception e) { return "[]"; }
        imageGalleryCache = s;
        imageGalleryCacheTime = now;
        return s;
    }

    /** Drop every cached file list after the set of models changes. */
    private void invalidateModelCaches() {
        ModelStore.invalidate();
        modelListCache = null;
        modelListCacheTime = 0;
        imageModelListCache = null;
        imageModelListCacheTime = 0;
        invalidateImageGalleryCache();
    }

    /** Force the next imageGallery() call to rescan the Images folder. */
    private void invalidateImageGalleryCache() {
        imageGalleryCache = null;
        imageGalleryCacheTime = 0;
    }

    @JavascriptInterface
    public String listModels() {
        return cachedModelList();
    }

    @JavascriptInterface
    public void refreshModels() {
        pool.execute(new Runnable() {
            @Override public void run() {
                invalidateModelCaches();
                warmModelCaches();
            }
        });
    }

    @JavascriptInterface
    public void deleteModel(String path) {
        try {
            File f = new File(path);
            if (LlamaServer.loadedPath().equals(f.getAbsolutePath())) LlamaServer.stop(c);
            if (LiteRTClient.loadedPath().equals(f.getAbsolutePath())) LiteRTClient.unload();
            if (f.isFile() && f.delete()) {
                invalidateModelCaches();
                warmModelCaches();
                emit("toast", obj("message", "Deleted " + f.getName()));
            } else {
                emit("toast", obj("message", "Could not delete model"));
            }
        } catch (Exception e) {
            emit("toast", obj("message", "Delete failed: " + e.getMessage()));
        }
    }

    @JavascriptInterface
    public void loadModel(final String path, final int ctx, final int threads) {
        if (loadingModel) {
            emit("modelError", obj("message", "A model is already loading"));
            return;
        }
        final File f = new File(path);
        if (!f.isFile()) {
            emit("modelError", obj("message", "Model file not found"));
            return;
        }
        final String fmt = ModelStore.formatOf(f.getName());
        if ("Projector".equals(fmt)) {
            emit("modelError", obj("message", f.getName() + " is a vision projector (mmproj), not a chat model. "
                    + "Download its matching vision model (SmolVLM / Qwen2.5-VL) and load that — the projector is picked up automatically."));
            return;
        }
        loadingModel = true;
        emit("modelLoad", obj3("status", "Starting " + fmt + " engine…", "percent", 1, "name", f.getName()));
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    boolean ok = false;
                    String error = "";
                    long ms = 0;
                    // Never keep both engines resident: a GGUF + a LiteRT model together
                    // can exhaust memory and get the app killed.
                    if ("GGUF".equals(fmt)) {
                        LiteRTClient.unload();
                        LlamaServer.Result r = LlamaServer.start(c, f.getAbsolutePath(), ctx, threads, new LlamaServer.Progress() {
                            @Override public void onProgress(String message, int percent) {
                                emit("modelLoad", obj3("status", message, "percent", percent, "name", f.getName()));
                            }
                        });
                        ok = r.ok; error = r.error; ms = r.loadMs;
                    } else {
                        LlamaServer.stop(c);
                        LiteRTClient.Result r = LiteRTClient.load(c, f.getAbsolutePath(), ctx, threads);
                        ok = r.ok; error = r.error; ms = r.loadMs;
                    }
                    if (ok) {
                        Settings.patch(c, "modelPath", f.getAbsolutePath());
                        Settings.patch(c, "ctx", ctx);
                        Settings.patch(c, "threads", threads);
                        JSONObject loaded = obj5("path", f.getAbsolutePath(), "name", f.getName(),
                                "loadMs", ms, "ctx", ctx, "threads", threads);
                        try { loaded.put("runtime", "GGUF".equals(fmt) ? "GGUF" : "LiteRT"); } catch (Exception ignored) {}
                        try { loaded.put("vision", "GGUF".equals(fmt) && LlamaServer.hasVision()); } catch (Exception ignored) {}
                        emit("modelLoaded", loaded);
                    } else {
                        emit("modelError", obj("message", error));
                    }
                } catch (Exception e) {
                    emit("modelError", obj("message", e.getMessage() == null ? "Load failed" : e.getMessage()));
                } finally {
                    loadingModel = false;
                }
            }
        });
    }

    @JavascriptInterface
    public void unloadModel() {
        pool.execute(new Runnable() {
            @Override public void run() {
                LlamaServer.stop(c);
                LiteRTClient.unload();
                Settings.patch(c, "modelPath", "");
                emit("modelUnloaded");
            }
        });
    }

    @JavascriptInterface
    public String serverStatus() { return serverJson().toString(); }

    private JSONObject serverJson() {
        JSONObject o = new JSONObject();
        try {
            boolean llama = LlamaServer.running();
            boolean litert = LiteRTClient.running();
            o.put("running", llama || litert);
            o.put("runtime", litert ? "LiteRT" : (llama ? "GGUF" : ""));
            o.put("name", litert ? LiteRTClient.loadedName() : LlamaServer.loadedName());
            o.put("path", litert ? LiteRTClient.loadedPath() : LlamaServer.loadedPath());
            o.put("vision", llama && LlamaServer.hasVision());
            o.put("ctx", llama ? LlamaServer.loadedCtx() : 2048);
        } catch (Exception ignored) {}
        return o;
    }

    // ---------------------------------------------------------------- chat

    @JavascriptInterface
    public void chat(String json) {
        final boolean litert = LiteRTClient.running();
        if (!LlamaServer.running() && !litert) {
            emit("chatError", obj("message", "Load a model first — open Models and tap Load."));
            return;
        }
        try {
            final JSONObject req = new JSONObject(json);
            final JSONArray attachedImages = req.optJSONArray("images");
            final boolean hasImages = attachedImages != null && attachedImages.length() > 0;
            if (!litert && hasImages && !LlamaServer.hasVision()) {
                JSONArray msgs = req.optJSONArray("messages");
                if (msgs != null && msgs.length() > 0) {
                    JSONObject last = msgs.optJSONObject(msgs.length() - 1);
                    if (last != null) last.put("content", last.optString("content", "")
                            + "\n[Attached image — this GGUF model is text-only (no vision projector). "
                            + "Load a vision model such as SmolVLM-500M or Qwen2.5-VL-3B to let the AI see images.]");
                }
            }
            JSONObject gen = new JSONObject(); try { gen.put("model", S_or(req)); } catch (Exception ignored) {}
            emit("generationStart", gen);
            ChatClient.Listener listener = new ChatClient.Listener() {
                @Override public void onToken(String token) { emit("chatToken", obj("text", token)); }
                @Override public void onStats(JSONObject stats) { emit("chatStats", stats); }
                @Override public void onDone(JSONObject stats) {
                    activity.setKeepAwake(false);
                    emit("generationDone");
                    emit("chatDone", stats);
                }
                @Override public void onError(String message) {
                    activity.setKeepAwake(false);
                    emit("generationDone");
                    emit("chatError", obj("message", message));
                }
            };
            activity.setKeepAwake(true);
            if (litert) LiteRTClient.generate(req, listener); else ChatClient.generate(req, listener);
        } catch (Exception e) {
            activity.setKeepAwake(false);
            emit("chatError", obj("message", "Bad request: " + e.getMessage()));
        }
    }

    @JavascriptInterface
    public void stopChat() {
        if (LiteRTClient.running()) LiteRTClient.stop(); else ChatClient.stop();
        activity.setKeepAwake(false);
        emit("chatStopping");
    }

    @JavascriptInterface
    public void benchmark() {
        final boolean litert = LiteRTClient.running();
        if (!LlamaServer.running() && !litert) {
            emit("benchmarkError", obj("message", "Load a model first"));
            return;
        }
        if (LiteRTClient.running()) LiteRTClient.stop(); else ChatClient.stop();
        try {
            JSONObject req = new JSONObject();
            req.put("messages", new JSONArray().put(new JSONObject().put("role", "user")
                    .put("content", "Write a short Python function that returns the sum of two numbers. Include a one-line docstring.")));
            req.put("temp", 0.2);
            req.put("topP", 0.9);
            req.put("maxTokens", 120);
            req.put("template", Settings.load(c).optString("template", "auto"));
            req.put("systemPrompt", "You are a concise coding assistant.");
            req.put("model", litert ? LiteRTClient.loadedName() : LlamaServer.loadedName());
            ChatClient.Listener benchListener = new ChatClient.Listener() {
                @Override public void onToken(String token) {}
                @Override public void onStats(JSONObject stats) {}
                @Override public void onDone(JSONObject stats) {
                    try {
                        JSONObject d = deviceJson();
                        stats.put("ramTotalMb", d.optLong("ramTotalMb"));
                        stats.put("ramAvailMb", d.optLong("ramAvailMb"));
                        stats.put("ramUsedMb", d.optLong("ramTotalMb") - d.optLong("ramAvailMb"));
                        emit("benchmarkResult", stats);
                    } catch (Exception e) {
                        emit("benchmarkResult", stats);
                    }
                }
                @Override public void onError(String message) { emit("benchmarkError", obj("message", message)); }
            };
            if (litert) LiteRTClient.generate(req, benchListener); else ChatClient.generate(req, benchListener);
        } catch (Exception e) {
            emit("benchmarkError", obj("message", e.getMessage()));
        }
    }

    private String S_or(JSONObject req) {
        return req.optString("model", LlamaServer.loadedName().isEmpty() ? LiteRTClient.loadedName() : LlamaServer.loadedName());
    }

    // ---------------------------------------------------------------- images

    @JavascriptInterface
    public String imageModels() {
        return cachedImageModels();
    }

    @JavascriptInterface
    public String imageGallery() {
        return cachedImageGallery();
    }

    @JavascriptInterface
    public boolean imageRuntimeReady() {
        return Engine.imageInstalled(c);
    }

    @JavascriptInterface
    public boolean modelScanRunning() {
        return warmRunning.get();
    }

    @JavascriptInterface
    public String imageData(String path) {
        try {
            File f = new File(path);
            File dir = ImageClient.imagesDir(c);
            if (!f.isFile() || !f.getCanonicalPath().startsWith(dir.getCanonicalPath())) return "";
            return ImageClient.pngDataUrl(f);
        } catch (Throwable e) {
            return "";
        }
    }

    @JavascriptInterface
    public void generateImage(String json) {
        try {
            JSONObject req = new JSONObject(json);
            // refresh thermal status for the guard
            readThermalStatus();
            // Preflight storage guard (UI also checks, but enforce here too)
            long freeStorage = ImageClient.storageFreeBytes(c);
            if (freeStorage < 500L * 1024L * 1024L) {
                emit("imageError", obj("message", "Not enough storage (" + ModelStore.human(freeStorage) + " free). Need at least 500 MB free."));
                return;
            }
            emit("imageStart", obj("model", req.optString("model", "")));
            final java.util.concurrent.atomic.AtomicBoolean gpuFallbackNotified = new java.util.concurrent.atomic.AtomicBoolean(false);
            ImageClient.generate(c, req, new ImageClient.Listener() {
                @Override public void onProgress(JSONObject progress) {
                    try {
                        String msg = progress.optString("message", "");
                        String lower = msg.toLowerCase(java.util.Locale.US);
                        if ((lower.contains("cpu-only") || lower.contains("generating on cpu") || lower.contains("fallback"))
                                && !gpuFallbackNotified.getAndSet(true)) {
                            emit("toast", obj("message", msg));
                        }
                    } catch (Exception ignored) {}
                    emit("imageProgress", progress);
                }
                @Override public void onDone(JSONObject result) {
                    activity.setKeepAwake(false);
                    // The gallery cache lives for minutes; drop it before the UI
                    // handles imageDone so the new PNG appears immediately.
                    if (result.has("path")) invalidateImageGalleryCache();
                    emit("imageDone", result);
                    try { if (result.has("path")) emit("imageGalleryChanged", new JSONObject()); } catch (Exception ignored) {}
                }
                @Override public void onError(String message) {
                    activity.setKeepAwake(false);
                    String msg = message == null ? "Image generation failed" : message;
                    if (msg.toLowerCase(java.util.Locale.US).contains("out of memory") || msg.contains("OOM")) {
                        try { System.gc(); } catch (Exception ignored) {}
                    }
                    emit("imageError", obj("message", msg));
                }
            });
            activity.setKeepAwake(true);
        } catch (Exception e) {
            emit("imageError", obj("message", "Bad image request: " + e.getMessage()));
        }
    }

    @JavascriptInterface
    public void cancelImage() {
        ImageClient.cancel();
        activity.setKeepAwake(false);
    }

    @JavascriptInterface
    public boolean deleteImage(String path) {
        try {
            File f = new File(path);
            File dir = ImageClient.imagesDir(c);
            if (!f.isFile() || !f.getCanonicalPath().startsWith(dir.getCanonicalPath())) return false;
            boolean ok = f.delete();
            if (ok) {
                invalidateImageGalleryCache();
                emit("imageGalleryChanged", new JSONObject());
            }
            return ok;
        } catch (Throwable e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- downloads

    @JavascriptInterface
    public void startDownload(String url, String name) {
        startDownload(url, name, "");
    }

    /** kind: "image" for models added from Image Studio. */
    @JavascriptInterface
    public void startDownload(String url, String name, String kind) {
        try {
            boolean cache = ModelStore.isCacheFile(name);
            String clean = ModelStore.sanitize(name);
            boolean exists = ModelStore.existingTarget(c, clean) != null;
            Downloader.Task active = Downloader.findActive(clean, url);
            boolean activeSame = active != null;
            String reason = RustCore.downloadBlockReason(cache, exists, activeSame, null);
            if (reason == null) { // Java fallback
                reason = cache ? "cache" : exists ? "exists" : activeSame ? "active" : "ok";
            }
            if ("cache".equals(reason)) {
                emit("toast", obj("message", "Engine cache files are not models"));
                return;
            }
            if ("exists".equals(reason)) {
                emit("toast", obj("message", "Already downloaded: " + clean + " — find it in Models / Image Studio"));
                return;
            }
            if ("active".equals(reason)) {
                emit("toast", obj("message", "Already downloading: " + clean));
                return;
            }
            final String id = "dl_" + System.currentTimeMillis() + "_" + Math.abs(url.hashCode() % 9999);
            VenomService.start(c);
            Downloader.start(c, id, url, clean, kind);
        } catch (Exception e) {
            emit("toast", obj("message", "Download failed: " + e.getMessage()));
        }
    }

    @JavascriptInterface
    public void pauseDownload(String id) { Downloader.pause(id); }

    @JavascriptInterface
    public void resumeDownload(String id) {
        VenomService.start(c);
        Downloader.resume(c, id);
    }

    @JavascriptInterface
    public void cancelDownload(String id) { Downloader.cancel(c, id); }

    @JavascriptInterface
    public void removeDownload(String id) { Downloader.remove(c, id); }

    @JavascriptInterface
    public String downloads() { return Downloader.list().toString(); }

    // ---------------------------------------------------------------- hugging face

    @JavascriptInterface
    public void hfSearch(final String query) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String q = URLEncoder.encode(query == null ? "" : query, "UTF-8");
                    String api = "https://huggingface.co/api/models?search=" + q
                            + "&limit=30&sort=downloads&direction=-1&full=false";
                    String json = httpGet(api);
                    JSONArray modelObjs = hfParseSearchModels(json);
                    hfEmitSearchResults(query, modelObjs, false);
                } catch (Exception e) {
                    emit("hfError", obj("message", "Hugging Face search failed: " + e.getMessage()));
                }
            }
        });
    }

    @JavascriptInterface
    public void hfFiles(final String modelId) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String api = "https://huggingface.co/api/models/" + modelId + "?blobs=true";
                    String json = httpGet(api);
                    JSONArray fileObjs = hfParseFilesForModel(json, modelId);
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < fileObjs.length(); i++) {
                        JSONObject f = fileObjs.optJSONObject(i);
                        if (f == null) continue;
                        out.put(hfFileToResult(f.optString("filename"), f.optLong("size", 0), f.optString("download_url"), f.optString("format"), modelId));
                    }
                    boolean gated = hfGated(json);
                    JSONObject res = new JSONObject();
                    try { res.put("modelId", modelId); res.put("files", out); res.put("gated", gated); } catch (Exception ignored) {}
                    emit("hfFiles", res);
                } catch (Exception e) {
                    emit("hfError", obj("message", "Could not list files: " + e.getMessage()));
                }
            }
        });
    }

    /** Image-generation-only HF search: only diffusion / text-to-image repos. */
    @JavascriptInterface
    public void hfSearchImages(final String query) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String q = URLEncoder.encode(query == null ? "" : query, "UTF-8");
                    String api = "https://huggingface.co/api/models?search=" + q
                            + "&limit=40&sort=downloads&direction=-1&full=false"
                            + "&pipeline_tag=text-to-image";
                    String json = httpGet(api);
                    JSONArray modelObjs = hfParseSearchModels(json);
                    JSONArray img = new JSONArray();
                    for (int i = 0; i < modelObjs.length(); i++) {
                        JSONObject m = modelObjs.optJSONObject(i);
                        if (m == null) continue;
                        String id = m.optString("id", "");
                        if (!isImageRepo(id, m.optString("pipeline_tag", ""), "")) continue;
                        img.put(m);
                    }
                    hfEmitSearchResults(query, img, true);
                } catch (Exception e) {
                    emit("hfError", obj("message", "Hugging Face search failed: " + e.getMessage()));
                }
            }
        });
    }

    /** Image-generation-only HF file list: only GGUF files that look like diffusion checkpoints. */
    @JavascriptInterface
    public void hfFilesImages(final String modelId) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    String api = "https://huggingface.co/api/models/" + modelId + "?blobs=true";
                    String json = httpGet(api);
                    JSONArray fileObjs = hfParseFilesForModel(json, modelId);
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < fileObjs.length(); i++) {
                        JSONObject f = fileObjs.optJSONObject(i);
                        if (f == null) continue;
                        String name = f.optString("filename");
                        if (!"GGUF".equals(f.optString("format"))) continue;
                        if (!isImageFile(name)) continue;
                        out.put(hfFileToResult(name, f.optLong("size", 0), f.optString("download_url"), "GGUF", modelId));
                    }
                    boolean gated = hfGated(json);
                    JSONObject res = new JSONObject();
                    try { res.put("modelId", modelId); res.put("files", out); res.put("gated", gated); res.put("imageOnly", true); } catch (Exception ignored) {}
                    emit("hfFiles", res);
                } catch (Exception e) {
                    emit("hfError", obj("message", "Could not list files: " + e.getMessage()));
                }
            }
        });
    }

    /** Parse the raw HF search JSON into model objects via Rust if available (Java fallback). */
    private JSONArray hfParseSearchModels(String json) throws JSONException {
        if (RustCore.rustHfAvailable()) {
            try {
                String r = RustCore.hfParseSearch(json);
                if (r != null && r.startsWith("[")) {
                    Log.i("VenomStudio", "HF parse via Rust");
                    return new JSONArray(r);
                }
                Log.i("VenomStudio", "HF parse via Java fallback");
            } catch (Throwable t) {
                Log.i("VenomStudio", "HF parse via Java fallback");
            }
        } else {
            Log.i("VenomStudio", "HF parse via Java fallback");
        }
        JSONArray arr = new JSONArray(json);
        JSONArray out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.optJSONObject(i);
            if (m == null) continue;
            JSONObject o = new JSONObject();
            o.put("id", m.optString("id", ""));
            o.put("downloads", m.optLong("downloads", 0));
            o.put("likes", m.optLong("likes", 0));
            o.put("gated", m.optBoolean("gated", false));
            o.put("tags", m.optJSONArray("tags"));
            o.put("pipeline_tag", m.optString("pipeline_tag", ""));
            out.put(o);
        }
        return out;
    }

    /** Build the UI-facing result object for one parsed HF model. */
    private JSONObject hfModelResult(JSONObject m) throws JSONException {
        String id = m.optString("id", "");
        JSONObject r = new JSONObject();
        r.put("id", id);
        r.put("downloads", m.optLong("downloads", 0));
        r.put("likes", m.optLong("likes", 0));
        r.put("gated", m.optBoolean("gated", false));
        r.put("url", "https://huggingface.co/" + id);
        JSONArray tags = m.optJSONArray("tags");
        StringBuilder tb = new StringBuilder();
        if (tags != null) {
            for (int j = 0; j < tags.length(); j++) {
                if (j > 0) tb.append(", ");
                tb.append(tags.optString(j, ""));
            }
        }
        r.put("tags", tb.toString());
        return r;
    }

    /** Mirror of the modelish split in the original hfSearch (gguf/tflite/litert/llama.cpp in id or tags). */
    private boolean hfModelish(JSONObject m) {
        String id = m.optString("id", "").toLowerCase(Locale.US);
        if (id.contains("gguf") || id.contains("tflite") || id.contains("litert")) return true;
        JSONArray tags = m.optJSONArray("tags");
        if (tags != null) {
            for (int j = 0; j < tags.length(); j++) {
                String t = tags.optString(j, "").toLowerCase(Locale.US);
                if (t.contains("gguf") || t.contains("tflite") || t.contains("litert") || t.contains("llama.cpp")) return true;
            }
        }
        return false;
    }

    private void hfEmitSearchResults(String query, JSONArray modelObjs, boolean imageOnly) throws JSONException {
        JSONArray out = new JSONArray();
        JSONArray loose = new JSONArray();
        for (int i = 0; i < modelObjs.length(); i++) {
            JSONObject m = modelObjs.optJSONObject(i);
            if (m == null) continue;
            JSONObject r = hfModelResult(m);
            if (imageOnly || hfModelish(m)) {
                out.put(r);
            } else {
                loose.put(r);
            }
        }
        JSONArray result = imageOnly ? out : (out.length() > 0 ? out : loose);
        JSONObject res = new JSONObject();
        try { res.put("query", query); res.put("results", result); } catch (Exception ignored) {}
        if (imageOnly) {
            try { res.put("imageOnly", true); } catch (Exception ignored) {}
        }
        emit("hfResults", res);
    }

    /** Parse the raw HF model JSON into common file objects via Rust if available (Java fallback). */
    private JSONArray hfParseFilesForModel(String json, String modelId) throws JSONException {
        if (RustCore.rustHfAvailable()) {
            try {
                String r = RustCore.hfParseFiles(json, modelId);
                if (r != null && r.startsWith("[")) {
                    Log.i("VenomStudio", "HF parse via Rust");
                    return new JSONArray(r);
                }
                Log.i("VenomStudio", "HF parse via Java fallback");
            } catch (Throwable t) {
                Log.i("VenomStudio", "HF parse via Java fallback");
            }
        } else {
            Log.i("VenomStudio", "HF parse via Java fallback");
        }
        JSONArray arr = new JSONArray();
        JSONObject m = new JSONObject(json);
        JSONArray sib = m.optJSONArray("siblings");
        if (sib != null) {
            for (int i = 0; i < sib.length(); i++) {
                JSONObject s = sib.optJSONObject(i);
                if (s == null) continue;
                String name = s.optString("rfilename", s.optString("filename", ""));
                String fmt = ModelStore.formatOf(name);
                if (fmt.equals("Unknown")) continue;
                long size = s.optLong("size", 0);
                JSONObject lfs = s.optJSONObject("lfs");
                if (lfs != null) size = lfs.optLong("size", size);
                String enc = Uri.encode(name, "/");
                JSONObject o = new JSONObject();
                o.put("filename", name);
                o.put("size", size);
                o.put("format", fmt);
                o.put("download_url", "https://huggingface.co/" + modelId + "/resolve/main/" + enc + "?download=true");
                arr.put(o);
            }
        }
        return arr;
    }

    /** Convert a parsed file object (filename/size/download_url/format) into the UI result object. */
    private JSONObject hfFileToResult(String filename, long size, String url, String format, String modelId) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("name", filename);
        o.put("format", format);
        o.put("size", size);
        o.put("sizeText", ModelStore.human(size));
        o.put("url", url);
        o.put("modelId", modelId);
        return o;
    }

    private boolean hfGated(String json) {
        try { return new JSONObject(json).optBoolean("gated", false); } catch (Exception e) { return false; }
    }

    private static boolean isImageRepo(String id, String pipelineTag, String tags) {
        boolean java = isImageRepoJava(id, pipelineTag, tags);
        return java || RustCore.isImageRepo(id, pipelineTag, tags, false);
    }

    private static boolean isImageRepoJava(String id, String pipelineTag, String tags) {
        String hay = (id + " " + pipelineTag + " " + tags).toLowerCase(Locale.US);
        if (pipelineTag != null && pipelineTag.toLowerCase(Locale.US).contains("text-to-image")) return true;
        String[] hints = {"stable-diffusion", "stable_diffusion", "sdxl", "sd1", "sd2", "sd3", "flux", "diffusion", "qwen-image", "qwen_image", "pixart", "kolors", "hidream", "z-image", "text-to-image"};
        for (String h : hints) if (hay.contains(h)) return true;
        return false;
    }

    private static boolean isImageFile(String name) {
        boolean java = isImageFileJava(name);
        return java || RustCore.isImageFile(name, false);
    }

    private static boolean isImageFileJava(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        String[] hints = {"stable-diffusion", "stable_diffusion", "sdxl", "sd1", "sd2", "sd3", "sd-v1", "sd-v2", "sd-v3", "v1-5-pruned", "v2-1", "flux", "diffusion", "qwen-image", "qwen_image", "pixart", "kolors", "hidream", "z-image", "z_image", "wan2", "dreamshaper", "realistic-vision", "juggernaut", "epicrealism"};
        for (String h : hints) if (n.contains(h)) return true;
        return false;
    }

    private String httpGet(String url) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "VenomStudio/1.0 (Android)");
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) throw new Exception("HTTP " + code);
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            if (code >= 400) throw new Exception("HTTP " + code + ": " + sb.toString().substring(0, Math.min(180, sb.length())));
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private byte[] httpBytes(String url) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "VenomStudio/1.0 (Android)");
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) throw new Exception("HTTP " + code);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            if (code >= 400) throw new Exception("HTTP " + code);
            return bo.toByteArray();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---------------------------------------------------------------- engine

    @JavascriptInterface
    public void installEngine() {
        emit("engineProgress", obj3("done", 0, "total", 1, "file", "Preparing engine…"));
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    Engine.install(c, new Engine.Progress() {
                        @Override public void onProgress(long done, long total, String file) {
                            emit("engineProgress", obj3("done", done, "total", total, "file", file));
                        }
                    });
                    emit("engineDone", obj("git", Engine.gitInstalled(c)));
                } catch (Exception e) {
                    emit("engineError", obj("message", e.getMessage() == null ? "Engine install failed" : e.getMessage()));
                }
            }
        });
    }

    @JavascriptInterface
    public String engineStatus() {
        return obj3("installed", Engine.installed(c), "git", Engine.gitInstalled(c), "version", Engine.VERSION).toString();
    }

    // ---------------------------------------------------------------- files

    @JavascriptInterface
    public String listDir(String path) {
        try {
            if (path == null || path.trim().isEmpty()) path = Settings.workspace(c);
            File dir = new File(path);
            JSONObject o = new JSONObject();
            o.put("path", dir.getAbsolutePath());
            o.put("parent", dir.getParent() == null ? "" : dir.getParent());
            o.put("exists", dir.isDirectory());
            JSONArray arr = new JSONArray();
            File[] files = dir.listFiles();
            if (files != null) {
                java.util.Arrays.sort(files, new java.util.Comparator<File>() {
                    @Override public int compare(File a, File b) {
                        if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                });
                int n = 0;
                for (File f : files) {
                    if (f.getName().equals(".venom_write_test")) continue;
                    JSONObject e = new JSONObject();
                    e.put("name", f.getName());
                    e.put("path", f.getAbsolutePath());
                    e.put("dir", f.isDirectory());
                    e.put("size", f.length());
                    e.put("sizeText", f.isDirectory() ? "" : ModelStore.human(f.length()));
                    e.put("modified", f.lastModified());
                    e.put("ext", ext(f.getName()));
                    arr.put(e);
                    if (++n >= 600) break;
                }
            }
            o.put("entries", arr);
            return o.toString();
        } catch (Exception e) {
            return obj("error", e.getMessage()).toString();
        }
    }

    private String ext(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.US) : "";
    }

    @JavascriptInterface
    public String readFile(String path) {
        try {
            File f = new File(path);
            if (!f.isFile()) return obj("error", "File not found").toString();
            if (f.length() > 4 * 1024 * 1024) return obj("error", "File is larger than 4 MB").toString();
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            boolean binary = false;
            while ((n = in.read(b)) > 0) {
                for (int i = 0; i < n; i++) if (b[i] == 0) { binary = true; break; }
                bo.write(b, 0, n);
                if (binary) break;
            }
            in.close();
            if (binary) return obj("error", "Binary file — open it with an external app").toString();
            JSONObject o = new JSONObject();
            o.put("path", f.getAbsolutePath());
            o.put("name", f.getName());
            o.put("content", new String(bo.toByteArray(), "UTF-8"));
            o.put("size", f.length());
            o.put("modified", f.lastModified());
            o.put("lang", langOf(f.getName()));
            return o.toString();
        } catch (Exception e) {
            return obj("error", e.getMessage()).toString();
        }
    }

    private String langOf(String name) {
        String e = ext(name);
        if (e.equals("java")) return "java";
        if (e.equals("kt") || e.equals("kts")) return "kotlin";
        if (e.equals("js") || e.equals("mjs") || e.equals("cjs")) return "javascript";
        if (e.equals("ts")) return "typescript";
        if (e.equals("jsx")) return "jsx";
        if (e.equals("tsx")) return "tsx";
        if (e.equals("py")) return "python";
        if (e.equals("html") || e.equals("htm")) return "html";
        if (e.equals("css")) return "css";
        if (e.equals("scss")) return "scss";
        if (e.equals("json")) return "json";
        if (e.equals("md") || e.equals("markdown")) return "markdown";
        if (e.equals("sh") || e.equals("bash") || e.equals("zsh")) return "bash";
        if (e.equals("c")) return "c";
        if (e.equals("h") || e.equals("hpp")) return "cpp";
        if (e.equals("cpp") || e.equals("cc") || e.equals("cxx")) return "cpp";
        if (e.equals("cs")) return "csharp";
        if (e.equals("go")) return "go";
        if (e.equals("rs")) return "rust";
        if (e.equals("php")) return "php";
        if (e.equals("rb")) return "ruby";
        if (e.equals("sql")) return "sql";
        if (e.equals("xml")) return "xml";
        if (e.equals("yml") || e.equals("yaml")) return "yaml";
        if (e.equals("swift")) return "swift";
        if (e.equals("dart")) return "dart";
        if (e.equals("lua")) return "lua";
        if (e.equals("toml") || e.equals("ini") || e.equals("conf")) return "ini";
        if (e.equals("gradle")) return "groovy";
        return "plaintext";
    }

    @JavascriptInterface
    public String writeFile(String path, String content) {
        try {
            File f = new File(path);
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(content.getBytes("UTF-8"));
            fo.close();
            return obj3("ok", true, "size", f.length(), "path", f.getAbsolutePath()).toString();
        } catch (Exception e) {
            return obj("error", e.getMessage()).toString();
        }
    }

    @JavascriptInterface
    public String createFile(String path) {
        try {
            File f = new File(path);
            if (f.exists()) return obj("error", "Already exists").toString();
            File p = f.getParentFile();
            if (p != null) p.mkdirs();
            if (f.createNewFile()) return obj("ok", true).toString();
            return obj("error", "Could not create file").toString();
        } catch (Exception e) { return obj("error", e.getMessage()).toString(); }
    }

    @JavascriptInterface
    public String createDir(String path) {
        try {
            File f = new File(path);
            if (f.exists() || f.mkdirs()) return obj("ok", true).toString();
            return obj("error", "Could not create folder").toString();
        } catch (Exception e) { return obj("error", e.getMessage()).toString(); }
    }

    @JavascriptInterface
    public String deletePath(String path) {
        try {
            File f = new File(path);
            if (deleteRec(f)) return obj("ok", true).toString();
            return obj("error", "Could not delete").toString();
        } catch (Exception e) { return obj("error", e.getMessage()).toString(); }
    }

    private boolean deleteRec(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        return f.delete();
    }

    @JavascriptInterface
    public String renamePath(String oldPath, String newPath) {
        try {
            File a = new File(oldPath);
            File b = new File(newPath);
            if (!a.exists()) return obj("error", "Not found").toString();
            if (b.exists()) return obj("error", "Target already exists").toString();
            File p = b.getParentFile();
            if (p != null) p.mkdirs();
            if (a.renameTo(b)) return obj("ok", true).toString();
            return obj("error", "Rename failed").toString();
        } catch (Exception e) { return obj("error", e.getMessage()).toString(); }
    }

    // ---------------------------------------------------------------- shell

    @JavascriptInterface
    public String linuxStatus() {
        JSONObject o = new JSONObject();
        try {
            o.put("installed", TermuxEnv.installed(c));
            o.put("installing", linuxInstalling);
            o.put("version", TermuxEnv.VERSION);
            o.put("mode", Settings.shellMode(c));
            o.put("rootfs", TermuxEnv.usrDir(c).getAbsolutePath());
        } catch (Exception ignored) {}
        return o.toString();
    }

    @JavascriptInterface
    public String shellMode() {
        return Settings.shellMode(c);
    }

    @JavascriptInterface
    public void setShellMode(String mode) {
        Settings.setShellMode(c, mode);
        emit("shellMode", obj("mode", Settings.shellMode(c)));
    }

    /** Extracts the bundled Termux bootstrap + proot. Runs on a worker thread. */
    @JavascriptInterface
    public void linuxInstall() {
        if (linuxInstalling) return;
        linuxInstalling = true;
        emit("linuxProgress", obj4("done", 0, "total", 1, "file", "Preparing Linux…", "percent", 0));
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    TermuxEnv.install(c, new TermuxEnv.Progress() {
                        @Override public void onProgress(long done, long total, String file) {
                            int pct = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                            emit("linuxProgress", obj4("done", done, "total", total, "file", file, "percent", pct));
                        }
                    });
                    TermuxEnv.writeDns(c, dnsServers());
                    emit("linuxDone", obj("installed", true));
                } catch (Throwable e) {
                    emit("linuxError", obj("message", String.valueOf(e.getMessage())));
                } finally {
                    linuxInstalling = false;
                }
            }
        });
    }

    /** DNS servers from the active Android network, so the guest can resolve names. */
    private List<String> dnsServers() {
        List<String> out = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm == null ? null : cm.getActiveNetwork();
            LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
            if (lp != null) {
                for (java.net.InetAddress a : lp.getDnsServers()) {
                    String ip = a.getHostAddress();
                    if (ip != null && !ip.isEmpty()) out.add(ip);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    @JavascriptInterface
    public void exec(final String command, final String cwd, final String tab) {
        pool.execute(new Runnable() {
            @Override public void run() {
                runProcess(command, cwd, tab);
            }
        });
    }

    /** Agent tool: run one shell command (Android sh or Termux mode) and report
     *  its output back as an "agentExecDone" event keyed by id. */
    @JavascriptInterface
    public void agentExec(final String command, final String cwd, final String id) {
        pool.execute(new Runnable() {
            @Override public void run() {
                JSONObject o = new JSONObject();
                final StringBuilder sb = new StringBuilder();
                int code = -1;
                boolean timedOut = false;
                Process p = null;
                try {
                    o.put("id", id);
                    String dir = (cwd == null || cwd.trim().isEmpty()) ? Settings.workspace(c) : cwd;
                    File d = new File(dir);
                    if (!d.isDirectory()) d = Settings.workspaceDir(c);
                    if (!d.isDirectory()) d = c.getFilesDir();
                    ProcessBuilder pb;
                    if ("linux".equals(Settings.shellMode(c)) && TermuxEnv.installed(c)) {
                        TermuxEnv.writeDns(c, dnsServers());
                        pb = TermuxEnv.processBuilder(c, command, d);
                    } else {
                        pb = new ProcessBuilder("/system/bin/sh", "-c", command);
                        pb.directory(d);
                        pb.environment().remove("LD_LIBRARY_PATH");
                        pb.environment().put("TERM", "xterm-256color");
                        pb.redirectErrorStream(true);
                    }
                    p = pb.start();
                    final Process fp = p;
                    Thread reader = new Thread(new Runnable() {
                        @Override public void run() {
                            try {
                                java.io.InputStream in = fp.getInputStream();
                                byte[] b = new byte[8192];
                                int n;
                                while ((n = in.read(b)) > 0) {
                                    synchronized (sb) { sb.append(new String(b, 0, n, "UTF-8")); }
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
                    reader.start();
                    if (fp.waitFor(120, java.util.concurrent.TimeUnit.SECONDS)) {
                        code = fp.exitValue();
                    } else {
                        timedOut = true;
                        try { fp.destroy(); } catch (Throwable ignored) {}
                        try { fp.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); } catch (Throwable ignored) {}
                    }
                    try { reader.join(2000); } catch (Throwable ignored) {}
                } catch (Throwable e) {
                    try { o.put("error", String.valueOf(e.getMessage())); } catch (Throwable ignored) {}
                } finally {
                    if (p != null) { try { p.destroy(); } catch (Throwable ignored) {} }
                }
                String out;
                synchronized (sb) { out = sb.toString(); }
                if (out.length() > 30000) out = out.substring(out.length() - 30000);
                try {
                    o.put("output", out);
                    o.put("code", code);
                    o.put("timedOut", timedOut);
                } catch (Throwable ignored) {}
                emit("agentExecDone", o);
            }
        });
    }

    private void runProcess(String command, String cwd, String tab) {
        Process p = null;
        StringBuilder all = new StringBuilder();
        try {
            String dir = cwd;
            if (dir == null || dir.trim().isEmpty()) dir = Settings.workspace(c);
            File d = new File(dir);
            if (!d.isDirectory()) d = Settings.workspaceDir(c);
            if (!d.isDirectory()) d = c.getFilesDir();
            ProcessBuilder pb;
            if ("linux".equals(Settings.shellMode(c))) {
                if (!TermuxEnv.installed(c)) {
                    emit("shellOutput", obj3("line", "Termux environment is not installed yet. Tap the Terminal mode button to set it up.", "tab", tab, "cwd", d.getAbsolutePath()));
                    emit("shellDone", obj3("code", 1, "tab", tab, "output", ""));
                    return;
                }
                TermuxEnv.writeDns(c, dnsServers());
                pb = TermuxEnv.processBuilder(c, command, d);
            } else {
                pb = new ProcessBuilder("/system/bin/sh", "-c", command);
                pb.directory(d);
                pb.environment().remove("LD_LIBRARY_PATH");
                pb.environment().put("TERM", "xterm-256color");
                pb.redirectErrorStream(true);
            }
            p = pb.start();
            shellProc = p;
            final Process fp = p;
            Thread watch = new Thread(new Runnable() {
                @Override public void run() {
                    try { Thread.sleep(180000); } catch (Exception ignored) {}
                    if (fp.isAlive()) { try { fp.destroy(); } catch (Exception ignored) {} }
                }
            });
            watch.setDaemon(true);
            watch.start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                all.append(line).append('\n');
                emit("shellOutput", obj3("line", line, "tab", tab, "cwd", d.getAbsolutePath()));
                if (all.length() > 400000) all.delete(0, all.length() - 300000);
            }
            int code = p.waitFor();
            emit("shellDone", obj3("code", code, "tab", tab, "output", all.toString()));
        } catch (Exception e) {
            emit("shellOutput", obj3("line", "error: " + e.getMessage(), "tab", tab, "cwd", ""));
            emit("shellDone", obj3("code", -1, "tab", tab, "output", all.toString()));
        } finally {
            if (shellProc == p) shellProc = null;
            if (p != null) p.destroy();
        }
    }

    @JavascriptInterface
    public void shellKill() {
        Process p = shellProc;
        if (p != null) { try { p.destroy(); } catch (Exception ignored) {} }
        emit("shellOutput", obj3("line", "^C", "tab", "", "cwd", ""));
    }

    // ---------------------------------------------------------------- git

    @JavascriptInterface
    public void gitRun(final String argsJson, final String cwd) {
        pool.execute(new Runnable() {
            @Override public void run() {
                Process p = null;
                StringBuilder all = new StringBuilder();
                try {
                    if (!Engine.gitInstalled(c)) throw new Exception("Git engine is not installed");
                    JSONArray arr = new JSONArray(argsJson);
                    List<String> cmd = new ArrayList<>();
                    cmd.add(Engine.git(c).getAbsolutePath());
                    for (int i = 0; i < arr.length(); i++) cmd.add(arr.optString(i));
                    String dir = cwd == null || cwd.trim().isEmpty() ? Settings.workspace(c) : cwd;
                    File d = new File(dir);
                    if (!d.isDirectory()) d = Settings.workspaceDir(c);
                    if (!d.isDirectory()) d = c.getFilesDir();
                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.directory(d);
                    Engine.applyEnv(pb, c);
                    pb.redirectErrorStream(true);
                    p = pb.start();
                    gitProc = p;
                    BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null) {
                        all.append(line).append('\n');
                        emit("gitOutput", obj("line", line));
                    }
                    int code = p.waitFor();
                    emit("gitDone", obj3("code", code, "output", all.toString(), "cwd", d.getAbsolutePath()));
                } catch (Exception e) {
                    emit("gitOutput", obj("line", "error: " + e.getMessage()));
                    emit("gitDone", obj3("code", -1, "output", all.toString(), "cwd", ""));
                } finally {
                    if (gitProc == p) gitProc = null;
                    if (p != null) p.destroy();
                }
            }
        });
    }

    @JavascriptInterface
    public void gitSummary(final String cwd) {
        pool.execute(new Runnable() {
            @Override public void run() {
                JSONObject o = new JSONObject();
                try {
                    if (!Engine.gitInstalled(c)) throw new Exception("Git engine is not installed");
                    String dir = cwd == null || cwd.trim().isEmpty() ? Settings.workspace(c) : cwd;
                    File d = new File(dir);
                    if (!d.isDirectory()) d = Settings.workspaceDir(c);
                    if (!d.isDirectory()) d = c.getFilesDir();
                    JSONObject top = runGit(d, new String[]{"rev-parse", "--show-toplevel"});
                    if (top.optInt("code") != 0) {
                        o.put("repo", false);
                        o.put("workspace", d.getAbsolutePath());
                        emit("gitSummary", o);
                        return;
                    }
                    String root = top.optString("out").trim();
                    o.put("repo", true);
                    o.put("root", root);
                    o.put("workspace", d.getAbsolutePath());
                    JSONObject br = runGit(new File(root), new String[]{"branch", "--show-current"});
                    o.put("branch", br.optString("out").trim());
                    JSONObject st = runGit(new File(root), new String[]{"status", "--porcelain=v1"});
                    String[] lines = st.optString("out").split("\n");
                    JSONArray changes = new JSONArray();
                    int count = 0;
                    for (String line : lines) {
                        if (line.trim().isEmpty()) continue;
                        count++;
                        if (changes.length() < 200) changes.put(line);
                    }
                    o.put("changes", count);
                    o.put("changeList", changes);
                    JSONObject remote = runGit(new File(root), new String[]{"remote", "-v"});
                    o.put("remote", remote.optString("out").trim());
                    JSONObject last = runGit(new File(root), new String[]{"log", "-1", "--pretty=%h|%s"});
                    o.put("lastCommit", last.optString("out").trim());
                    JSONObject stat = runGit(new File(root), new String[]{"diff", "--stat"});
                    o.put("diffStat", stat.optString("out").trim());
                    emit("gitSummary", o);
                } catch (Exception e) {
                    try {
                        o.put("repo", false);
                        o.put("error", e.getMessage());
                        emit("gitSummary", o);
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    private JSONObject runGit(File dir, String[] args) {
        JSONObject o = new JSONObject();
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(Engine.git(c).getAbsolutePath());
            for (String a : args) cmd.add(a);
            if (!dir.isDirectory()) dir = c.getFilesDir();
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(dir);
            Engine.applyEnv(pb, c);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            int code = p.waitFor();
            o.put("code", code);
            o.put("out", sb.toString());
        } catch (Exception e) {
            try { o.put("code", -1); o.put("out", e.getMessage()); } catch (Exception ignored) {}
        }
        return o;
    }

    // ---------------------------------------------------------------- skills & plugins

    @JavascriptInterface
    public String assetText(String path) {
        try {
            if (path == null || path.contains("..")) return "";
            InputStream in = c.getAssets().open(path);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384]; int n;
            while ((n = in.read(b)) > 0) {
                if (bo.size() > 4 * 1024 * 1024) break;
                bo.write(b, 0, n);
            }
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** Returns an asset image (e.g. the default theme) as a data URL. */
    @JavascriptInterface
    public String assetImage(String path) {
        try {
            if (path == null || path.contains("..")) return "";
            InputStream in = c.getAssets().open(path);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return "data:image/jpeg;base64," + android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP);
        } catch (Exception e) { return ""; }
    }

    /** Imports SKILL.md / plugin.json files from a public GitHub repository. */
    @JavascriptInterface
    public void githubImport(final String repoUrl, final String kind) {
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    boolean skill = !"plugin".equals(kind);
                    String[] parsed = parseGithubRepo(repoUrl);
                    String repo = parsed[0];          // owner/repo
                    String branch = parsed[1];        // may be "" -> resolve default branch
                    String subdir = parsed[2];        // optional path filter, may be ""
                    if (repo.isEmpty()) throw new Exception("Enter a GitHub repo like owner/repo or paste a github.com URL");
                    if (branch.isEmpty()) {
                        try {
                            JSONObject info = new JSONObject(httpGet("https://api.github.com/repos/" + repo));
                            branch = info.optString("default_branch", "main");
                        } catch (Exception e) {
                            branch = "HEAD";
                        }
                    }
                    String api = "https://api.github.com/repos/" + repo + "/git/trees/" + Uri.encode(branch, "/") + "?recursive=1";
                    JSONObject tree = new JSONObject(httpGet(api));
                    JSONArray items = tree.optJSONArray("tree");
                    if (items == null) throw new Exception("Could not list repository files");
                    File dir = new File(c.getFilesDir(), skill ? "user-skills" : "user-plugins");
                    if (!dir.exists()) dir.mkdirs();
                    JSONArray out = new JSONArray();
                    int count = 0;
                    for (int i = 0; i < items.length() && count < 50; i++) {
                        JSONObject f = items.optJSONObject(i);
                        if (f == null || !"blob".equals(f.optString("type"))) continue;
                        String name = f.optString("path", "");
                        String lower = name.toLowerCase(Locale.US);
                        boolean match = skill
                                ? lower.endsWith("skill.md")
                                : (lower.endsWith("plugin.json") || lower.endsWith("gemini-extension.json"));
                        if (!match) continue;
                        if (!subdir.isEmpty() && !name.startsWith(subdir)) continue;
                        byte[] data;
                        try {
                            String raw = "https://raw.githubusercontent.com/" + repo + "/" + Uri.encode(branch, "/") + "/" + Uri.encode(name, "/");
                            data = httpBytes(raw);
                        } catch (Exception e) {
                            continue; // skip a single unreadable file instead of failing the whole import
                        }
                        if (data.length == 0 || data.length > 512 * 1024) continue;
                        String text = new String(data, "UTF-8");
                        String id = name.replace('/', '_').replaceAll("[^A-Za-z0-9_.-]", "_");
                        File target = new File(dir, id);
                        FileOutputStream fo = new FileOutputStream(target);
                        fo.write(data); fo.close();
                        String[] titleDesc = skill ? skillTitleDesc(text, new File(name).getName()) : pluginTitleDesc(text, new File(name).getName());
                        JSONObject o = new JSONObject();
                        o.put("id", id);
                        o.put("name", titleDesc[0]);
                        o.put("description", titleDesc[1]);
                        o.put("source", repo);
                        o.put("path", target.getAbsolutePath());
                        o.put("builtin", false);
                        out.put(o);
                        count++;
                    }
                    if (count == 0) {
                        String wanted = skill ? "SKILL.md" : "plugin.json";
                        throw new Exception("No " + wanted + " files found in " + repo + " (" + branch + ")"
                                + (subdir.isEmpty() ? "" : " under " + subdir)
                                + ". Check the repo link and try again.");
                    }
                    JSONObject res = new JSONObject();
                    res.put("kind", kind);
                    res.put("items", out);
                    res.put("repo", repo);
                    emit("githubImported", res);
                } catch (Exception e) {
                    JSONObject res = new JSONObject();
                    try { res.put("message", "GitHub import failed: " + e.getMessage()); } catch (Exception ignored) {}
                    emit("githubError", res);
                }
            }
        });
    }

    /** Returns {owner/repo, branchOrEmpty, subdirOrEmpty}. Accepts URLs, git@ SSH, and owner/repo. */
    private static String[] parseGithubRepo(String repoUrl) {
        String branch = "";
        String subdir = "";
        String u = repoUrl == null ? "" : repoUrl.trim();
        u = u.replaceFirst("[?#].*$", "");
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith(".git")) u = u.substring(0, u.length() - 4);
        String rest = "";
        if (u.contains("github.com/")) {
            rest = u.substring(u.indexOf("github.com/") + 11);
        } else if (u.startsWith("git@github.com:")) {
            rest = u.substring("git@github.com:".length());
        } else if (u.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) {
            rest = u;
        }
        String repo = "";
        if (!rest.isEmpty()) {
            String[] parts = rest.split("/");
            if (parts.length >= 2) {
                String owner = parts[0].replaceAll("[^A-Za-z0-9_.-]", "");
                String name = parts[1].replaceAll("[^A-Za-z0-9_.-]", "");
                if (name.endsWith(".git")) name = name.substring(0, name.length() - 4);
                if (!owner.isEmpty() && !name.isEmpty()) repo = owner + "/" + name;
                // github.com/owner/repo/tree/<branch>/<subdir...> or /blob/<branch>/<subdir...>
                if (parts.length > 3 && ("tree".equals(parts[2]) || "blob".equals(parts[2]))) {
                    branch = parts[3];
                    StringBuilder sb = new StringBuilder();
                    for (int i = 4; i < parts.length; i++) {
                        if (sb.length() > 0) sb.append('/');
                        sb.append(parts[i]);
                    }
                    subdir = sb.toString();
                } else if (parts.length > 2 && !"tree".equals(parts[2]) && !"blob".equals(parts[2])) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 2; i < parts.length; i++) {
                        if (sb.length() > 0) sb.append('/');
                        sb.append(parts[i]);
                    }
                    subdir = sb.toString();
                }
            }
        }
        return new String[]{repo, branch, subdir};
    }

    private static String[] skillTitleDesc(String text, String fallbackName) {
        String title = "";
        String desc = "";
        String body = text;
        if (text.startsWith("---")) {
            int end = text.indexOf("\n---", 3);
            if (end > 0) {
                String fm = text.substring(3, end);
                body = text.substring(end + 4);
                java.util.regex.Matcher mn = java.util.regex.Pattern.compile("(?m)^name:\\s*(.+)$").matcher(fm);
                if (mn.find()) title = mn.group(1).trim().replace("\"", "").replace("'", "");
                java.util.regex.Matcher md = java.util.regex.Pattern.compile("(?m)^description:\\s*(.*)$").matcher(fm);
                if (md.find()) {
                    String v = md.group(1).trim();
                    if (v.equals(">") || v.equals(">-") || v.equals("|") || v.equals("|-") || v.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        String[] lines = fm.substring(md.end()).split("\n");
                        for (String ln : lines) {
                            if (ln.startsWith(" ") || ln.startsWith("\t")) {
                                if (sb.length() > 0) sb.append(' ');
                                sb.append(ln.trim());
                            } else if (sb.length() > 0) break;
                        }
                        v = sb.toString();
                    }
                    desc = v.replace("\"", "").trim();
                }
            }
        }
        if (title.isEmpty()) title = fallbackName;
        if (desc.isEmpty()) {
            for (String ln : body.split("\n")) {
                String t = ln.trim();
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("---")) continue;
                desc = t.replaceAll("[*_`>#]", "").trim();
                break;
            }
        }
        if (desc.length() > 300) desc = desc.substring(0, 300).trim();
        return new String[]{title, desc};
    }

    private static String[] pluginTitleDesc(String text, String fallbackName) {
        String title = "";
        String desc = "";
        try {
            JSONObject o = new JSONObject(text);
            title = o.optString("name", "");
            desc = o.optString("description", "");
        } catch (Exception ignored) {}
        if (title.isEmpty()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(text);
            if (m.find()) title = m.group(1).trim();
        }
        if (title.isEmpty()) title = fallbackName;
        if (desc.isEmpty()) {
            for (String ln : text.split("\n")) {
                String t = ln.trim();
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("{") || t.startsWith("}")) continue;
                desc = t.replaceAll("[*_`>#]", "").trim();
                break;
            }
        }
        if (desc.length() > 300) desc = desc.substring(0, 300).trim();
        return new String[]{title, desc};
    }

    @JavascriptInterface
    public String readUserFile(String path) {
        try {
            File f = new File(path);
            if (!f.isFile() || f.length() > 2 * 1024 * 1024) return "";
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) { return ""; }
    }

    // ---------------------------------------------------------------- misc

    @JavascriptInterface
    public String deviceInfo() { return deviceJson().toString(); }

    /** Version shown in Settings → About; kept in sync with the manifest. */
    @JavascriptInterface
    public String appVersion() {
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Exception e) { return ""; }
    }

    private JSONObject deviceJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("android", Build.VERSION.RELEASE);
            o.put("manufacturer", Build.MANUFACTURER);
            o.put("model", Build.MODEL);
            o.put("abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "");
            o.put("cores", Runtime.getRuntime().availableProcessors());
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            o.put("ramTotalMb", mi.totalMem / (1024 * 1024));
            o.put("ramAvailMb", mi.availMem / (1024 * 1024));
            o.put("lowRam", am.isLowRamDevice());
        } catch (Exception ignored) {}
        return o;
    }

    private JSONObject pathsJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("workspace", Settings.workspace(c));
            o.put("models", Settings.modelsDir(c).getAbsolutePath());
            o.put("gguf", Settings.ggufDir(c).getAbsolutePath());
            o.put("litert", Settings.litertDir(c).getAbsolutePath());
            o.put("engine", Engine.dir(c).getAbsolutePath());
        } catch (Exception ignored) {}
        return o;
    }

    @JavascriptInterface
    public void share(String text) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, text);
            activity.startActivity(Intent.createChooser(i, "Share benchmark"));
        } catch (Exception e) {
            emit("toast", obj("message", "No share target"));
        }
    }

    @JavascriptInterface
    public void openUrl(String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            emit("toast", obj("message", "No browser available"));
        }
    }

    // ---------------------------------------------------------------- apps

    private JSONArray appsCache;
    private long appsCacheAt;

    /** Launchable apps on this device (name + package), for Wifey Material. */
    @JavascriptInterface
    public String listApps() {
        try {
            long t = System.currentTimeMillis();
            if (appsCache != null && t - appsCacheAt < 60000) return appsCache.toString();
            JSONArray out = scanApps();
            appsCache = out;
            appsCacheAt = t;
            return out.toString();
        } catch (Throwable e) {
            return "[]";
        }
    }

    private JSONArray scanApps() {
        JSONArray out = new JSONArray();
        try {
            PackageManager pm = c.getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN, null);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<android.content.pm.ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            java.util.HashMap<String, JSONObject> seen = new java.util.HashMap<>();
            if (ris != null) for (android.content.pm.ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(c.getPackageName()) || seen.containsKey(pkg)) continue;
                CharSequence label = null;
                try { label = ri.loadLabel(pm); } catch (Throwable ignored) {}
                String name = label == null ? "" : label.toString().trim();
                if (name.isEmpty()) name = pkg;
                JSONObject o = new JSONObject();
                o.put("name", name);
                o.put("pkg", pkg);
                o.put("activity", ri.activityInfo.name == null ? "" : ri.activityInfo.name);
                seen.put(pkg, o);
                out.put(o);
            }
        } catch (Throwable ignored) {}
        try {
            List<JSONObject> list = new ArrayList<>();
            for (int i = 0; i < out.length(); i++) list.add(out.getJSONObject(i));
            java.util.Collections.sort(list, new java.util.Comparator<JSONObject>() {
                @Override public int compare(JSONObject a, JSONObject b) {
                    return a.optString("name", "").compareToIgnoreCase(b.optString("name", ""));
                }
            });
            JSONArray sorted = new JSONArray();
            for (JSONObject o : list) sorted.put(o);
            return sorted;
        } catch (Throwable ignored) {
            return out;
        }
    }

    /** Find an installed app by label or package without opening it. */
    @JavascriptInterface
    public String findApp(String query) {
        try {
            String q = query == null ? "" : query.trim();
            String ql = q.toLowerCase(Locale.US);
            JSONArray apps = scanApps();
            JSONObject exact = null, starts = null, contains = null;
            JSONArray candidates = new JSONArray();
            for (int i = 0; i < apps.length(); i++) {
                JSONObject a = apps.getJSONObject(i);
                String name = a.optString("name", "");
                String nl = name.toLowerCase(Locale.US);
                String pkg = a.optString("pkg", "");
                boolean isExact = !ql.isEmpty() && (nl.equals(ql) || pkg.equalsIgnoreCase(q));
                boolean isStarts = !ql.isEmpty() && nl.startsWith(ql);
                boolean isContains = !ql.isEmpty() && nl.contains(ql);
                if (isExact && exact == null) exact = a;
                else if (isStarts && starts == null) starts = a;
                else if (isContains && contains == null) contains = a;
                if ((isStarts || isContains) && candidates.length() < 8) candidates.put(a);
            }
            JSONObject best = exact != null ? exact : (starts != null ? starts : contains);
            JSONObject o = new JSONObject();
            if (best != null) {
                o.put("ok", true);
                o.put("name", best.optString("name"));
                o.put("pkg", best.optString("pkg"));
            } else {
                o.put("ok", false);
                o.put("error", q.isEmpty() ? "Tell me which app to open." : "I couldn't find an app named \"" + q + "\".");
                o.put("candidates", candidates);
            }
            return o.toString();
        } catch (Throwable e) {
            return obj2("ok", false, "error", "App search failed: " + e.getMessage()).toString();
        }
    }

    /** Open an app by package name. */
    @JavascriptInterface
    public String launchApp(String pkg) {
        try {
            String p = pkg == null ? "" : pkg.trim();
            if (p.isEmpty()) return obj2("ok", false, "error", "No app package given.").toString();
            PackageManager pm = c.getPackageManager();
            Intent i = pm.getLaunchIntentForPackage(p);
            String name = p;
            JSONArray apps = scanApps();
            for (int k = 0; k < apps.length(); k++) {
                JSONObject a = apps.getJSONObject(k);
                if (p.equals(a.optString("pkg"))) {
                    name = a.optString("name", p);
                    if (i == null && !a.optString("activity").isEmpty()) {
                        i = new Intent(Intent.ACTION_MAIN);
                        i.addCategory(Intent.CATEGORY_LAUNCHER);
                        i.setClassName(p, a.optString("activity"));
                    }
                    break;
                }
            }
            if (i == null) return obj2("ok", false, "error", "That app can't be opened on this device.").toString();
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return obj3("ok", true, "pkg", p, "name", name).toString();
        } catch (Throwable e) {
            return obj2("ok", false, "error", "Could not open app: " + e.getMessage()).toString();
        }
    }

    @JavascriptInterface
    public boolean hasOverlayPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 23) return android.provider.Settings.canDrawOverlays(c);
            return true;
        } catch (Throwable e) { return false; }
    }

    @JavascriptInterface
    public void requestOverlayPermission() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + c.getPackageName()));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                } catch (Throwable e) {
                    try {
                        Intent j = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                        j.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        c.startActivity(j);
                    } catch (Throwable ignored) {}
                }
            }
        });
    }

    /** Push the current wifeyes/settings to the floating overlay service. */
    @JavascriptInterface
    public void syncWifeyes() {
        try {
            boolean anyShown = false;
            JSONArray arr = Settings.load(c).optJSONArray("wifeyes");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject w = arr.optJSONObject(i);
                    if (w != null && w.optBoolean("shown", false)) { anyShown = true; break; }
                }
            }
            if (!anyShown || (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(c))) {
                WifeyService.hideAll(c);
                return;
            }
            WifeyService.sync(c);
        } catch (Throwable ignored) {}
    }

    @JavascriptInterface
    public void openWifeyChat(String id) {
        try { WifeyService.openChat(c, id == null ? "" : id); } catch (Throwable ignored) {}
    }

    @JavascriptInterface
    public void toastMsg(String msg) { toast(msg); }

    @JavascriptInterface
    public void log(String msg) { emit("toast", obj("message", msg)); }

    public void onPermissionResult(int requestCode, String[] permissions, int[] grantResults) {
        boolean granted = false;
        for (int r : grantResults) if (r == PackageManager.PERMISSION_GRANTED) granted = true;
        if (requestCode == REQ_AUDIO) {
            boolean mic = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (mic) startVoiceOnUi();
            else emit("voiceError", obj("message", "Microphone permission is required for voice input."));
            return;
        }
        final boolean g = granted || storageGranted();
        emit("permission", obj("granted", g));
        storagePending = false;
    }

    public void onDestroy() {
        try { if (shellProc != null) shellProc.destroy(); } catch (Exception ignored) {}
        try { if (gitProc != null) gitProc.destroy(); } catch (Exception ignored) {}
        try { releaseFocusLocks(); } catch (Exception ignored) {}
        try { restoreDnd(); } catch (Exception ignored) {}
        try { destroySpeech(); } catch (Throwable ignored) {}
        try { if (tts != null) { tts.stop(); tts.shutdown(); tts = null; } } catch (Throwable ignored) {}
        LlamaServer.stop(c);
        pool.shutdownNow();
    }

    // ---------------------------------------------------------------- focus mode
    // Android does not allow killing other apps without root/system.
    // Focus Mode = prioritize VenomStudio + pause own background work + optional DND.

    @JavascriptInterface
    public boolean isFocusMode() { return focusMode; }

    @JavascriptInterface
    public boolean focusDndGranted() {
        try {
            if (Build.VERSION.SDK_INT < 23) return true;
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.isNotificationPolicyAccessGranted();
        } catch (Exception e) { return false; }
    }

    @JavascriptInterface
    public void openDndSettings() {
        ui.post(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                } catch (Exception e) {
                    emit("toast", obj("message", "DND settings not available on this device"));
                }
            }
        });
    }

    @JavascriptInterface
    public String setFocusMode(boolean on) {
        if (on == focusMode) return obj("on", focusMode).toString();
        if (on) {
            focusMode = true;
            try { Settings.patch(c, "focus", true); } catch (Exception ignored) {}
            try { VenomService.startFocus(c); } catch (Exception ignored) {}
            acquireFocusLocks();
            boolean dndApplied = tryEnableDnd();
            Downloader.pauseAllForFocus();
            // Trim our own memory (do NOT touch other apps)
            try { System.gc(); } catch (Exception ignored) {}
            emit("focusChanged", obj2("on", true, "dndApplied", dndApplied));
            emit("toast", obj("message", "Focus Mode: Downloads paused, background tasks stopped"));
            return obj2("on", true, "dndApplied", dndApplied).toString();
        } else {
            focusMode = false;
            try { Settings.patch(c, "focus", false); } catch (Exception ignored) {}
            try { VenomService.stopFocus(c); } catch (Exception ignored) {}
            releaseFocusLocks();
            restoreDnd();
            Downloader.resumeFocusPaused(c);
            emit("focusChanged", obj("on", false));
            emit("toast", obj("message", "Focus Mode off"));
            return obj("on", false).toString();
        }
    }

    private void acquireFocusLocks() {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm != null && focusWakeLock == null) {
                focusWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VenomStudio:FocusMode");
                focusWakeLock.setReferenceCounted(false);
                focusWakeLock.acquire(4 * 60 * 60 * 1000L); // safety cap 4h
            }
        } catch (Exception ignored) {}
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && focusWifiLock == null) {
                int mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                focusWifiLock = wm.createWifiLock(mode, "VenomStudio:FocusMode");
                focusWifiLock.setReferenceCounted(false);
                focusWifiLock.acquire();
            }
        } catch (Exception ignored) {}
    }

    private void releaseFocusLocks() {
        try { if (focusWakeLock != null && focusWakeLock.isHeld()) focusWakeLock.release(); } catch (Exception ignored) {}
        focusWakeLock = null;
        try { if (focusWifiLock != null && focusWifiLock.isHeld()) focusWifiLock.release(); } catch (Exception ignored) {}
        focusWifiLock = null;
    }

    private boolean tryEnableDnd() {
        try {
            if (Build.VERSION.SDK_INT < 23) return false;
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.isNotificationPolicyAccessGranted()) return false;
            if (prevDndFilter < 0) prevDndFilter = nm.getCurrentInterruptionFilter();
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE);
            return true;
        } catch (Exception e) {
            return false; // never crash for DND
        }
    }

    private void restoreDnd() {
        try {
            if (Build.VERSION.SDK_INT < 23) return;
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.isNotificationPolicyAccessGranted()) return;
            int restore = prevDndFilter >= 0 ? prevDndFilter : NotificationManager.INTERRUPTION_FILTER_ALL;
            nm.setInterruptionFilter(restore);
            prevDndFilter = -1;
        } catch (Exception ignored) {}
    }

    // ---------------------------------------------------------------- image device / memory / thermal / tier

    private static volatile int lastThermalStatus = -1;
    private static volatile long thermalThrottlingSince = 0;
    private static volatile long lastThermalPoll = 0;

    /** Current thermal status from PowerManager (or -1 if unavailable). */
    public static int currentThermalStatus() {
        return lastThermalStatus;
    }

    public static int refreshThermalStatus(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    int s = pm.getCurrentThermalStatus();
                    lastThermalStatus = s;
                    lastThermalPoll = System.currentTimeMillis();
                    if (isThermalThrottling(s)) {
                        if (thermalThrottlingSince == 0) thermalThrottlingSince = System.currentTimeMillis();
                    } else {
                        thermalThrottlingSince = 0;
                    }
                    return s;
                }
            }
        } catch (Throwable ignored) {}
        lastThermalStatus = -1;
        return -1;
    }

    public static boolean thermalThrottledFor30s() {
        return isThermalThrottling(lastThermalStatus) && thermalThrottlingSince > 0 && (System.currentTimeMillis() - thermalThrottlingSince) >= 30000;
    }

    public static boolean isThermalThrottling(int status) {
        // THERMAL_STATUS_LIGHT=1, MODERATE=2, SEVERE=3, CRITICAL=4, EMERGENCY=5, SHUTDOWN=6
        // "throttling" starts at MODERATE (2) per spec intent; be safe and include >=2
        return status >= 2;
    }

    private int readThermalStatus() {
        return refreshThermalStatus(c);
    }

    private String thermalStatusName(int s) {
        switch (s) {
            case 0: return "NONE";
            case 1: return "LIGHT";
            case 2: return "MODERATE";
            case 3: return "SEVERE";
            case 4: return "CRITICAL";
            case 5: return "EMERGENCY";
            case 6: return "SHUTDOWN";
            default: return "UNKNOWN";
        }
    }

    @JavascriptInterface
    public String imageDeviceInfo() {
        try {
            JSONObject o = ImageClient.deviceInfo(c, false);
            // also include current backend pref
            o.put("backendPref", Settings.imageBackend(c));
            o.put("backendLabel", backendLabel(Settings.imageBackend(c), o.optBoolean("hasGpu", false), o.optString("device", "CPU")));
            String sys = null;
            try { sys = ImageClient.detectSystemGpuName(); } catch (Throwable ignored) {}
            if (sys != null) o.put("systemGpu", sys);
            o.put("hasVulkanLib", new java.io.File("/system/lib64/libvulkan.so").exists() || new java.io.File("/vendor/lib64/libvulkan.so").exists() || new java.io.File("/system/vendor/lib64/libvulkan.so").exists());
            o.put("hasOpenClLib", new java.io.File("/system/vendor/lib64/libOpenCL.so").exists() || new java.io.File("/vendor/lib64/libOpenCL.so").exists() || new java.io.File("/system/lib64/libOpenCL.so").exists());
            o.put("hasMaliLib", new java.io.File("/system/vendor/lib64/libGLES_mali.so").exists() || new java.io.File("/vendor/lib64/libGLES_mali.so").exists() || new java.io.File("/system/lib64/egl/libGLES_mali.so").exists());
            return o.toString();
        } catch (Throwable e) {
            return "{\"hasGpu\":false,\"device\":\"CPU\",\"devices\":[],\"label\":\"CPU\",\"ready\":false}";
        }
    }

    @JavascriptInterface
    public String imageRefreshGpu() {
        // Non-blocking: kick a background probe and return the last known info.
        try {
            JSONObject o = ImageClient.deviceInfo(c, true);
            o.put("backendPref", Settings.imageBackend(c));
            o.put("backendLabel", backendLabel(Settings.imageBackend(c), o.optBoolean("hasGpu", false), o.optString("device", "CPU")));
            String sys = null;
            try { sys = ImageClient.detectSystemGpuName(); } catch (Throwable ignored) {}
            if (sys != null) o.put("systemGpu", sys);
            o.put("hasVulkanLib", new java.io.File("/system/lib64/libvulkan.so").exists() || new java.io.File("/vendor/lib64/libvulkan.so").exists() || new java.io.File("/system/vendor/lib64/libvulkan.so").exists());
            o.put("hasOpenClLib", new java.io.File("/system/vendor/lib64/libOpenCL.so").exists() || new java.io.File("/vendor/lib64/libOpenCL.so").exists() || new java.io.File("/system/lib64/libOpenCL.so").exists());
            o.put("hasMaliLib", new java.io.File("/system/vendor/lib64/libGLES_mali.so").exists() || new java.io.File("/vendor/lib64/libGLES_mali.so").exists() || new java.io.File("/system/lib64/egl/libGLES_mali.so").exists());
            return o.toString();
        } catch (Throwable e) {
            return imageDeviceInfo();
        }
    }

    @JavascriptInterface
    public String imageGpuDiagnostics() {
        JSONObject o = new JSONObject();
        try {
            JSONObject di = new JSONObject(imageDeviceInfo());
            o.put("deviceInfo", di);
            java.io.File libDir = Engine.libDir(c);
            o.put("mnnLib", new java.io.File(libDir, "libMNN.so").exists() || new java.io.File(libDir, "libMNN_CL.so").exists());
            o.put("mnnOpenClLib", new java.io.File(libDir, "libMNN_CL.so").exists());
            org.json.JSONArray vars = new org.json.JSONArray();
            for (java.io.File f : Engine.sdCliCandidates(c)) {
                JSONObject v = new JSONObject();
                v.put("name", f.getName()); v.put("exists", f.isFile()); v.put("size", f.length());
                vars.put(v);
            }
            o.put("variants", vars);
            o.put("engineVersion", Engine.VERSION);
            String sysGpu = di.optString("systemGpu", "");
            if (sysGpu.isEmpty()) { try { String g = ImageClient.detectSystemGpuName(); if (g!=null) sysGpu=g; } catch (Throwable ignored) {} }
            o.put("systemGpu", sysGpu);
            o.put("vulkanAvailable", di.optBoolean("vulkanAvailable", false));
            o.put("openclAvailable", di.optBoolean("openclAvailable", false));
            o.put("vulkanDevice", di.optString("vulkanDevice", ""));
            o.put("openclDevice", di.optString("openclDevice", ""));
            o.put("preferredApi", di.optString("api", "cpu"));
            o.put("preferredDevice", di.optString("device", "CPU"));
            boolean hasOpenCl = di.optBoolean("hasOpenClLib", false) || di.optBoolean("openclAvailable", false);
            boolean hasVulkan = di.optBoolean("hasVulkanLib", false) || di.optBoolean("vulkanAvailable", false);
            boolean hasMali = di.optBoolean("hasMaliLib", false);
            o.put("recommendation", (!di.optBoolean("hasGpu", false) && (hasOpenCl || hasVulkan || hasMali))
                    ? "System GPU libraries are present. Reinstall/update the engine so the Vulkan/OpenCL sd-cli variants are extracted, then tap Refresh GPU."
                    : "");
        } catch (Exception ignored) {}
        return o.toString();
    }

    private String backendLabel(String pref, boolean hasGpu, String gpuName) {
        String p = pref == null ? "auto" : pref.toLowerCase(java.util.Locale.US).trim();
        if ("cpu".equals(p)) return "CPU";
        if ("vulkan".equals(p)) return hasGpu ? ("Vulkan GPU (" + gpuName + ")") : "Vulkan (unavailable → CPU fallback)";
        if ("opencl".equals(p)) return hasGpu ? ("OpenCL GPU (" + gpuName + ")") : "OpenCL (unavailable → CPU fallback)";
        if ("gpu".equals(p)) return hasGpu ? ("GPU (" + gpuName + ")") : "GPU (unavailable → CPU fallback)";
        if ("both".equals(p)) return hasGpu ? ("Both (GPU " + gpuName + " + CPU)") : "Both (no GPU → CPU fallback)";
        return hasGpu ? ("Auto (GPU " + gpuName + ")") : "Auto (CPU)";
    }

    @JavascriptInterface
    public String imageMemoryStatus() {
        JSONObject o = new JSONObject();
        try {
            long ramFree = ImageClient.ramFreeBytes(c);
            long ramTotal = ImageClient.ramTotalBytes(c);
            long storageFree = ImageClient.storageFreeBytes(c);
            o.put("ramFree", ramFree);
            o.put("ramTotal", ramTotal);
            o.put("ramFreeText", ModelStore.human(ramFree));
            o.put("ramTotalText", ModelStore.human(ramTotal));
            o.put("storageFree", storageFree);
            o.put("storageFreeText", ModelStore.human(storageFree));
            o.put("ramLow", ramFree > 0 && ramFree < (1536L * 1024L * 1024L));
            o.put("storageLow", storageFree < (500L * 1024L * 1024L));
        } catch (Exception ignored) {}
        return o.toString();
    }

    @JavascriptInterface
    public String imageThermalStatus() {
        JSONObject o = new JSONObject();
        try {
            int s = readThermalStatus();
            long now = System.currentTimeMillis();
            boolean throttling = isThermalThrottling(s);
            boolean throttledFor30s = throttling && thermalThrottlingSince > 0 && (now - thermalThrottlingSince) >= 30000;
            o.put("status", s);
            o.put("statusName", thermalStatusName(s));
            o.put("throttling", throttling);
            o.put("throttledFor30s", throttledFor30s);
            o.put("secondsInThrottling", thermalThrottlingSince > 0 ? ((now - thermalThrottlingSince) / 1000) : 0);
        } catch (Exception ignored) {}
        return o.toString();
    }

    @JavascriptInterface
    public String getImageTier() {
        try { return Settings.load(c).optString("imageTier", "auto"); } catch (Exception e) { return "auto"; }
    }

    @JavascriptInterface
    public void setImageTier(String tier) {
        String t = tier == null ? "auto" : tier.trim().toLowerCase(java.util.Locale.US);
        if (!t.equals("auto") && !t.equals("fast") && !t.equals("low") && !t.equals("mid") && !t.equals("high")) t = "auto";
        Settings.patch(c, "imageTier", t);
    }

    @JavascriptInterface
    public String resolveImageTier() {
        String pref = getImageTier();
        String resolved = pref;
        if ("auto".equals(pref)) resolved = autoDetectTier();
        JSONObject o = tierPreset(resolved);
        try {
            o.put("pref", pref);
            o.put("resolved", resolved);
        } catch (Exception ignored) {}
        return o.toString();
    }

    private String autoDetectTier() {
        try {
            long ramTotal = ImageClient.ramTotalBytes(c);
            long ramFree = ImageClient.ramFreeBytes(c);
            boolean hasGpu = false;
            try { hasGpu = ImageClient.deviceInfo(c).optBoolean("hasGpu", false); } catch (Throwable ignored) {}
            int w = 0, h = 0;
            try {
                android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
                w = Math.max(dm.widthPixels, dm.heightPixels);
                h = Math.min(dm.widthPixels, dm.heightPixels);
            } catch (Throwable ignored) {}
            boolean bigScreen = w >= 1920 || h >= 1080;
            long gb = 1024L * 1024L * 1024L;
            // Diffusion on phone GPUs is memory-hungry and attention grows with the
            // square of the token count. Use the smaller phone-friendly presets
            // unless the device really has the RAM for 768/1024px generation.
            if (hasGpu && ramTotal >= 16L * gb && bigScreen) return "high";
            if (hasGpu && ramTotal >= 12L * gb) return "mid";
            if (hasGpu && ramTotal >= 8L * gb) return "low";
            if (!hasGpu && ramTotal >= 12L * gb) return "low";
            return "fast";
        } catch (Throwable ignored) {}
        return "low";
    }

    private JSONObject tierPreset(String tier) {
        String t = tier == null ? "low" : tier.toLowerCase(java.util.Locale.US);
        int w=512,h=512,steps=20; String sampler="euler_a"; String label="Low";
        if ("fast".equals(t)) { w=256; h=256; steps=8; sampler="euler_a"; label="Fast"; }
        else if ("mid".equals(t)) { w=768; h=768; steps=25; sampler="dpm++2m"; label="Mid"; }
        else if ("high".equals(t)) { w=1024; h=1024; steps=30; sampler="dpm++2m"; label="High"; }
        else { t="low"; w=512; h=512; steps=20; sampler="euler_a"; label="Low"; }
        JSONObject o = new JSONObject();
        try {
            o.put("tier", t);
            o.put("label", label);
            o.put("width", w);
            o.put("height", h);
            o.put("steps", steps);
            o.put("sampler", sampler);
        } catch (Exception ignored) {}
        return o;
    }

    // ---------------------------------------------------------------- json helpers

    private JSONObject obj(String k, Object v) {
        JSONObject o = new JSONObject();
        try { o.put(k, v); } catch (Exception ignored) {}
        return o;
    }

    private JSONObject obj3(String k1, Object v1, String k2, Object v2, String k3, Object v3) {
        JSONObject o = obj(k1, v1);
        try { o.put(k2, v2); o.put(k3, v3); } catch (Exception ignored) {}
        return o;
    }

    private JSONObject obj5(String k1, Object v1, String k2, Object v2, String k3, Object v3, String k4, Object v4, String k5, Object v5) {
        JSONObject o = obj3(k1, v1, k2, v2, k3, v3);
        try { o.put(k4, v4); o.put(k5, v5); } catch (Exception ignored) {}
        return o;
    }

    private JSONObject obj2(String k1, Object v1, String k2, Object v2) {
        JSONObject o = obj(k1, v1);
        try { o.put(k2, v2); } catch (Exception ignored) {}
        return o;
    }

    private JSONObject obj4(String k1, Object v1, String k2, Object v2, String k3, Object v3, String k4, Object v4) {
        JSONObject o = obj3(k1, v1, k2, v2, k3, v3);
        try { o.put(k4, v4); } catch (Exception ignored) {}
        return o;
    }
}
