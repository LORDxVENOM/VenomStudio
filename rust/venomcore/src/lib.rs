//! VenomCore: Rust ports of VenomStudio's pure-logic Java units.
//! LiteRT-LM stays in Java/Kotlin (its SDK is Kotlin-only); units ported
//! here are called from Java via JNI and verified against the Java behavior.

mod wifey;

/// Mirror of ModelStore.isCacheFile.
pub fn is_cache_file(name: Option<&str>) -> bool {
    match name {
        Some(n) => n.to_lowercase().contains(".xnnpack_cache"),
        None => false,
    }
}

/// Mirror of ModelStore.formatOf.
pub fn format_of(name: Option<&str>) -> &'static str {
    let n = name.unwrap_or("").to_lowercase();
    if is_cache_file(Some(&n)) {
        return "Unknown";
    }
    if n.ends_with(".gguf") {
        "GGUF"
    } else if n.ends_with(".tflite") || n.ends_with(".litertlm") {
        "LiteRT"
    } else {
        "Unknown"
    }
}

/// Mirror of ModelStore.sanitize.
pub fn sanitize(name: Option<&str>) -> String {
    let mut n = match name {
        Some(s) if !s.trim().is_empty() => s.replace('\\', "/"),
        _ => "model.gguf".to_string(),
    };
    if let Some(slash) = n.rfind('/') {
        n = n[slash + 1..].to_string();
    }
    n = n
        .chars()
        .map(|ch| {
            if ch.is_ascii_alphanumeric() || matches!(ch, '.' | '_' | ' ' | '(' | ')' | '[' | ']' | '-') {
                ch
            } else {
                '_'
            }
        })
        .collect();
    n = n.trim().to_string();
    if n.is_empty() {
        n = "model.gguf".to_string();
    }
    if format_of(Some(&n)) == "Unknown" && !is_cache_file(Some(&n)) {
        n.push_str(".gguf");
    }
    n
}

/// Mirror of ModelStore.human (Java String.format rounding is HALF_UP).
pub fn human(b: i64) -> String {
    if b < 1024 {
        format!("{} B", b)
    } else if b < 1024 * 1024 {
        format!("{} KB", ((b as f64 / 1024.0) + 0.5).floor() as i64)
    } else if b < 1024 * 1024 * 1024 {
        format!("{} MB", ((b as f64 / 1048576.0) + 0.5).floor() as i64)
    } else {
        let hundredths = ((b as f64 / 1073741824.0) * 100.0 + 0.5).floor() as i64;
        format!("{}.{:02} GB", hundredths / 100, hundredths % 100)
    }
}

/// Mirror of Bridge.isImageRepo (HF image-model filtering).
pub fn is_image_repo(id: &str, pipeline_tag: &str, tags: &str) -> bool {
    let hay = format!("{} {} {}", id, pipeline_tag, tags).to_lowercase();
    if pipeline_tag.to_lowercase().contains("text-to-image") {
        return true;
    }
    let hints = [
        "stable-diffusion", "stable_diffusion", "sdxl", "sd1", "sd2", "sd3",
        "flux", "diffusion", "qwen-image", "qwen_image", "pixart", "kolors",
        "hidream", "z-image", "text-to-image",
    ];
    hints.iter().any(|h| hay.contains(h))
}

/// Should a download/import start? Returns: "ok" | "cache" | "exists" | "active".
/// Pure decision (I/O checks like "file exists" stay in Java and feed `exists`).
pub fn download_block_reason(is_cache: bool, exists: bool, active_same: bool) -> &'static str {
    if is_cache { return "cache"; }
    if exists { return "exists"; }
    if active_same { return "active"; }
    "ok"
}

/// Mirror of ImageClient.kindOf (classify a GGUF as image/text/unsupported).
pub fn image_kind(arch: &str, name: &str) -> &'static str {
    let a = arch.to_lowercase();
    let n = name.to_lowercase();
    if a == "aura" || a == "auraflow" || n.contains("auraflow") || n.contains("base-v7") {
        return "image-unsupported";
    }
    let hints = [
        "flux", "sdxl", "sd3", "sd1", "stable-diffusion", "stable_diffusion",
        "qwen-image", "qwen_image", "z-image", "z_image", "wan2", "wan_2", "pixart",
        "kolors", "hidream", "diffusion", "sd-turbo", "sdxs",
    ];
    for h in hints {
        if a.contains(h) || n.contains(h) { return "image"; }
    }
    "text"
}

/// Mirror of ModelStore.normalizeCacheName.
pub fn normalize_cache_name(name: Option<&str>) -> String {
    let s = match name { Some(v) => v, None => return "model.xnnpack_cache".to_string() };
    let needle = b".xnnpack_cache";
    let bytes = s.as_bytes();
    if bytes.len() >= needle.len() {
        for i in 0..=(bytes.len() - needle.len()) {
            let mut ok = true;
            for j in 0..needle.len() {
                if bytes[i + j].to_ascii_lowercase() != needle[j] { ok = false; break; }
            }
            if ok { return s[..i + needle.len()].to_string(); }
        }
    }
    s.to_string()
}

/// Mirror of ImageClient.clamp.
pub fn clamp_i32(v: i32, lo: i32, hi: i32) -> i32 {
    if v < lo { lo } else if v > hi { hi } else { v }
}

/// Mirror of ImageClient.parsePercent: first `(\d{1,3})\s*%` match, clamped 0..100, else -1.
pub fn parse_percent(line: &str) -> i32 {
    let bytes = line.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i].is_ascii_digit() {
            let start = i;
            while i < bytes.len() && bytes[i].is_ascii_digit() { i += 1; }
            let digits_len = i - start;
            if digits_len >= 1 && digits_len <= 3 {
                let mut j = i;
                while j < bytes.len() && (bytes[j] == b' ' || bytes[j] == b'\t') { j += 1; }
                if j < bytes.len() && bytes[j] == b'%' {
                    if let Ok(v) = line[start..i].parse::<i32>() {
                        return clamp_i32(v, 0, 100);
                    }
                }
            }
            // continue scanning after this digit run
        } else {
            i += 1;
        }
    }
    -1
}

/// Pure match rule for Downloader.findActive (state/name/url checks done in Java loop).
pub fn download_active_match(task_state: &str, task_name: &str, task_url: &str, wanted_clean_name: &str, wanted_url: &str) -> bool {
    if task_state == "done" || task_state == "cancelled" || task_state == "error" { return false; }
    if task_name == wanted_clean_name { return true; }
    if !wanted_url.is_empty() && task_url == wanted_url { return true; }
    false
}

/// Classify GGUF architecture for the GGUF text server gate.
/// Returns: "ok" | "diffusion" | "auraflow" | "unsupported"
pub fn gguf_arch_support(arch: &str) -> &'static str {
    let a = arch.trim().to_lowercase();
    if a.is_empty() { return "ok"; } // unknown -> let runtime try (matches Java: only blocks known-bad)
    // Java blocks when arch is set AND not in allowlist; allowlist is prefix-based.
    let allowed_prefixes = [
        "llama","gpt","falcon","qwen","mixtral","gemma","phi","smollm","yi","mpt","commandr","hunyuan","internlm","olmo"
    ];
    let mut allowed = false;
    for p in allowed_prefixes { if a == p || a.starts_with(p) { allowed = true; break; } }
    if allowed { return "ok"; }

    let is_diffusion = a == "aura" || a == "auraflow"
        || a == "sd" || a.starts_with("sd1") || a.starts_with("sd2")
        || a == "sdxl" || a.starts_with("sd3") || a.starts_with("sdxs")
        || a.starts_with("flux") || a.starts_with("qwen_image") || a.starts_with("qwen-image")
        || a.starts_with("z_image") || a.starts_with("z-image") || a.starts_with("wan")
        || a.starts_with("pixart") || a.starts_with("kolors") || a.starts_with("hidream");
    if !is_diffusion { return "unsupported"; }
    if a == "aura" || a == "auraflow" { "auraflow" } else { "diffusion" }
}

/// Mirror of ChatClient.stops as JSON array string.
pub fn stops_json(template: &str, model: &str) -> String {
    let t = template_for(template, model);
    let mut v: Vec<String> = Vec::new();
    match t.as_str() {
        "gemma" => { v.push("<end_of_turn>".into()); v.push("<start_of_turn>".into()); }
        "llama3" => { v.push("<|eot_id|>".into()); v.push("<|end_of_text|>".into()); }
        "llama2" => { v.push("</s>".into()); v.push("[INST]".into()); }
        "phi" => { v.push("<|end|>".into()); v.push("<|user|>".into()); }
        _ => { v.push("<|im_end|>".into()); v.push("<|im_start|>".into()); }
    }
    v.push("\nUser:".into()); v.push("\nuser:".into());
    let mut out = String::from("[");
    for (i, s) in v.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push('"');
        for ch in s.chars() {
            match ch {
                '"' => out.push_str("\\\""),
                '\\' => out.push_str("\\\\"),
                '\n' => out.push_str("\\n"),
                '\r' => out.push_str("\\r"),
                '\t' => out.push_str("\\t"),
                c => out.push(c),
            }
        }
        out.push('"');
    }
    out.push(']');
    out
}

/// Clean a model/display name from a URI segment or path.
pub fn clean_display_name(name: &str) -> String {
    let mut n = name.replace('\\', "/");
    if let Some(slash) = n.rfind('/') { n = n[slash+1..].to_string(); }
    let n = n.trim().to_string();
    if n.is_empty() { "model.gguf".to_string() } else { n }
}

pub fn clamp_ctx(ctx: i32) -> i32 { if ctx < 512 { 512 } else { ctx } }
pub fn clamp_threads(t: i32) -> i32 { if t < 1 { 1 } else { t } }
pub fn clamp_max_tokens(v: i32, def: i32) -> i32 { if v <= 0 { def } else { v } }

/// Mirror of ChatClient.templateFor.
pub fn template_for(template: &str, model: &str) -> String {
    let t = template.to_lowercase();
    if t != "auto" {
        return t;
    }
    let m = model.to_lowercase();
    if m.contains("gemma") { return "gemma".to_string(); }
    if m.contains("phi-3") || m.contains("phi3") { return "phi".to_string(); }
    if m.contains("llama-3") || m.contains("llama3") || m.contains("llama-3.2") { return "llama3".to_string(); }
    if m.contains("llama-2") || m.contains("llama2") { return "llama2".to_string(); }
    "chatml".to_string()
}

/// Mirror of ChatClient.fitToContext (UTF-16 code-unit budgeting, like Java String.length/substring).
pub fn fit_to_context(prompt: &str, ctx: i32, max_tokens: i32) -> String {
    if prompt.is_empty() { return String::new(); }
    let budget = std::cmp::max(512, ctx - std::cmp::max(64, max_tokens) - 48);
    let max_chars = (budget * 3) as usize;
    let units: Vec<u16> = prompt.encode_utf16().collect();
    if units.len() <= max_chars { return prompt.to_string(); }
    let mut keep_start = ((max_chars as f64) * 0.35) as usize;
    let mut keep_end = max_chars.saturating_sub(keep_start).saturating_sub(40);
    if keep_end < 256 {
        keep_start = std::cmp::max(128usize, max_chars / 3);
        keep_end = max_chars.saturating_sub(keep_start).saturating_sub(40);
    }
    let head_len = std::cmp::min(keep_start, units.len());
    let tail_len = std::cmp::min(keep_end, units.len());
    let head = String::from_utf16_lossy(&units[..head_len]);
    let tail_start = units.len().saturating_sub(tail_len);
    let tail = String::from_utf16_lossy(&units[tail_start..]);
    format!("{}\n\n[... middle of the conversation omitted to fit the context ...]\n\n{}", head, tail)
}

/// Gallery image extension check (ImageClient.gallery).
pub fn is_gallery_image_name(name: &str) -> bool {
    let n = name.to_lowercase();
    n.ends_with(".png") || n.ends_with(".jpg") || n.ends_with(".jpeg") || n.ends_with(".webp")
}

/// Mirror of Bridge.isImageFile (HF image file filtering).
pub fn is_image_file(name: &str) -> bool {
    let n = name.to_lowercase();
    let hints = [
        "stable-diffusion", "stable_diffusion", "sdxl", "sd1", "sd2", "sd3",
        "flux", "diffusion", "qwen-image", "qwen_image", "pixart", "kolors",
        "hidream", "z-image", "z_image", "wan2",
    ];
    hints.iter().any(|h| n.contains(h))
}

/// Pure part of ImageClient.effectiveBackend: map the UI choice to a
/// --backend spec given whether this engine build exposes a GPU device.
/// (Probing --list-devices stays in Java; this decides what it means.)
pub fn choose_backend(choice: &str, has_gpu: bool) -> Option<String> {
    let sel = choice.trim().to_lowercase();
    match sel.as_str() {
        "" | "auto" => None,
        "cpu" => Some("cpu".to_string()),
        "gpu" => Some(if has_gpu { "gpu" } else { "cpu" }.to_string()),
        "both" => Some(
            if has_gpu {
                "diffusion=gpu,te=cpu,vae=cpu"
            } else {
                "cpu"
            }
            .to_string(),
        ),
        other => Some(other.to_string()),
    }
}


// ---------------- HF JSON parsing (Bridge.hfSearch / hfFiles) ----------------
// Pure ports of the Bridge.hfSearch / Bridge.hfFiles response parsing.
// Java fallback stays in Bridge; these are used when the Rust core is loaded.

/// A model from the Hugging Face /api/models search response.
pub struct HfModel {
    pub id: String,
    pub downloads: u64,
    pub likes: u64,
    pub tags: Vec<String>,
    pub files: Vec<HfFile>,
    pub gated: bool,
    pub pipeline_tag: String,
}

/// A file from a model's siblings list (blobs=true response).
pub struct HfFile {
    pub filename: String,
    pub size: u64,
    pub download_url: String,
    pub format: String,
}

fn hf_file_format(name: &str) -> &'static str {
    let n = name.trim().to_lowercase();
    if n.ends_with(".gguf") {
        "GGUF"
    } else if n.ends_with(".tflite") || n.ends_with(".litertlm") {
        "LiteRT"
    } else {
        "Other"
    }
}

/// Percent-encode a filename for use as a URL path segment
/// (matches Java Uri.encode(name, "/") closely enough for HF file names).
fn hf_url_encode(name: &str) -> String {
    let mut out = String::new();
    for b in name.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' | b'/' => {
                out.push(b as char);
            }
            _ => out.push_str(&format!("%{:02X}", b)),
        }
    }
    out
}

/// Parse the HF /api/models search JSON (array of model objects).
pub fn parse_hf_search(json: &str) -> Result<Vec<HfModel>, String> {
    let v: serde_json::Value = serde_json::from_str(json).map_err(|e| e.to_string())?;
    let arr = v.as_array().ok_or_else(|| "expected JSON array".to_string())?;
    let mut out = Vec::new();
    for item in arr {
        let obj = match item.as_object() {
            Some(o) => o,
            None => continue,
        };
        let id = obj.get("id").and_then(|x| x.as_str()).unwrap_or("").to_string();
        let downloads = obj.get("downloads").and_then(|x| x.as_u64()).unwrap_or(0);
        let likes = obj.get("likes").and_then(|x| x.as_u64()).unwrap_or(0);
        let gated = obj.get("gated").and_then(|x| x.as_bool()).unwrap_or(false);
        let pipeline_tag = obj.get("pipeline_tag").and_then(|x| x.as_str()).unwrap_or("").to_string();
        let tags: Vec<String> = match obj.get("tags").and_then(|x| x.as_array()) {
            Some(a) => a.iter().filter_map(|t| t.as_str().map(|s| s.to_string())).collect(),
            None => Vec::new(),
        };
        out.push(HfModel {
            id,
            downloads,
            likes,
            tags,
            files: Vec::new(),
            gated,
            pipeline_tag,
        });
    }
    Ok(out)
}

/// Parse a model JSON object (from /api/models/<id>?blobs=true) into files.
pub fn parse_hf_files(json: &str, model_id: &str) -> Result<Vec<HfFile>, String> {
    let v: serde_json::Value = serde_json::from_str(json).map_err(|e| e.to_string())?;
    let obj = v
        .as_object()
        .ok_or_else(|| "expected JSON object".to_string())?;
    let siblings = match obj.get("siblings") {
        Some(s) => s.as_array().ok_or_else(|| "siblings must be an array".to_string())?,
        None => return Ok(Vec::new()),
    };
    let mut out = Vec::new();
    for s in siblings {
        let so = match s.as_object() {
            Some(o) => o,
            None => continue,
        };
        let name = so
            .get("rfilename")
            .and_then(|x| x.as_str())
            .or_else(|| so.get("filename").and_then(|x| x.as_str()))
            .unwrap_or("")
            .to_string();
        let fmt = hf_file_format(&name);
        if fmt == "Other" {
            continue; // Java: skip files whose format is Unknown
        }
        let mut size = so.get("size").and_then(|x| x.as_u64()).unwrap_or(0);
        if let Some(lfs) = so.get("lfs").and_then(|x| x.as_object()) {
            if let Some(l) = lfs.get("size").and_then(|x| x.as_u64()) {
                size = l;
            }
        }
        let url = format!(
            "https://huggingface.co/{}/resolve/main/{}?download=true",
            model_id,
            hf_url_encode(&name)
        );
        out.push(HfFile {
            filename: name,
            size,
            download_url: url,
            format: fmt.to_string(),
        });
    }
    Ok(out)
}

/// Keep only GGUF / LiteRT files (drop .bin, .md, etc.) and sort by size ascending.
pub fn filter_gguf_litert(mut files: Vec<HfFile>) -> Vec<HfFile> {
    files.retain(|f| f.format == "GGUF" || f.format == "LiteRT");
    files.sort_by_key(|f| f.size);
    files
}

fn hf_model_to_json(m: &HfModel) -> serde_json::Value {
    serde_json::json!({
        "id": m.id,
        "downloads": m.downloads,
        "likes": m.likes,
        "gated": m.gated,
        "tags": m.tags,
        "pipeline_tag": m.pipeline_tag,
    })
}

fn hf_file_to_json(f: &HfFile) -> serde_json::Value {
    serde_json::json!({
        "filename": f.filename,
        "size": f.size,
        "download_url": f.download_url,
        "format": f.format,
    })
}

fn hf_models_to_json(models: &[HfModel]) -> String {
    let arr: Vec<serde_json::Value> = models.iter().map(hf_model_to_json).collect();
    serde_json::to_string(&arr).unwrap_or_else(|_| "[]".to_string())
}

fn hf_files_to_json(files: &[HfFile]) -> String {
    let arr: Vec<serde_json::Value> = files.iter().map(hf_file_to_json).collect();
    serde_json::to_string(&arr).unwrap_or_else(|_| "[]".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn format_cases() {
        assert_eq!(format_of(Some("model.GGUF")), "GGUF");
        assert_eq!(format_of(Some("model.tflite")), "LiteRT");
        assert_eq!(format_of(Some("model.litertlm")), "LiteRT");
        assert_eq!(format_of(Some("model.xnnpack_cache")), "Unknown");
        assert_eq!(format_of(Some("readme.md")), "Unknown");
        assert_eq!(format_of(None), "Unknown");
    }

    #[test]
    fn sanitize_cases() {
        assert_eq!(sanitize(Some("/a/b/My Model (Q4).gguf")), "My Model (Q4).gguf");
        assert_eq!(sanitize(Some("weird|name?.gguf")), "weird_name_.gguf");
        assert_eq!(sanitize(Some("")), "model.gguf");
        assert_eq!(sanitize(None), "model.gguf");
        assert_eq!(sanitize(Some("noext")), "noext.gguf");
        assert_eq!(sanitize(Some("cache.xnnpack_cache")), "cache.xnnpack_cache");
        assert_eq!(sanitize(Some("C:\\models\\a b.gguf")), "a b.gguf");
    }

    #[test]
    fn human_cases() {
        assert_eq!(human(0), "0 B");
        assert_eq!(human(512), "512 B");
        assert_eq!(human(1024), "1 KB");
        assert_eq!(human(1536), "2 KB");
        assert_eq!(human(1024 * 1024), "1 MB");
        assert_eq!(human(5 * 1024 * 1024 / 2), "3 MB"); // 2.5 MB -> HALF_UP 3
        assert_eq!(human(1073741824), "1.00 GB");
        assert_eq!(human(1610612736), "1.50 GB");
    }

    #[test]
    fn backend_cases() {
        assert_eq!(choose_backend("auto", true), None);
        assert_eq!(choose_backend("", false), None);
        assert_eq!(choose_backend("cpu", true), Some("cpu".into()));
        assert_eq!(choose_backend("gpu", true), Some("gpu".into()));
        assert_eq!(choose_backend("gpu", false), Some("cpu".into()));
        assert_eq!(
            choose_backend("both", true),
            Some("diffusion=gpu,te=cpu,vae=cpu".into())
        );
        assert_eq!(choose_backend("both", false), Some("cpu".into()));
        assert_eq!(choose_backend("Vulkan0", false), Some("vulkan0".into()));
    }

    #[test]
    fn image_repo_cases() {
        assert!(is_image_repo("stabilityai/stable-diffusion-xl-base-1.0", "", ""));
        assert!(is_image_repo("foo/bar", "text-to-image", ""));
        assert!(is_image_repo("foo/bar", "", "diffusion"));
        assert!(is_image_repo("Acme/Qwen-Image-GGUF", "", ""));
        assert!(!is_image_repo("meta-llama/Llama-3-8B-GGUF", "text-generation", "llm"));
        assert!(!is_image_repo("bartowski/gemma-2-2b-it-GGUF", "", ""));
    }

    #[test]
    fn normalize_cache_name_cases() {
        assert_eq!(normalize_cache_name(Some("foo.xnnpack_cache")), "foo.xnnpack_cache");
        assert_eq!(normalize_cache_name(Some("foo.xnnpack_cache.gguf")), "foo.xnnpack_cache");
        assert_eq!(normalize_cache_name(Some("FOO.XNNPACK_CACHE.tmp")), "FOO.XNNPACK_CACHE");
        assert_eq!(normalize_cache_name(Some("model.gguf")), "model.gguf");
        assert_eq!(normalize_cache_name(None), "model.xnnpack_cache");
    }

    #[test]
    fn gguf_arch_support_cases() {
        assert_eq!(gguf_arch_support("llama"), "ok");
        assert_eq!(gguf_arch_support("qwen2"), "ok");
        assert_eq!(gguf_arch_support("gemma3"), "ok");
        assert_eq!(gguf_arch_support(""), "ok");
        assert_eq!(gguf_arch_support("flux1"), "diffusion");
        assert_eq!(gguf_arch_support("sdxl"), "diffusion");
        assert_eq!(gguf_arch_support("aura"), "auraflow");
        assert_eq!(gguf_arch_support("auraflow"), "auraflow");
        assert_eq!(gguf_arch_support("mamba"), "unsupported");
    }

    #[test]
    fn stops_json_cases() {
        assert_eq!(stops_json("auto", "gemma-2b"), "[\"<end_of_turn>\",\"<start_of_turn>\",\"\\nUser:\",\"\\nuser:\"]");
        assert_eq!(stops_json("auto", "llama-3-8b"), "[\"<|eot_id|>\",\"<|end_of_text|>\",\"\\nUser:\",\"\\nuser:\"]");
        assert_eq!(stops_json("auto", "qwen"), "[\"<|im_end|>\",\"<|im_start|>\",\"\\nUser:\",\"\\nuser:\"]");
    }

    #[test]
    fn clean_display_name_cases() {
        assert_eq!(clean_display_name("content://x/y/My%20Model.gguf"), "My%20Model.gguf");
        assert_eq!(clean_display_name("/sdcard/Download/foo.gguf"), "foo.gguf");
        assert_eq!(clean_display_name("C:\\models\\bar.gguf"), "bar.gguf");
        assert_eq!(clean_display_name(""), "model.gguf");
        assert_eq!(clean_display_name("   "), "model.gguf");
    }

    #[test]
    fn clamp_basic_cases() {
        assert_eq!(clamp_ctx(128), 512);
        assert_eq!(clamp_ctx(4096), 4096);
        assert_eq!(clamp_threads(0), 1);
        assert_eq!(clamp_threads(4), 4);
        assert_eq!(clamp_max_tokens(0, 512), 512);
        assert_eq!(clamp_max_tokens(256, 512), 256);
    }

    #[test]
    fn template_for_cases() {
        assert_eq!(template_for("auto", "gemma-2b-it.gguf"), "gemma");
        assert_eq!(template_for("auto", "Phi-3-mini.gguf"), "phi");
        assert_eq!(template_for("auto", "Llama-3.2-1B.gguf"), "llama3");
        assert_eq!(template_for("auto", "llama2-7b.gguf"), "llama2");
        assert_eq!(template_for("auto", "qwen2.gguf"), "chatml");
        assert_eq!(template_for("chatml", "gemma.gguf"), "chatml");
    }

    #[test]
    fn fit_to_context_cases() {
        let short = "hello world";
        assert_eq!(fit_to_context(short, 4096, 512), short);
        let p = "A".repeat(6000);
        let out = fit_to_context(&p, 512, 128); // budget 320*3=960 chars
        assert!(out.contains("[... middle of the conversation omitted to fit the context ...]"));
        assert!(out.len() < p.len());
        assert!(out.starts_with("AAA"));
        assert!(out.ends_with("AAA"));
    }

    #[test]
    fn clamp_parse_cases() {
        assert_eq!(clamp_i32(5, 0, 10), 5);
        assert_eq!(clamp_i32(-1, 0, 10), 0);
        assert_eq!(clamp_i32(99, 0, 10), 10);
        assert_eq!(parse_percent("progress 42%"), 42);
        assert_eq!(parse_percent(" 100 % done"), 100);
        assert_eq!(parse_percent("nope"), -1);
        assert_eq!(parse_percent("step 7/10"), -1);
        assert_eq!(parse_percent("999%"), 100); // 3 digits parsed then clamped
    }

    #[test]
    fn download_active_match_cases() {
        assert!(download_active_match("downloading", "a.gguf", "u1", "a.gguf", "u2"));
        assert!(download_active_match("paused", "b.gguf", "u1", "x.gguf", "u1"));
        assert!(!download_active_match("done", "a.gguf", "u1", "a.gguf", "u1"));
        assert!(!download_active_match("error", "a.gguf", "u1", "a.gguf", "u1"));
        assert!(!download_active_match("downloading", "a.gguf", "u1", "b.gguf", ""));
    }

    #[test]
    fn gallery_image_cases() {
        assert!(is_gallery_image_name("a.png"));
        assert!(is_gallery_image_name("b.JPG"));
        assert!(is_gallery_image_name("c.webp"));
        assert!(!is_gallery_image_name("d.txt"));
    }

    #[test]
    fn download_block_cases() {
        assert_eq!(download_block_reason(true, false, false), "cache");
        assert_eq!(download_block_reason(false, true, false), "exists");
        assert_eq!(download_block_reason(false, false, true), "active");
        assert_eq!(download_block_reason(false, false, false), "ok");
        // priority: cache > exists > active
        assert_eq!(download_block_reason(true, true, true), "cache");
        assert_eq!(download_block_reason(false, true, true), "exists");
    }

    #[test]
    fn image_kind_cases() {
        assert_eq!(image_kind("", "stable-diffusion-v1-5-Q4_0.gguf"), "image");
        assert_eq!(image_kind("flux1", "model.gguf"), "image");
        assert_eq!(image_kind("", "llama-3.gguf"), "text");
        assert_eq!(image_kind("aura", "x.gguf"), "image-unsupported");
        assert_eq!(image_kind("", "auraflow-model.gguf"), "image-unsupported");
        assert_eq!(image_kind("", "sd-v1-5-pruned.gguf"), "text"); // mirrors Java (no matching hint token)
    }

    #[test]
    fn image_file_cases() {
        // mirror Java Bridge.isImageFileJava behavior
        assert!(is_image_file("sdxl-base-1.0.Q4_0.gguf"));
        assert!(is_image_file("stable-diffusion-v1-5-Q4_0.gguf"));
        assert!(is_image_file("flux1-dev-q4_0.gguf"));
        assert!(is_image_file("QWEN_IMAGE-model.gguf"));
        assert!(!is_image_file("sd-v1-5-pruned.gguf")); // Java hint misses this form (sd1 hint absent as token)
        assert!(!is_image_file("llama-3-8b-q4_k_m.gguf"));
        assert!(!is_image_file("README.md"));
    }
}

// ---------------- JNI bridge (called from ai.venomstudio.RustCore) ----------------

use jni::JNIEnv;
use jni::objects::{JClass, JString};
use jni::sys::jstring;

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let out = env
        .new_string("venomcore-rust-0.1.0")
        .expect("new_string failed")
        .into_raw();
    out
}

fn jstr(env: &mut JNIEnv, input: JString) -> String {
    if input.is_null() { return String::new(); }
    env.get_string(&input).map(|v| v.into()).unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeSanitize(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
) -> jstring {
    let s = jstr(&mut env, input);
    env.new_string(sanitize(Some(&s))).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeFormatOf(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
) -> jstring {
    let s = jstr(&mut env, input);
    env.new_string(format_of(Some(&s))).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeIsCacheFile(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
) -> bool {
    let s = jstr(&mut env, input);
    is_cache_file(Some(&s))
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeHuman(
    mut env: JNIEnv,
    _class: JClass,
    bytes: i64,
) -> jstring {
    env.new_string(human(bytes)).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeChooseBackend(
    mut env: JNIEnv,
    _class: JClass,
    choice: JString,
    has_gpu: bool,
) -> jstring {
    let s = jstr(&mut env, choice);
    let out = choose_backend(&s, has_gpu).unwrap_or_default();
    env.new_string(out).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeIsImageRepo(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
    pipeline_tag: JString,
    tags: JString,
) -> bool {
    let id = jstr(&mut env, id);
    let pipeline_tag = jstr(&mut env, pipeline_tag);
    let tags = jstr(&mut env, tags);
    is_image_repo(&id, &pipeline_tag, &tags)
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeIsImageFile(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> bool {
    let name = jstr(&mut env, name);
    is_image_file(&name)
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeImageKind(
    mut env: JNIEnv,
    _class: JClass,
    arch: JString,
    name: JString,
) -> jstring {
    let arch = jstr(&mut env, arch);
    let name = jstr(&mut env, name);
    env.new_string(image_kind(&arch, &name)).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeDownloadBlockReason(
    mut env: JNIEnv,
    _class: JClass,
    is_cache: bool,
    exists: bool,
    active_same: bool,
) -> jstring {
    let out = download_block_reason(is_cache, exists, active_same);
    env.new_string(out).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeNormalizeCacheName(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jstring {
    let s = jstr(&mut env, name);
    env.new_string(normalize_cache_name(Some(&s))).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeIsGalleryImageName(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> bool {
    let s = jstr(&mut env, name);
    is_gallery_image_name(&s)
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeClampI32(
    _env: JNIEnv,
    _class: JClass,
    v: i32,
    lo: i32,
    hi: i32,
) -> i32 {
    clamp_i32(v, lo, hi)
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeParsePercent(
    mut env: JNIEnv,
    _class: JClass,
    line: JString,
) -> i32 {
    let s = jstr(&mut env, line);
    parse_percent(&s)
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeDownloadActiveMatch(
    mut env: JNIEnv,
    _class: JClass,
    task_state: JString,
    task_name: JString,
    task_url: JString,
    wanted_clean_name: JString,
    wanted_url: JString,
) -> bool {
    let a = jstr(&mut env, task_state);
    let b = jstr(&mut env, task_name);
    let c = jstr(&mut env, task_url);
    let d = jstr(&mut env, wanted_clean_name);
    let e = jstr(&mut env, wanted_url);
    download_active_match(&a, &b, &c, &d, &e)
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeTemplateFor(
    mut env: JNIEnv,
    _class: JClass,
    template: JString,
    model: JString,
) -> jstring {
    let t = jstr(&mut env, template);
    let m = jstr(&mut env, model);
    env.new_string(template_for(&t, &m)).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeGgufArchSupport(
    mut env: JNIEnv,
    _class: JClass,
    arch: JString,
) -> jstring {
    let a = jstr(&mut env, arch);
    env.new_string(gguf_arch_support(&a)).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeFitToContext(
    mut env: JNIEnv,
    _class: JClass,
    prompt: JString,
    ctx: i32,
    max_tokens: i32,
) -> jstring {
    let p = jstr(&mut env, prompt);
    env.new_string(fit_to_context(&p, ctx, max_tokens)).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeStopsJson(
    mut env: JNIEnv,
    _class: JClass,
    template: JString,
    model: JString,
) -> jstring {
    let t = jstr(&mut env, template);
    let m = jstr(&mut env, model);
    env.new_string(stops_json(&t, &m)).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeCleanDisplayName(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jstring {
    let s = jstr(&mut env, name);
    env.new_string(clean_display_name(&s)).expect("new_string failed").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeClampCtx(_env: JNIEnv, _class: JClass, v: i32) -> i32 { clamp_ctx(v) }
#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeClampThreads(_env: JNIEnv, _class: JClass, v: i32) -> i32 { clamp_threads(v) }
#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeClampMaxTokens(_env: JNIEnv, _class: JClass, v: i32, def: i32) -> i32 { clamp_max_tokens(v, def) }

// MediaTek GED exposes GPU load / DVFS frequency through the /proc/ged ioctl.
// Its SELinux label (proc_ged) explicitly allows ordinary apps to open it and
// issue the GED bridge ioctls, so this works without root or sysfs access.
#[repr(C)]
struct GedBridgePackage {
    ui32_function_id: u32,
    i32_size: i32,
    pv_param_in: *mut core::ffi::c_void,
    i32_in_buffer_size: i32,
    pv_param_out: *mut core::ffi::c_void,
    i32_out_buffer_size: i32,
}

fn ged_query(query_type: i32) -> Option<i64> {
    use std::fs::File;
    use std::os::fd::AsRawFd;

    extern "C" {
        fn ioctl(fd: i32, request: u64, ...) -> i32;
    }

    // _IOWR('g', GED_BRIDGE_COMMAND_QUERY_INFO=5, struct GED_BRIDGE_PACKAGE).
    // The package is 40 bytes on 64-bit; newer GED kernels require the function
    // id field to equal the full ioctl request, older ones only read its low
    // command number, so the same value works for both.
    const GED_QUERY_INFO_IOCTL: u64 = 0xC028_6705;
    let file = File::open("/proc/ged").ok()?;
    let mut input = query_type;
    let mut output: u64 = 0;
    let mut pkg = GedBridgePackage {
        ui32_function_id: GED_QUERY_INFO_IOCTL as u32,
        i32_size: std::mem::size_of::<GedBridgePackage>() as i32,
        pv_param_in: &mut input as *mut i32 as *mut core::ffi::c_void,
        i32_in_buffer_size: std::mem::size_of::<i32>() as i32,
        pv_param_out: &mut output as *mut u64 as *mut core::ffi::c_void,
        i32_out_buffer_size: std::mem::size_of::<u64>() as i32,
    };
    let rc = unsafe { ioctl(file.as_raw_fd(), GED_QUERY_INFO_IOCTL, &mut pkg as *mut GedBridgePackage) };
    if rc != 0 { return None; }
    Some(output as i64)
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeGedQuery(
    _env: JNIEnv,
    _class: JClass,
    query_type: i32,
) -> i64 {
    ged_query(query_type).unwrap_or(i64::MIN)
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_hfParseSearch(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
) -> jstring {
    let s = jstr(&mut env, json);
    match parse_hf_search(&s) {
        Ok(models) => env.new_string(hf_models_to_json(&models)).expect("new_string failed").into_raw(),
        Err(e) => env.new_string(serde_json::json!({ "error": e }).to_string()).expect("new_string failed").into_raw(),
    }
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_hfParseFiles(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
    model_id: JString,
) -> jstring {
    let s = jstr(&mut env, json);
    let mid = jstr(&mut env, model_id);
    match parse_hf_files(&s, &mid) {
        Ok(files) => env.new_string(hf_files_to_json(&files)).expect("new_string failed").into_raw(),
        Err(e) => env.new_string(serde_json::json!({ "error": e }).to_string()).expect("new_string failed").into_raw(),
    }
}

#[cfg(test)]
mod hf_tests {
    use super::*;

    fn search_json() -> String {
        r#"[{"id":"Qwen/Qwen2-7B","downloads":12345,"likes":99,"gated":false,"tags":["gguf","llama.cpp"]},
            {"id":"black-forest-labs/FLUX.1-schnell","downloads":5,"likes":1,"gated":false,"tags":["diffusion"]}]"#
            .to_string()
    }

    #[test]
    fn parse_search_valid() {
        let v: Vec<HfModel> = parse_hf_search(&search_json()).unwrap();
        assert_eq!(v.len(), 2);
        assert_eq!(v[0].id, "Qwen/Qwen2-7B");
        assert_eq!(v[0].downloads, 12345);
        assert_eq!(v[0].likes, 99);
        assert!(v[0].tags.iter().any(|t| t == "gguf"));
        assert!(!v[0].gated);
        assert!(v[0].files.is_empty());
        assert_eq!(v[1].id, "black-forest-labs/FLUX.1-schnell");
        assert_eq!(v[1].tags.len(), 1);
        assert_eq!(v[1].downloads, 5);
        assert_eq!(v[0].pipeline_tag, "");
    }

    #[test]
    fn parse_search_pipeline_tag() {
        let json = r#"[{"id":"a/b","downloads":1,"likes":0,"gated":false,"pipeline_tag":"text-to-image","tags":[]}]"#;
        let v = parse_hf_search(json).unwrap();
        assert_eq!(v.len(), 1);
        assert_eq!(v[0].pipeline_tag, "text-to-image");
    }

    #[test]
    fn parse_search_empty() {
        let v = parse_hf_search("[]").unwrap();
        assert!(v.is_empty());
    }

    #[test]
    fn parse_search_malformed() {
        assert!(parse_hf_search("{bad json").is_err());
    }

    #[test]
    fn parse_files_gguf_filter() {
        let json = r#"{"id":"x/y","siblings":[
            {"rfilename":"model.gguf","size":2048},
            {"rfilename":"notes.bin","size":10},
            {"rfilename":"README.md","size":5},
            {"filename":"model.tflite","size":100}
        ]}"#;
        let files = parse_hf_files(json, "x/y").unwrap();
        // .bin and .md are skipped (Unknown format); .gguf and .tflite are kept
        assert_eq!(files.len(), 2);
        assert_eq!(files[0].filename, "model.gguf");
        assert_eq!(files[0].format, "GGUF");
        assert_eq!(files[0].size, 2048);
        assert!(files[0].download_url.contains("resolve/main/model.gguf"));
        assert_eq!(files[1].filename, "model.tflite");
        assert_eq!(files[1].format, "LiteRT");
    }

    #[test]
    fn filter_gguf_litert_keeps_and_sorts() {
        let files = vec![
            HfFile { filename: "b.gguf".into(), size: 500, download_url: "u".into(), format: "GGUF".into() },
            HfFile { filename: "a.bin".into(), size: 1, download_url: "u".into(), format: "Other".into() },
            HfFile { filename: "c.tflite".into(), size: 100, download_url: "u".into(), format: "LiteRT".into() },
            HfFile { filename: "d.md".into(), size: 2, download_url: "u".into(), format: "Other".into() },
        ];
        let kept = filter_gguf_litert(files);
        assert_eq!(kept.len(), 2);
        assert_eq!(kept[0].filename, "c.tflite");
        assert_eq!(kept[1].filename, "b.gguf");
    }
}
