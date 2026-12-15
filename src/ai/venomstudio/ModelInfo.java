package ai.venomstudio;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads structural information out of a local AI model file without loading it:
 * GGUF metadata, LiteRT-LM container info, safetensors headers and filename hints.
 */
public final class ModelInfo {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_HEADER = 4 * 1024 * 1024;
    private static final Pattern QUANT = Pattern.compile(
            "(?i)(?:^|[-_])((?:i?q[1-8](?:_[a-z0-9]+)?|f16|f32|bf16|fp16|fp32|q4_0|q4_1|q5_0|q5_1|q8_0|q8_1|q2_k|q3_k|q4_k|q5_k|q6_k|q8_k)(?:[-_]|$))");

    private ModelInfo() {}

    public static String formatOf(String name) { return ModelStore.formatOf(name); }

    public static String human(long b) { return ModelStore.human(b); }

    /** Full description for a file that exists on disk. */
    public static JSONObject describe(File f) {
        JSONObject o = base(f.getName(), f.length());
        try {
            // Buffered: GGUF headers contain large string arrays (tokenizer vocab);
            // an unbuffered stream did one syscall per byte and took ~30s per scan.
            java.io.BufferedInputStream in = new java.io.BufferedInputStream(
                    new FileInputStream(f), 1 << 16);
            try { fill(o, f.getName(), in); } finally { in.close(); }
        } catch (Throwable e) {
            try { o.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) {}
        }
        return o;
    }

    /** Header-only description for an entry inside a zip container. */
    public static JSONObject describeStream(String name, long size, InputStream in) {
        JSONObject o = base(name, size);
        try { fill(o, name, in); } catch (Throwable ignored) {}
        return o;
    }

    private static JSONObject base(String name, long size) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("format", formatOf(name));
            o.put("size", size);
            o.put("sizeText", human(size));
            String q = quantFromName(name);
            if (q != null) o.put("quant", q.toUpperCase(Locale.US));
            o.put("details", new JSONArray());
        } catch (Exception ignored) {}
        return o;
    }

    private static void detail(JSONObject o, String label, String value) {
        if (value == null || value.trim().isEmpty()) return;
        try {
            JSONArray a = o.optJSONArray("details");
            if (a == null) { a = new JSONArray(); o.put("details", a); }
            JSONObject row = new JSONObject();
            row.put("label", label);
            row.put("value", value);
            a.put(row);
            if (!o.has(label.toLowerCase(Locale.US).replace(' ', '_'))) {
                o.put(label.toLowerCase(Locale.US).replace(' ', '_'), value);
            }
        } catch (Exception ignored) {}
    }

    private static String quantFromName(String name) {
        Matcher m = QUANT.matcher(name);
        if (m.find()) return m.group(1).replaceFirst("[-_]$", "");
        return null;
    }

    private static void fill(JSONObject o, String name, InputStream in) throws Exception {
        String fmt = formatOf(name);
        if ("GGUF".equals(fmt)) { readGguf(o, in); return; }
        if ("LiteRT".equals(fmt)) { readLitert(o, in); return; }
        if (name.toLowerCase(Locale.US).endsWith(".safetensors")) { readSafetensors(o, in); return; }
        if (name.toLowerCase(Locale.US).endsWith(".tflite")) {
            byte[] head = read(in, 8);
            detail(o, "Container", "TensorFlow Lite flatbuffer");
            if (head != null && head.length >= 4) detail(o, "Header", hex(head, 4));
            return;
        }
        if (name.toLowerCase(Locale.US).endsWith(".onnx")) {
            detail(o, "Container", "ONNX graph");
            return;
        }
        // Unknown binary: still sniff the magic so the UI can show something useful.
        byte[] head = read(in, 16);
        if (head != null && head.length >= 4) detail(o, "Magic", printable(head, 4));
    }

    // ---------------------------------------------------------------- GGUF

    private static void readGguf(JSONObject o, InputStream in) throws Exception {
        byte[] magic = read(in, 4);
        if (magic == null || magic.length < 4 || magic[0] != 'G' || magic[1] != 'G'
                || magic[2] != 'U' || magic[3] != 'F') {
            detail(o, "Container", "Invalid GGUF header");
            return;
        }
        long version = u32(in);
        long tensors = u64(in);
        long kvCount = u64(in);
        detail(o, "Container", "GGUF v" + version);
        detail(o, "Tensors", String.valueOf(tensors));
        detail(o, "Metadata keys", String.valueOf(kvCount));

        int budget = MAX_HEADER;
        for (long i = 0; i < kvCount && i < 400 && budget > 0; i++) {
            String key = readString(in);
            if (key == null) break;
            budget -= key.length() + 16;
            long type = u32(in);
            String value = readValue(in, type, budget);
            if (value == null) break;
            budget -= value.length() + 16;
            String lk = key.toLowerCase(Locale.US);
            if (lk.equals("general.architecture")) {
                detail(o, "Architecture", value);
                String v = value.toLowerCase(Locale.US);
                if (v.equals("aura") || v.equals("auraflow")) detail(o, "Model kind", "Image generation (diffusion)");
            }
            else if (lk.equals("general.name")) detail(o, "Model name", value);
            else if (lk.equals("general.file_type") || lk.equals("general.quantization"))
                detail(o, "Quantization", value);
            else if (lk.endsWith(".context_length")) detail(o, "Context length", value);
            else if (lk.endsWith(".block_count")) detail(o, "Layers", value);
            else if (lk.endsWith(".embedding_length")) detail(o, "Embedding", value);
            else if (lk.equals("tokenizer.chat_template")) detail(o, "Chat template", "built-in");
            else if (lk.equals("general.description")) detail(o, "Description", trim(value, 160));
            else if (lk.equals("general.license")) detail(o, "License", value);
        }
        if (!o.has("quant")) {
            String q = quantFromName(o.optString("name"));
            if (q != null) detail(o, "Quantization", q.toUpperCase(Locale.US));
        }
    }

    private static String readValue(InputStream in, long type, int budget) throws Exception {
        switch ((int) type) {
            case 0: return String.valueOf(readU8(in));
            case 1: return String.valueOf((byte) readU8(in));
            case 2: return String.valueOf(u16(in));
            case 3: return String.valueOf((short) u16(in));
            case 4: case 5: return String.valueOf(u32(in));
            case 6: return String.valueOf(Float.intBitsToFloat((int) u32(in)));
            case 7: return readU8(in) == 1 ? "true" : "false";
            case 8: return readString(in);
            case 10: case 11: return String.valueOf(u64(in));
            case 12: return String.valueOf(Double.longBitsToDouble(u64(in)));
            case 9: {
                long elem = u32(in);
                long count = u64(in);
                return skipArray(in, elem, count, budget);
            }
            default: return null;
        }
    }

    private static String skipArray(InputStream in, long elem, long count, int budget) throws Exception {
        if (count > 1_000_000) return null;
        if (elem == 8) {
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (long i = 0; i < count; i++) {
                String s = readString(in);
                if (s == null) return null;
                if (shown < 6 && budget > 0) {
                    if (shown > 0) sb.append(", ");
                    sb.append(trim(s, 40));
                    shown++;
                    budget -= 48;
                }
            }
            return count > shown ? sb.append(", … (").append(count).append(" items)").toString() : sb.toString();
        }
        long elemSize = elemSize(elem);
        if (elemSize <= 0) return null;
        long total = count * elemSize;
        if (total > 64 * 1024 * 1024) return null;
        skipFully(in, total);
        return "[" + count + " values]";
    }

    private static long elemSize(long elem) {
        switch ((int) elem) {
            case 0: case 1: case 7: return 1;
            case 2: case 3: return 2;
            case 4: case 5: case 6: return 4;
            case 10: case 11: case 12: return 8;
            case 9: return -1;
            default: return -1;
        }
    }

    // ------------------------------------------------------- LiteRT-LM

    private static void readLitert(JSONObject o, InputStream in) throws Exception {
        byte[] head = read(in, 8);
        if (head == null || head.length < 8) { detail(o, "Container", "Empty file"); return; }
        String magic = new String(head, 0, Math.min(8, head.length), UTF8);
        if (!magic.startsWith("LITERTLM")) {
            detail(o, "Container", "Unknown LiteRT container");
            return;
        }
        byte[] rest = read(in, 245760); // 240 KB of the header block
        if (rest == null) rest = new byte[0];
        byte[] all = new byte[head.length + rest.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(rest, 0, all, head.length, rest.length);

        int version = all.length > 8 ? (all[8] & 0xFF) : -1;
        detail(o, "Container", "LiteRT-LM" + (version >= 0 ? " (format " + version + ")" : ""));

        // The container stores flatbuffer metadata keys as plain strings, so a scan for
        // readable key/value pairs gives us the model identity without the native runtime.
        String blob = new String(all, UTF8);
        String[] keys = {"model_type", "model_name", "architecture", "creation_timestamp",
                "author", "license", "quantization", "context_length", "vocab_size"};
        for (String k : keys) {
            int i = blob.indexOf(k);
            if (i < 0) continue;
            String v = valueAfter(blob, i + k.length());
            if (v != null) {
                if (k.equals("model_type")) detail(o, "Model type", v);
                else if (k.equals("model_name")) detail(o, "Model name", v);
                else if (k.equals("architecture")) detail(o, "Architecture", v);
                else if (k.equals("creation_timestamp")) detail(o, "Created", v);
                else if (k.equals("license")) detail(o, "License", v);
                else if (k.equals("quantization")) detail(o, "Quantization", v);
                else if (k.equals("context_length")) detail(o, "Context length", v);
                else if (k.equals("vocab_size")) detail(o, "Vocabulary", v);
            }
        }
        String q = o.optString("quant", "");
        if (q.isEmpty()) {
            String fq = quantFromName(o.optString("name"));
            if (fq != null) detail(o, "Quantization", fq.toUpperCase(Locale.US));
        }
        if (blob.contains("vision")) detail(o, "Modalities", "text + vision");
        else detail(o, "Modalities", "text");
    }

    private static String valueAfter(String blob, int from) {
        int i = from;
        int n = blob.length();
        while (i < n && i < from + 4 && (blob.charAt(i) == '\0' || blob.charAt(i) == ' ')) i++;
        if (i >= n) return null;
        // value is either a length-prefixed string or a printable run
        if (i + 4 <= n) {
            int len = (blob.charAt(i) & 0xFF) | ((blob.charAt(i + 1) & 0xFF) << 8)
                    | ((blob.charAt(i + 2) & 0xFF) << 16) | ((blob.charAt(i + 3) & 0xFF) << 24);
            if (len > 0 && len < 4096 && i + 4 + len <= n) {
                String cand = blob.substring(i + 4, i + 4 + len);
                if (isPrintable(cand)) return cand;
            }
        }
        int start = -1, end = -1;
        for (int k = i; k < Math.min(n, i + 512); k++) {
            char ch = blob.charAt(k);
            boolean ok = ch >= 32 && ch < 127;
            if (ok) { if (start < 0) start = k; end = k; }
            else if (start >= 0 && k - end > 0) break;
        }
        if (start < 0) return null;
        String v = blob.substring(start, Math.min(end + 1, start + 200));
        return isPrintable(v) ? v : null;
    }

    // ---------------------------------------------------- safetensors

    private static void readSafetensors(JSONObject o, InputStream in) throws Exception {
        byte[] lenBytes = read(in, 8);
        if (lenBytes == null || lenBytes.length < 8) return;
        long headerLen = 0;
        for (int i = 7; i >= 0; i--) headerLen = (headerLen << 8) | (lenBytes[i] & 0xFF);
        if (headerLen <= 0 || headerLen > 32 * 1024 * 1024) {
            detail(o, "Container", "safetensors (unreadable header)");
            return;
        }
        byte[] header = read(in, (int) headerLen);
        if (header == null) return;
        String json = new String(header, UTF8);
        detail(o, "Container", "safetensors");
        try {
            JSONObject h = new JSONObject(json);
            Iterator<String> it = h.keys();
            int tensors = 0;
            java.util.Set<String> dtypes = new java.util.HashSet<>();
            while (it.hasNext()) {
                String k = it.next();
                if (k.equals("__metadata__")) {
                    JSONObject md = h.optJSONObject(k);
                    if (md != null) {
                        if (md.has("model_type")) detail(o, "Model type", md.optString("model_type"));
                        if (md.has("format")) detail(o, "Format", md.optString("format"));
                    }
                    continue;
                }
                tensors++;
                JSONObject t = h.optJSONObject(k);
                if (t != null) dtypes.add(t.optString("dtype", ""));
            }
            detail(o, "Tensors", String.valueOf(tensors));
            dtypes.remove("");
            if (!dtypes.isEmpty()) detail(o, "Dtype", String.join(", ", dtypes));
        } catch (Throwable ignored) {}
        String q = quantFromName(o.optString("name"));
        if (q != null) detail(o, "Quantization", q.toUpperCase(Locale.US));
    }

    // --------------------------------------------------------- helpers

    private static byte[] read(InputStream in, int n) throws Exception {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int k = in.read(b, off, n - off);
            if (k < 0) break;
            off += k;
        }
        if (off == n) return b;
        byte[] out = new byte[off];
        System.arraycopy(b, 0, out, 0, off);
        return out;
    }

    private static void skipFully(InputStream in, long n) throws Exception {
        while (n > 0) {
            long k = in.skip(n);
            if (k <= 0) { if (in.read() < 0) return; n--; }
            else n -= k;
        }
    }

    private static int readU8(InputStream in) throws Exception {
        int b = in.read();
        if (b < 0) throw new Exception("eof");
        return b;
    }

    private static long u16(InputStream in) throws Exception {
        int a = readU8(in), b = readU8(in);
        return (a & 0xFF) | ((b & 0xFF) << 8);
    }

    private static long u32(InputStream in) throws Exception {
        long v = 0;
        for (int i = 0; i < 4; i++) v |= (long) readU8(in) << (8 * i);
        return v & 0xFFFFFFFFL;
    }

    private static long u64(InputStream in) throws Exception {
        long v = 0;
        for (int i = 0; i < 8; i++) v |= (long) readU8(in) << (8 * i);
        return v;
    }

    private static String readString(InputStream in) throws Exception {
        long len = u64(in);
        if (len < 0 || len > 4 * 1024 * 1024) throw new Exception("bad string length");
        if (len == 0) return "";
        byte[] b = read(in, (int) len);
        if (b == null || b.length != len) throw new Exception("eof in string");
        return new String(b, UTF8);
    }

    private static String printable(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) {
            char ch = (char) (b[i] & 0xFF);
            sb.append(ch >= 32 && ch < 127 ? ch : '.');
        }
        return sb.toString();
    }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) sb.append(String.format(Locale.US, "%02X ", b[i]));
        return sb.toString().trim();
    }

    private static boolean isPrintable(String s) {
        if (s == null || s.isEmpty()) return false;
        int ok = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 32 && ch < 127) ok++;
        }
        return ok >= s.length() * 0.85;
    }

    private static String trim(String s, int n) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
