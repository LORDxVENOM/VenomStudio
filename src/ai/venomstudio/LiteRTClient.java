package ai.venomstudio;

import android.content.Context;

import com.google.ai.edge.litertlm.Backend;
import com.google.ai.edge.litertlm.BenchmarkInfo;
import com.google.ai.edge.litertlm.Content;
import com.google.ai.edge.litertlm.Contents;
import com.google.ai.edge.litertlm.Conversation;
import com.google.ai.edge.litertlm.ConversationConfig;
import com.google.ai.edge.litertlm.Engine;
import com.google.ai.edge.litertlm.EngineConfig;
import com.google.ai.edge.litertlm.Message;
import com.google.ai.edge.litertlm.MessageCallback;
import com.google.ai.edge.litertlm.SamplerConfig;
import com.google.ai.edge.litertlm.ToolProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** LiteRT-LM runtime wrapper for .litertlm / .tflite language models. */
public final class LiteRTClient {
    private static final Object LOCK = new Object();

    /**
     * Qwen-style chat template that tolerates both plain string content and the
     * runtime's structured content arrays ([{type:"text",text:...}]).
     * The model's own template fails on sequence content in its system branch.
     */
    private static final String CHAT_TEMPLATE =
        "{%- for message in messages -%}"
      + "{%- set c = message['content'] -%}"
      + "{%- set ns = namespace(text='') -%}"
      + "{%- if c is string -%}{%- set ns.text = c -%}"
      + "{%- elif c is iterable -%}{%- for item in c -%}"
      + "{%- if item is mapping and item['text'] is defined -%}{%- set ns.text = ns.text + item['text'] -%}"
      + "{%- elif item is string -%}{%- set ns.text = ns.text + item -%}{%- endif -%}{%- endfor -%}"
      + "{%- elif c is not none -%}{%- set ns.text = c -%}{%- endif -%}"
      + "{%- set role = message['role'] -%}"
      + "{%- if role == 'system' and (ns.text | trim) == '' -%}"
      + "{%- else -%}"
      + "{%- if role == 'system' -%}{{- '<|im_start|>system\\n' -}}"
      + "{%- elif role == 'assistant' -%}{{- '<|im_start|>assistant\\n' -}}"
      + "{%- else -%}{{- '<|im_start|>user\\n' -}}{%- endif -%}"
      + "{{- ns.text -}}"
      + "{{- '<|im_end|>\\n' -}}"
      + "{%- endif -%}"
      + "{%- endfor -%}"
      + "{%- if add_generation_prompt -%}{{- '<|im_start|>assistant\\n' -}}{%- endif -%}";

    /**
     * Same safe template for Qwen3 thinking models, but the generation prompt
     * pre-fills an empty think block so the model answers directly instead of
     * spending hundreds of tokens in the thought channel (ThinkingConfig(false)
     * is ignored by the engine when a custom template is supplied).
     */
    private static final String CHAT_TEMPLATE_QWEN3 =
        CHAT_TEMPLATE.replace("'<|im_start|>assistant\\n' -}}{%- endif -%}",
                "'<|im_start|>assistant\\n<think>\\n\\n</think>\\n\\n' -}}{%- endif -%}");

    private static Engine engine;
    private static Conversation conv;
    private static String loadedPath = "";
    private static String loadedName = "";
    private static boolean runtimeLoaded;
    private static volatile boolean cancelled;
    private static volatile Conversation activeConv;

    private LiteRTClient() {}

    public static synchronized boolean running() { return engine != null; }
    public static synchronized String loadedPath() { return loadedPath; }
    public static synchronized String loadedName() { return loadedName; }

    public static final class Result {
        public boolean ok;
        public String error = "";
        public long loadMs;
        public String name = "";
    }

    private static void loadRuntime(Context c) throws Exception {
        if (runtimeLoaded) return;
        boolean x86 = android.os.Build.CPU_ABI.toLowerCase().contains("x86");
        File so = new File(ai.venomstudio.Engine.dir(c), x86 ? "litert/liblitertlm_jni_x86.so" : "litert/liblitertlm_jni.so");
        // Fallback to older name
        if (!so.isFile()) {
            File alt = new File(ai.venomstudio.Engine.dir(c), "litert/liblitertlm_jni.so");
            if (alt.isFile()) so = alt;
        }
        if (!so.isFile()) {
            // Try extracting on demand.
            ai.venomstudio.Engine.install(c, null);
            so = new File(ai.venomstudio.Engine.dir(c), x86 ? "litert/liblitertlm_jni_x86.so" : "litert/liblitertlm_jni.so");
            if (!so.isFile()) so = new File(ai.venomstudio.Engine.dir(c), "litert/liblitertlm_jni.so");
        }
        if (!so.isFile()) throw new Exception("LiteRT runtime pack is not installed. Open the app once with storage access, then try again (engine extracts on first launch).");
        System.load(so.getAbsolutePath());
        runtimeLoaded = true;
    }

    public static Result load(final Context c, String path, int ctx, int threads) {
        Result r = new Result();
        long t0 = System.currentTimeMillis();
        synchronized (LOCK) {
            unloadInternal();
            try {
                File f = new File(path);
                if (!f.isFile()) throw new Exception("Model file not found");
                loadRuntime(c);
                Backend.CPU backend = new Backend.CPU(Math.max(1, threads), Math.max(1, threads));
                // visionBackend must stay null for text-only models, otherwise conversation
                // creation fails with "tf_lite_vision_encoder not found in the model".
                EngineConfig cfg = new EngineConfig(f.getAbsolutePath(), backend, null, null,
                        Math.max(512, ctx), null, null, null);
                Engine e = new Engine(cfg);
                e.initialize();
                engine = e;
                loadedPath = f.getAbsolutePath();
                loadedName = f.getName();
                r.ok = true;
                r.name = loadedName;
                r.loadMs = System.currentTimeMillis() - t0;
            } catch (Throwable e) {
                unloadInternal();
                r.error = "LiteRT load failed: " + (e.getMessage() == null ? e.toString() : e.getMessage());
                r.loadMs = System.currentTimeMillis() - t0;
            }
        }
        return r;
    }

    public static void unload() {
        synchronized (LOCK) { unloadInternal(); }
    }

    private static void unloadInternal() {
        cancelled = true;
        Conversation c = conv;
        Engine e = engine;
        conv = null;
        engine = null;
        loadedPath = "";
        loadedName = "";
        activeConv = null;
        try { if (c != null) c.close(); } catch (Throwable ignored) {}
        try { if (e != null) e.close(); } catch (Throwable ignored) {}
    }

    public static void stop() {
        cancelled = true;
        Conversation c = activeConv;
        try { if (c != null) c.cancelProcess(); } catch (Throwable ignored) {}
    }

    public static void generate(final JSONObject req, final ChatClient.Listener listener) {
        cancelled = false;
        new Thread(new Runnable() {
            @Override public void run() {
                long t0 = System.currentTimeMillis();
                final ChatClient.Stats st = new ChatClient.Stats();
                st.model = req.optString("model", loadedName());
                try {
                    synchronized (LOCK) {
                        if (engine == null) throw new Exception("LiteRT model is not loaded");
                        // The app sends full history on every turn and each request creates
                        // a fresh Conversation; close the previous one so native memory does
                        // not pile up across long chats.
                        Conversation oldConv = conv;
                        conv = null;
                        if (oldConv != null) { try { oldConv.close(); } catch (Throwable ignored) {} }
                        JSONArray msgs = req.optJSONArray("messages");
                        if (msgs == null) msgs = new JSONArray();
                        String sys = req.optString("systemPrompt", "");
                        SamplerConfig sampler = new SamplerConfig(40, req.optDouble("topP", 0.9),
                                req.optDouble("temp", 0.7), 42);
                        List<Message> history = new ArrayList<>();
                        List<Integer> historyChars = new ArrayList<>();
                        for (int i = 0; i < Math.max(0, msgs.length() - 1); i++) {
                            JSONObject m = msgs.optJSONObject(i);
                            if (m == null) continue;
                            String role = m.optString("role", "user");
                            String mtext = m.optString("content", "");
                            if (role.equals("assistant")) { history.add(Message.Companion.model(mtext)); historyChars.add(mtext.length()); }
                            else if (role.equals("system")) {
                                if (!sys.isEmpty()) sys += "\n";
                                sys += mtext;
                            } else { history.add(Message.Companion.user(mtext)); historyChars.add(mtext.length()); }
                        }
                        // Avoid LiteRT template bug: systemInstruction content can be treated as a
                        // sequence by some bundled Jinja templates. Merge system into the first user
                        // turn and pass an empty system instruction instead.
                        JSONObject last = msgs.length() > 0 ? msgs.optJSONObject(msgs.length() - 1) : null;
                        String lastText = last == null ? "" : last.optString("content", "");
                        if (!sys.trim().isEmpty()) {
                            lastText = "[System instructions]\n" + sys.trim() + "\n\n[User message]\n" + lastText;
                        }
                        // Hard context guard: LiteRT rejects prompts larger than its window
                        // (e.g. "12781 >= 2048") and the Jinja template never sees the text.
                        // Drop oldest history first, then clip the system block, then the
                        // final user message, while always keeping the newest user turn.
                        int lctx = req.optInt("ctx", 0);
                        if (lctx <= 0) lctx = 2048;
                        int budgetChars = Math.max(1024, (lctx - Math.min(req.optInt("maxTokens", 512), lctx / 2) - 32) * 3);
                        int totalChars = lastText.length();
                        for (int hc : historyChars) totalChars += hc;
                        while (totalChars > budgetChars && !history.isEmpty()) {
                            history.remove(0);
                            totalChars -= historyChars.remove(0);
                        }
                        if (totalChars > budgetChars) {
                            // Still too big: trim the merged system + user text from the
                            // middle so both the instructions and newest question survive.
                            int keepEnd = Math.max(256, budgetChars / 2);
                            int keepStart = Math.max(128, budgetChars - keepEnd);
                            if (lastText.length() > keepStart + keepEnd) {
                                lastText = lastText.substring(0, keepStart)
                                        + "\n\n[... context trimmed to fit ...]\n\n"
                                        + lastText.substring(lastText.length() - keepEnd);
                            }
                        }
                        Contents system = Contents.Companion.of("");
                        List<ToolProvider> tools = new ArrayList<ToolProvider>();
                        java.util.Map<String, Object> extraContext = new java.util.HashMap<String, Object>();
                        // Use a safe template that accepts LiteRT content arrays.
                        String template = loadedName.toLowerCase(java.util.Locale.US).contains("qwen3")
                                ? CHAT_TEMPLATE_QWEN3 : CHAT_TEMPLATE;
                        ConversationConfig cfg = new ConversationConfig(system, history, tools, sampler,
                                false, null, extraContext, null, false, null,
                                new com.google.ai.edge.litertlm.ThinkingConfig(false), false, null, template);

                        final String text = lastText;
                        final String[] sendText = {lastText};
                        final int[] lastLen = {0};
                        final String[] prevText = {""};
                        final int[] emittedChars = {0};
                        final long[] firstToken = {0};

                        JSONArray images = req.optJSONArray("images");
                        List<Content> parts = new ArrayList<>();
                        if (images != null) {
                            for (int k = 0; k < images.length(); k++) {
                                String u = images.optString(k, "");
                                int comma = u.indexOf(',');
                                if (comma > 0) u = u.substring(comma + 1);
                                try {
                                    byte[] raw = android.util.Base64.decode(u, android.util.Base64.DEFAULT);
                                    byte[] imageBytes = encodeImage(raw, 1024);
                                    if (imageBytes != null) parts.add(new Content.ImageBytes(imageBytes));
                                } catch (Throwable ignored) {}
                            }
                        }
                        if (!text.isEmpty()) parts.add(new Content.Text(text));

                        Conversation made;
                        try {
                            made = engine.createConversation(cfg);
                        } catch (Throwable visionErr) {
                            // Text-only models reject multimodal content: retry with plain text
                            // and tell the model/user the image could not be seen.
                            if (parts.stream().anyMatch(p -> p instanceof Content.ImageBytes)) {
                                sendText[0] = lastText + (lastText.isEmpty() ? "" : "\n")
                                        + "[Attached image — this LiteRT model is text-only, so the image could not be seen.]";
                                List<Content> textOnly = new ArrayList<>();
                                textOnly.add(new Content.Text(sendText[0]));
                                parts = textOnly;
                            } else throw visionErr;
                            made = engine.createConversation(cfg);
                        }
                        final Conversation conv0 = made;
                        conv = made;
                        activeConv = made;

                        Contents userContents = parts.isEmpty() ? Contents.Companion.of(sendText[0]) :
                                Contents.Companion.of(parts.toArray(new Content[0]));

                        android.util.Log.i("VenomLiteRT", "send start, parts=" + parts.size() + " textLen=" + text.length() + " maxTokens=" + req.optInt("maxTokens", 512));
                        try {
                            String preface = conv0.renderPrefaceIntoString();
                            android.util.Log.i("VenomLiteRT", "preface len=" + (preface == null ? 0 : preface.length())
                                    + " head=" + clip(preface, 320));
                        } catch (Throwable t) {
                            android.util.Log.w("VenomLiteRT", "renderPreface failed: " + t.getMessage());
                        }

                        MessageCallback cb = new MessageCallback() {
                            @Override public void onMessage(Message message) {
                                if (cancelled) return;
                                try {
                                    StringBuilder sb = new StringBuilder();
                                    List<Content> mparts = message.getContents().getContents();
                                    for (Content p : mparts) {
                                        if (p instanceof Content.Text) sb.append(((Content.Text) p).getText());
                                    }
                                    String all = sb.toString();
                                    android.util.Log.i("VenomLiteRT", "cb role=" + message.getRole()
                                            + " channels=" + message.getChannels()
                                            + " parts=" + mparts.size() + " len=" + all.length()
                                            + " text=" + clip(all, 160));
                                    // Callbacks are usually cumulative, but a new segment can
                                    // restart the text. Emit the suffix when cumulative,
                                    // otherwise emit the new segment whole.
                                    String prev = prevText[0];
                                    String delta;
                                    if (all.startsWith(prev)) {
                                        delta = all.substring(prev.length());
                                    } else {
                                        delta = all;
                                    }
                                    prevText[0] = all;
                                    lastLen[0] = all.length();
                                    if (!delta.isEmpty()) {
                                        emittedChars[0] += delta.length();
                                        if (firstToken[0] == 0) firstToken[0] = System.currentTimeMillis() - t0;
                                        listener.onToken(delta);
                                    }
                                } catch (Throwable ignored) {}
                            }

                            @Override public void onDone() {
                                try {
                                    try {
                                        BenchmarkInfo b = conv0.getBenchmarkInfo();
                                        if (b != null) {
                                            st.tokens = b.getLastDecodeTokenCount();
                                            st.tokPerSec = b.getLastDecodeTokensPerSecond();
                                            st.promptPerSec = b.getLastPrefillTokensPerSecond();
                                            st.promptTokens = b.getLastPrefillTokenCount();
                                            st.ttftMs = (long) (b.getTimeToFirstTokenInSecond() * 1000);
                                        }
                                    } catch (Throwable benchErr) {
                                        android.util.Log.w("VenomLiteRT", "benchmark unavailable: " + benchErr.getMessage());
                                    }
                                    // Fallback: estimate token count from emitted chars if benchmark missing.
                                    if (st.tokens <= 0 && emittedChars[0] > 0) st.tokens = Math.max(1, emittedChars[0] / 4);
                                    if (st.ttftMs <= 0) st.ttftMs = firstToken[0];
                                    st.totalMs = System.currentTimeMillis() - t0;
                                    st.cancelled = cancelled;
                                    activeConv = null;
                                    android.util.Log.i("VenomLiteRT", "done tokens=" + st.tokens + " chars=" + lastLen[0]);
                                    listener.onDone(st.json());
                                } catch (Throwable e) {
                                    listener.onError("LiteRT result error: " + e.getMessage());
                                }
                            }

                            @Override public void onError(Throwable e) {
                                activeConv = null;
                                android.util.Log.e("VenomLiteRT", "generation error", e);
                                listener.onError("LiteRT generation failed: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                            }
                        };

                        // Text-only: use the string overload to avoid content-array template mismatches.
                        if (images == null || images.length() == 0) {
                            conv0.sendMessageAsync(sendText[0], cb, new java.util.HashMap<String, Object>(), null, null, null,
                                    req.optInt("maxTokens", 512), null, null);
                        } else {
                            conv0.sendMessageAsync(userContents, cb, new java.util.HashMap<String, Object>(), null, null, null,
                                    req.optInt("maxTokens", 512), null, null);
                        }
                    }
                } catch (Throwable e) {
                    activeConv = null;
                    if (cancelled) {
                        st.totalMs = System.currentTimeMillis() - t0;
                        st.cancelled = true;
                        listener.onDone(st.json());
                    } else {
                        listener.onError("LiteRT generation failed: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                    }
                }
            }
        }, "venom-litert").start();
    }

    /** Encodes a JPEG/PNG bitmap as PNG bytes, which LiteRT-LM accepts for image content. */
    private static String clip(String s, int n) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    /** Encodes a JPEG/PNG bitmap as PNG bytes, which LiteRT-LM accepts for image content. */
    public static byte[] encodeImage(byte[] data, int maxSide) {
        try {
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length);
            if (bmp == null) return null;
            float scale = (float) maxSide / (float) Math.max(bmp.getWidth(), bmp.getHeight());
            if (scale < 1f) {
                bmp = android.graphics.Bitmap.createScaledBitmap(bmp,
                        Math.max(1, (int) (bmp.getWidth() * scale)),
                        Math.max(1, (int) (bmp.getHeight() * scale)), true);
            }
            if (bmp.getConfig() != android.graphics.Bitmap.Config.ARGB_8888) {
                android.graphics.Bitmap copy = bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                if (copy == null) return null;
                bmp = copy;
            }
            java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
            if (!bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png)) return null;
            return png.toByteArray();
        } catch (Throwable e) {
            return null;
        }
    }
}
