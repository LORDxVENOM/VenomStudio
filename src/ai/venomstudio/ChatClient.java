package ai.venomstudio;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Streams completions from the local llama.cpp server. */
public final class ChatClient {
    public interface Listener {
        void onToken(String token);
        void onStats(JSONObject stats);
        void onDone(JSONObject stats);
        void onError(String message);
    }

    public static final class Stats {
        public int tokens;
        public double tokPerSec;
        public long ttftMs;
        public double promptPerSec;
        public int promptTokens;
        public long totalMs;
        public boolean cancelled;
        public String model = "";
        public JSONObject json() {
            JSONObject o = new JSONObject();
            try {
                o.put("tokens", tokens);
                o.put("tokPerSec", Math.round(tokPerSec * 10.0) / 10.0);
                o.put("ttftMs", ttftMs);
                o.put("promptPerSec", Math.round(promptPerSec * 10.0) / 10.0);
                o.put("promptTokens", promptTokens);
                o.put("totalMs", totalMs);
                o.put("cancelled", cancelled);
                o.put("model", model);
            } catch (Exception ignored) {}
            return o;
        }
    }

    private static volatile boolean cancelled;
    private static volatile HttpURLConnection current;

    private ChatClient() {}

    public static void stop() {
        cancelled = true;
        HttpURLConnection c = current;
        current = null;
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) {}
        }
    }

    public static void generate(final JSONObject req, final Listener listener) {
        cancelled = false;
        final JSONArray imgs0 = req.optJSONArray("images");
        if (imgs0 != null && imgs0.length() > 0 && LlamaServer.hasVision()) {
            generateVision(req, listener);
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                Stats st = new Stats();
                st.model = req.optString("model", LlamaServer.loadedName());
                long t0 = System.currentTimeMillis();
                HttpURLConnection conn = null;
                try {
                    JSONArray msgs = req.optJSONArray("messages");
                    if (msgs == null) msgs = new JSONArray();
                    String template = req.optString("template", "auto");
                    String system = req.optString("systemPrompt", "");
                    String prompt = buildPrompt(msgs, template, system, st.model);
                    int maxTokens = req.optInt("maxTokens", 512);
                    int ctx = req.optInt("ctx", 0);
                    if (ctx <= 0) ctx = LlamaServer.loadedCtx();
                    // Hard safety net: even if the UI over-estimates, never send a prompt
                    // that llama.cpp will reject with a context-overflow 400.
                    prompt = fitToContext(prompt, ctx, maxTokens);

                    JSONObject body = new JSONObject();
                    body.put("prompt", prompt);
                    body.put("temperature", req.optDouble("temp", 0.7));
                    body.put("top_p", req.optDouble("topP", 0.9));
                    body.put("n_predict", maxTokens);
                    body.put("stream", true);
                    body.put("cache_prompt", true);
                    body.put("repeat_penalty", 1.08);
                    JSONArray stop = stops(template, st.model);
                    body.put("stop", stop);

                    conn = (HttpURLConnection) new URL("http://127.0.0.1:" + LlamaServer.PORT + "/completion").openConnection();
                    current = conn;
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(5000);
                    conn.setReadTimeout(0);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setRequestProperty("Accept", "text/event-stream");
                    OutputStream os = conn.getOutputStream();
                    os.write(body.toString().getBytes("UTF-8"));
                    os.flush();
                    os.close();

                    int code = conn.getResponseCode();
                    if (code != 200) {
                        String err = readAll(conn.getErrorStream());
                        if (err.length() > 400) err = err.substring(0, 400);
                        listener.onError("Local engine returned HTTP " + code + (err.isEmpty() ? "" : "\n" + err));
                        return;
                    }

                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    String line;
                    StringBuilder full = new StringBuilder();
                    int chunks = 0;
                    boolean first = true;
                    boolean gotDone = false;
                    while ((line = br.readLine()) != null) {
                        if (cancelled) break;
                        line = line.trim();
                        if (line.isEmpty()) continue;
                        if (line.startsWith("data:")) line = line.substring(5).trim();
                        if (line.equals("[DONE]")) break;
                        if (!line.startsWith("{")) continue;
                        JSONObject j;
                        try { j = new JSONObject(line); } catch (Exception e) { continue; }
                        String content = j.optString("content", "");
                        if (!content.isEmpty()) {
                            if (first) {
                                st.ttftMs = System.currentTimeMillis() - t0;
                                first = false;
                            }
                            chunks++;
                            full.append(content);
                            listener.onToken(content);
                            if (chunks % 12 == 0) listener.onStats(st.json());
                        }
                        JSONObject timings = j.optJSONObject("timings");
                        if (timings != null) {
                            st.promptTokens = timings.optInt("prompt_n", st.promptTokens);
                            st.tokens = timings.optInt("predicted_n", chunks);
                            st.promptPerSec = timings.optDouble("prompt_per_second", 0);
                            st.tokPerSec = timings.optDouble("predicted_per_second", 0);
                            gotDone = true;
                        }
                        if (j.optBoolean("stop", false)) {
                            gotDone = true;
                        }
                        if (gotDone) {
                            // llama.cpp sends a final object with timings; keep reading only if more data may come.
                            if (timings != null) break;
                        }
                    }
                    try { br.close(); } catch (Exception ignored) {}
                    st.totalMs = System.currentTimeMillis() - t0;
                    st.cancelled = cancelled;
                    if (st.tokens <= 0) st.tokens = chunks;
                    if (st.tokPerSec <= 0 && st.totalMs > 0) {
                        st.tokPerSec = st.tokens * 1000.0 / Math.max(1, st.totalMs - st.ttftMs);
                    }
                    if (st.ttftMs <= 0) st.ttftMs = st.totalMs;
                    listener.onDone(st.json());
                } catch (Throwable e) {
                    if (cancelled) {
                        st.totalMs = System.currentTimeMillis() - t0;
                        st.cancelled = true;
                        st.tokens = 0;
                        listener.onDone(st.json());
                    } else {
                        listener.onError("Generation failed: " + e.getMessage());
                    }
                } finally {
                    if (current == conn) current = null;
                    if (conn != null) conn.disconnect();
                }
            }
        }, "venom-chat").start();
    }

    /**
     * Vision request path: talks to llama.cpp's OpenAI-compatible
     * /v1/chat/completions endpoint so image_url parts are processed by the
     * paired mmproj projector (llama.cpp mtmd).
     */
    private static void generateVision(final JSONObject req, final Listener listener) {
        new Thread(new Runnable() {
            @Override public void run() {
                Stats st = new Stats();
                st.model = req.optString("model", LlamaServer.loadedName());
                long t0 = System.currentTimeMillis();
                HttpURLConnection conn = null;
                try {
                    JSONArray imgs = req.optJSONArray("images");
                    int imgCount = imgs == null ? 0 : imgs.length();
                    JSONArray src = req.optJSONArray("messages");
                    if (src == null) src = new JSONArray();
                    String system = req.optString("systemPrompt", "");
                    int maxTokens = Math.max(64, req.optInt("maxTokens", 512));
                    int ctx = req.optInt("ctx", 0);
                    if (ctx <= 0) ctx = LlamaServer.loadedCtx();

                    // Find last user message so attachments land on the current question.
                    int lastUser = -1;
                    for (int i = src.length() - 1; i >= 0; i--) {
                        JSONObject m = src.optJSONObject(i);
                        if (m != null && "user".equals(m.optString("role", ""))) { lastUser = i; break; }
                    }

                    // Trim older history so prompt text + image tokens fit the context.
                    int reserveForImages = Math.min(ctx / 2, 1200 * Math.max(1, imgCount));
                    int textBudgetChars = Math.max(800, (ctx - maxTokens - reserveForImages - 64) * 3);
                    int totalChars = system.length();
                    boolean[] keep = new boolean[src.length()];
                    for (int i = 0; i < src.length(); i++) {
                        JSONObject m = src.optJSONObject(i);
                        if (m == null) continue;
                        keep[i] = i == lastUser;
                        if (keep[i]) totalChars += m.optString("content", "").length();
                    }
                    // Drop oldest history first until text fits with room for image tokens.
                    for (int i = 0; i < src.length() && totalChars > textBudgetChars; i++) {
                        if (i == lastUser || keep[i]) continue;
                        JSONObject m = src.optJSONObject(i);
                        if (m == null || "system".equals(m.optString("role", ""))) continue;
                        totalChars -= m.optString("content", "").length();
                        m.put("content", "");
                        keep[i] = false;
                    }
                    if (totalChars > textBudgetChars && lastUser >= 0) {
                        JSONObject lu = src.optJSONObject(lastUser);
                        if (lu != null) {
                            String c = lu.optString("content", "");
                            int allowed = Math.max(240, textBudgetChars - (totalChars - c.length()));
                            if (c.length() > allowed) {
                                int head = (int) (allowed * 0.6);
                                int tail = Math.max(60, allowed - head - 30);
                                lu.put("content", c.substring(0, Math.max(0, head))
                                        + "\n[... trimmed to fit context ...]\n"
                                        + c.substring(Math.max(0, c.length() - tail)));
                            }
                        }
                    }

                    JSONArray out = new JSONArray();
                    if (!system.trim().isEmpty()) {
                        out.put(new JSONObject().put("role", "system").put("content", system));
                    }
                    for (int i = 0; i < src.length(); i++) {
                        JSONObject m = src.optJSONObject(i);
                        if (m == null) continue;
                        String role = m.optString("role", "user");
                        String content = m.optString("content", "");
                        if ("system".equals(role)) continue;
                        if (!keep[i] && i != lastUser) continue;
                        if (i == lastUser && imgCount > 0) {
                            JSONArray parts = new JSONArray();
                            if (!content.isEmpty()) parts.put(new JSONObject().put("type", "text").put("text", content));
                            for (int k = 0; k < imgCount; k++) {
                                String u = imgs.optString(k, "");
                                if (u.isEmpty()) continue;
                                parts.put(new JSONObject().put("type", "image_url")
                                        .put("image_url", new JSONObject().put("url", u)));
                            }
                            out.put(new JSONObject().put("role", "user").put("content", parts));
                        } else if (!content.isEmpty()) {
                            out.put(new JSONObject().put("role", role).put("content", content));
                        }
                    }
                    if (out.length() == 0) {
                        out.put(new JSONObject().put("role", "user").put("content", ""));
                    }

                    JSONObject body = new JSONObject();
                    body.put("model", st.model);
                    body.put("messages", out);
                    body.put("stream", true);
                    body.put("temperature", req.optDouble("temp", 0.7));
                    body.put("top_p", req.optDouble("topP", 0.9));
                    body.put("max_tokens", maxTokens);
                    body.put("cache_prompt", true);

                    conn = (HttpURLConnection) new URL("http://127.0.0.1:" + LlamaServer.PORT + "/v1/chat/completions").openConnection();
                    current = conn;
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(5000);
                    conn.setReadTimeout(0);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setRequestProperty("Accept", "text/event-stream");
                    OutputStream os = conn.getOutputStream();
                    os.write(body.toString().getBytes("UTF-8"));
                    os.flush();
                    os.close();

                    int code = conn.getResponseCode();
                    if (code != 200) {
                        String err = readAll(conn.getErrorStream());
                        if (err.length() > 400) err = err.substring(0, 400);
                        listener.onError("Vision engine returned HTTP " + code + (err.isEmpty() ? "" : "\n" + err));
                        return;
                    }

                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    String line;
                    int chunks = 0;
                    boolean first = true;
                    while ((line = br.readLine()) != null) {
                        if (cancelled) break;
                        line = line.trim();
                        if (line.isEmpty()) continue;
                        if (line.startsWith("data:")) line = line.substring(5).trim();
                        if (line.equals("[DONE]")) break;
                        if (!line.startsWith("{")) continue;
                        JSONObject j;
                        try { j = new JSONObject(line); } catch (Exception e) { continue; }
                        JSONArray choices = j.optJSONArray("choices");
                        if (choices != null && choices.length() > 0) {
                            JSONObject ch = choices.optJSONObject(0);
                            if (ch != null) {
                                JSONObject delta = ch.optJSONObject("delta");
                                if (delta == null) delta = ch.optJSONObject("message");
                                String content = "";
                                if (delta != null && delta.has("content") && !delta.isNull("content")) {
                                    content = delta.optString("content", "");
                                    if ("null".equals(content)) content = "";
                                }
                                if (!content.isEmpty()) {
                                    if (first) {
                                        st.ttftMs = System.currentTimeMillis() - t0;
                                        first = false;
                                    }
                                    chunks++;
                                    listener.onToken(content);
                                    if (chunks % 12 == 0) listener.onStats(st.json());
                                }
                            }
                        }
                        JSONObject timings = j.optJSONObject("timings");
                        if (timings != null) {
                            st.promptTokens = timings.optInt("prompt_n", st.promptTokens);
                            st.tokens = timings.optInt("predicted_n", st.tokens);
                            st.promptPerSec = timings.optDouble("prompt_per_second", 0);
                            st.tokPerSec = timings.optDouble("predicted_per_second", 0);
                        }
                        JSONObject usage = j.optJSONObject("usage");
                        if (usage != null) {
                            st.promptTokens = usage.optInt("prompt_tokens", st.promptTokens);
                            int ct = usage.optInt("completion_tokens", 0);
                            if (ct > 0) st.tokens = ct;
                        }
                    }
                    try { br.close(); } catch (Exception ignored) {}
                    st.totalMs = System.currentTimeMillis() - t0;
                    st.cancelled = cancelled;
                    if (st.tokens <= 0) st.tokens = chunks;
                    if (st.tokPerSec <= 0 && st.totalMs > 0) {
                        st.tokPerSec = st.tokens * 1000.0 / Math.max(1, st.totalMs - st.ttftMs);
                    }
                    if (st.ttftMs <= 0) st.ttftMs = st.totalMs;
                    listener.onDone(st.json());
                } catch (Throwable e) {
                    if (cancelled) {
                        st.totalMs = System.currentTimeMillis() - t0;
                        st.cancelled = true;
                        st.tokens = 0;
                        listener.onDone(st.json());
                    } else {
                        listener.onError("Vision generation failed: " + e.getMessage());
                    }
                } finally {
                    if (current == conn) current = null;
                    if (conn != null) conn.disconnect();
                }
            }
        }, "venom-vision").start();
    }

    /**
     * Fits an already-rendered prompt into the model context. We keep the start
     * (system/persona) and the end (recent turns + assistant generation marker)
     * and drop the middle, which is where long skill catalogs and old history sit.
     * Uses a conservative 3 chars/token estimate.
     */
    static String fitToContext(String prompt, int ctx, int maxTokens) {
        String java = fitToContextJava(prompt, ctx, maxTokens);
        return RustCore.fitToContext(prompt == null ? "" : prompt, ctx, maxTokens, java);
    }

    private static String fitToContextJava(String prompt, int ctx, int maxTokens) {
        if (prompt == null) return "";
        int budget = Math.max(512, ctx - Math.max(64, maxTokens) - 48);
        int maxChars = budget * 3;
        if (prompt.length() <= maxChars) return prompt;
        int keepStart = (int) (maxChars * 0.35);
        int keepEnd = maxChars - keepStart - 40;
        if (keepEnd < 256) { keepStart = Math.max(128, maxChars / 3); keepEnd = maxChars - keepStart - 40; }
        String head = prompt.substring(0, Math.max(0, keepStart));
        String tail = prompt.substring(Math.max(0, prompt.length() - Math.max(0, keepEnd)));
        return head + "\n\n[... middle of the conversation omitted to fit the context ...]\n\n" + tail;
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append('\n');
            br.close();
            return sb.toString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    public static String templateFor(String template, String model) {
        String java = templateForJava(template, model);
        return RustCore.templateFor(template == null ? "auto" : template, model == null ? "" : model, java);
    }

    private static String templateForJava(String template, String model) {
        String t = template == null ? "auto" : template.toLowerCase();
        if (!t.equals("auto")) return t;
        String m = model == null ? "" : model.toLowerCase();
        if (m.contains("gemma")) return "gemma";
        if (m.contains("phi-3") || m.contains("phi3")) return "phi";
        if (m.contains("llama-3") || m.contains("llama3") || m.contains("llama-3.2")) return "llama3";
        if (m.contains("llama-2") || m.contains("llama2")) return "llama2";
        return "chatml";
    }

    public static String buildPrompt(JSONArray messages, String template, String systemPrompt, String model) {
        String t = templateFor(template, model);
        String sys = systemPrompt == null ? "" : systemPrompt.trim();
        StringBuilder sb = new StringBuilder();

        if (t.equals("gemma")) {
            if (!sys.isEmpty()) sb.append("<start_of_turn>user\n").append(sys).append("\n\n");
            boolean firstUser = true;
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                String content = m.optString("content", "");
                if (role.equals("system")) continue;
                if (role.equals("assistant")) {
                    sb.append("<end_of_turn>\n<start_of_turn>model\n").append(content).append("<end_of_turn>\n");
                } else {
                    if (!(firstUser && !sys.isEmpty())) sb.append("<start_of_turn>user\n");
                    sb.append(content).append("<end_of_turn>\n");
                    firstUser = false;
                }
            }
            sb.append("<start_of_turn>model\n");
            return sb.toString();
        }

        if (t.equals("llama2")) {
            StringBuilder sysBlock = new StringBuilder();
            if (!sys.isEmpty()) sysBlock.append("<<SYS>>\n").append(sys).append("\n<</SYS>>\n\n");
            sb.append("<s>");
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                String content = m.optString("content", "");
                if (role.equals("system")) continue;
                if (role.equals("assistant")) {
                    sb.append(content).append(" </s>");
                } else {
                    sb.append("[INST] ");
                    if (sysBlock.length() > 0) { sb.append(sysBlock); sysBlock.setLength(0); }
                    sb.append(content).append(" [/INST]");
                }
            }
            return sb.toString();
        }

        if (t.equals("llama3")) {
            sb.append("<|begin_of_text|>");
            if (!sys.isEmpty()) sb.append("<|start_header_id|>system<|end_header_id|>\n\n").append(sys).append("<|eot_id|>");
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                if (role.equals("system")) continue;
                String content = m.optString("content", "");
                sb.append("<|start_header_id|>").append(role).append("<|end_header_id|>\n\n")
                  .append(content).append("<|eot_id|>");
            }
            sb.append("<|start_header_id|>assistant<|end_header_id|>\n\n");
            return sb.toString();
        }

        if (t.equals("phi")) {
            if (!sys.isEmpty()) sb.append("<|system|>\n").append(sys).append("<|end|>\n");
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                if (role.equals("system")) continue;
                String content = m.optString("content", "");
                sb.append("<|").append(role).append("|>\n").append(content).append("<|end|>\n");
            }
            sb.append("<|assistant|>\n");
            return sb.toString();
        }

        // ChatML (default)
        if (!sys.isEmpty()) sb.append("<|im_start|>system\n").append(sys).append("<|im_end|>\n");
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "user");
            if (role.equals("system")) continue;
            String content = m.optString("content", "");
            sb.append("<|im_start|>").append(role).append("\n").append(content).append("<|im_end|>\n");
        }
        sb.append("<|im_start|>assistant\n");
        return sb.toString();
    }

    private static JSONArray stops(String template, String model) {
        String javaJson = stopsJava(template, model).toString();
        String r = RustCore.stopsJson(template == null ? "auto" : template, model == null ? "" : model, null);
        if (r != null) {
            try { return new JSONArray(r); } catch (Exception ignored) {}
        }
        try { return new JSONArray(javaJson); } catch (Exception e) { return stopsJava(template, model); }
    }

    private static JSONArray stopsJava(String template, String model) {
        String t = templateFor(template, model);
        JSONArray a = new JSONArray();
        if (t.equals("gemma")) {
            a.put("<end_of_turn>"); a.put("<start_of_turn>");
        } else if (t.equals("llama3")) {
            a.put("<|eot_id|>"); a.put("<|end_of_text|>");
        } else if (t.equals("llama2")) {
            a.put("</s>"); a.put("[INST]");
        } else if (t.equals("phi")) {
            a.put("<|end|>"); a.put("<|user|>");
        } else {
            a.put("<|im_end|>"); a.put("<|im_start|>");
        }
        a.put("\nUser:"); a.put("\nuser:");
        return a;
    }
}
