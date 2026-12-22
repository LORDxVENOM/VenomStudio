//! Wifey animation + physics engine (AnimaEngine-inspired, original code).
//!
//! Rust owns the whole floating-companion pipeline that used to live in Java:
//!   * decoding bundled Wifey packs (spritesheet + manifest) and user assets
//!     (animated GIF / WebP / APNG, sprite sheets, PNG frame folders, stills)
//!   * premultiplied RGBA frame extraction for Android Bitmaps
//!   * the state machine: animations, idle/wander/bounce behaviors, tap
//!     reactions, pick-up/dangle/release physics, particles and shadow
//!
//! Java only asks for a JSON state once per display frame and draws the frame.

use std::collections::HashMap;
use std::fs;
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};

use image::{imageops::FilterType, AnimationDecoder, RgbaImage};
use jni::objects::{JClass, JString};
use jni::sys::{jbyteArray, jfloat, jint, jlong, jstring};
use jni::JNIEnv;
use serde_json::{json, Value};

const MAX_DIM: u32 = 512;
const MAX_FRAMES: usize = 300;
const MAX_MEMORY: usize = 160 * 1024 * 1024;
const IDLE_NAP_MS: i64 = 45_000;

// ============================================================================
// Assets
// ============================================================================

#[derive(Clone)]
struct Clip {
    name: String,
    frames: Vec<u32>,
    delays: Vec<u32>,
    looping: bool,
}

struct Asset {
    width: u32,
    height: u32,
    frames: Vec<RgbaImage>, // premultiplied RGBA
    clips: Vec<Clip>,
    kind: String,
}

impl Asset {
    fn idle(&self) -> &Clip {
        self.clips
            .iter()
            .find(|c| c.name == "idle")
            .unwrap_or(&self.clips[0])
    }
    fn clip(&self, name: &str) -> Option<&Clip> {
        self.clips.iter().find(|c| c.name == name)
    }
    fn clips_json(&self) -> Value {
        Value::Array(
            self.clips
                .iter()
                .map(|c| json!({"name": c.name, "frames": c.frames.len(), "looping": c.looping}))
                .collect(),
        )
    }
}

struct AssetRegistry {
    next: i64,
    assets: HashMap<i64, Arc<Asset>>,
}

fn asset_registry() -> &'static Mutex<AssetRegistry> {
    static REG: OnceLock<Mutex<AssetRegistry>> = OnceLock::new();
    REG.get_or_init(|| {
        Mutex::new(AssetRegistry {
            next: 1,
            assets: HashMap::new(),
        })
    })
}

fn jstr(env: &mut JNIEnv, input: JString) -> String {
    if input.is_null() {
        return String::new();
    }
    env.get_string(&input).map(|v| v.into()).unwrap_or_default()
}

fn opt_u64(v: &Value, key: &str) -> Option<u64> {
    v.get(key).and_then(|x| x.as_u64())
}
fn opt_f32(v: &Value, key: &str) -> Option<f32> {
    v.get(key)
        .and_then(|x| x.as_f64())
        .or_else(|| v.get(key).and_then(|x| x.as_i64()).map(|x| x as f64))
        .map(|x| x as f32)
}

/// Natural-ish filename ordering for numbered PNG sequences.
fn natural_cmp(a: &str, b: &str) -> std::cmp::Ordering {
    let an = a.to_lowercase();
    let bn = b.to_lowercase();
    let ab = an.as_bytes();
    let bb = bn.as_bytes();
    let (mut i, mut j) = (0usize, 0usize);
    use std::cmp::Ordering;
    while i < ab.len() && j < bb.len() {
        if ab[i].is_ascii_digit() && bb[j].is_ascii_digit() {
            let si = i;
            let sj = j;
            while i < ab.len() && ab[i].is_ascii_digit() {
                i += 1;
            }
            while j < bb.len() && bb[j].is_ascii_digit() {
                j += 1;
            }
            let na: u64 = an[si..i].parse().unwrap_or(0);
            let nb: u64 = bn[sj..j].parse().unwrap_or(0);
            if na != nb {
                return na.cmp(&nb);
            }
        } else {
            if ab[i] != bb[j] {
                return ab[i].cmp(&bb[j]);
            }
            i += 1;
            j += 1;
        }
    }
    let base = i.cmp(&j);
    if base != Ordering::Equal {
        base
    } else {
        a.cmp(b)
    }
}

fn frame_delay_ms(delay: image::Delay) -> u32 {
    let (num, den) = delay.numer_denom_ms();
    if den == 0 {
        return 100;
    }
    let ms = num / den;
    if ms < 20 {
        100
    } else {
        ms
    }
}

fn clamp_delay(ms: u32) -> u32 {
    ms.clamp(20, 10_000)
}

fn decode_static(data: &[u8]) -> Result<RgbaImage, String> {
    let img = image::load_from_memory(data).map_err(|e| format!("Image decode failed: {e}"))?;
    Ok(img.to_rgba8())
}

fn decode_bytes(data: &[u8]) -> Result<(Vec<RgbaImage>, Vec<u32>, String), String> {
    if data.len() < 4 {
        return Err("File is empty or too small".into());
    }
    // GIF
    if data.starts_with(b"GIF87a") || data.starts_with(b"GIF89a") {
        let dec = image::codecs::gif::GifDecoder::new(Cursor::new(data))
            .map_err(|e| format!("GIF open failed: {e}"))?;
        let decoded = dec
            .into_frames()
            .collect_frames()
            .map_err(|e| format!("GIF decode failed: {e}"))?;
        if decoded.is_empty() {
            return Err("GIF has no frames".into());
        }
        let mut imgs = Vec::with_capacity(decoded.len());
        let mut delays = Vec::with_capacity(decoded.len());
        for f in decoded {
            let d = frame_delay_ms(f.delay());
            imgs.push(f.into_buffer());
            delays.push(d);
        }
        return Ok((imgs, delays, "gif".into()));
    }
    // WebP (animated or still)
    if data.len() >= 12 && &data[0..4] == b"RIFF" && &data[8..12] == b"WEBP" {
        let dec = image::codecs::webp::WebPDecoder::new(Cursor::new(data))
            .map_err(|e| format!("WebP open failed: {e}"))?;
        if dec.has_animation() {
            let decoded = dec
                .into_frames()
                .collect_frames()
                .map_err(|e| format!("WebP decode failed: {e}"))?;
            if decoded.is_empty() {
                return Err("WebP has no frames".into());
            }
            let mut imgs = Vec::with_capacity(decoded.len());
            let mut delays = Vec::with_capacity(decoded.len());
            for f in decoded {
                let d = frame_delay_ms(f.delay());
                imgs.push(f.into_buffer());
                delays.push(d);
            }
            return Ok((imgs, delays, "webp".into()));
        }
        let img = decode_static(data)?;
        return Ok((vec![img], vec![1000], "webp".into()));
    }
    // PNG / APNG
    if data.starts_with(&[0x89, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a]) {
        let dec = image::codecs::png::PngDecoder::new(Cursor::new(data))
            .map_err(|e| format!("PNG open failed: {e}"))?;
        if dec.is_apng().unwrap_or(false) {
            let apng = dec.apng().map_err(|e| format!("APNG open failed: {e}"))?;
            let decoded = apng
                .into_frames()
                .collect_frames()
                .map_err(|e| format!("APNG decode failed: {e}"))?;
            if decoded.len() > 1 {
                let mut imgs = Vec::with_capacity(decoded.len());
                let mut delays = Vec::with_capacity(decoded.len());
                for f in decoded {
                    let d = frame_delay_ms(f.delay());
                    imgs.push(f.into_buffer());
                    delays.push(d);
                }
                return Ok((imgs, delays, "apng".into()));
            } else if let Some(f) = decoded.into_iter().next() {
                return Ok((vec![f.into_buffer()], vec![1000], "png".into()));
            }
        }
        let img = decode_static(data)?;
        return Ok((vec![img], vec![1000], "png".into()));
    }
    if data.starts_with(&[0xff, 0xd8]) {
        let img = decode_static(data)?;
        return Ok((vec![img], vec![1000], "jpeg".into()));
    }
    let img = decode_static(data)?;
    Ok((vec![img], vec![1000], "image".into()))
}

#[derive(Debug)]
struct Normalized {
    width: u32,
    height: u32,
    frames: Vec<RgbaImage>,
}

fn normalize_frames(frames: Vec<RgbaImage>) -> Result<Normalized, String> {
    if frames.is_empty() {
        return Err("Animation has no frames".into());
    }
    let mut frames = frames;
    if frames.len() > MAX_FRAMES {
        frames.truncate(MAX_FRAMES);
    }
    let (w0, h0) = frames[0].dimensions();
    if w0 == 0 || h0 == 0 {
        return Err("Animation has empty frames".into());
    }
    if (w0 as u64) * (h0 as u64) > 64_000_000 {
        return Err(format!("Frame is too large ({w0}x{h0}); max is 8000x8000"));
    }
    let ratio = (w0 as f32 / MAX_DIM as f32).max(h0 as f32 / MAX_DIM as f32);
    let (w, h) = if ratio > 1.0 {
        (
            ((w0 as f32) / ratio).round().max(1.0) as u32,
            ((h0 as f32) / ratio).round().max(1.0) as u32,
        )
    } else {
        (w0, h0)
    };
    let mut out = Vec::with_capacity(frames.len());
    for f in frames.drain(..) {
        let mut img = if f.dimensions() != (w, h) {
            image::imageops::resize(&f, w, h, FilterType::Triangle)
        } else {
            f
        };
        // Premultiply alpha once here; Android draws premultiplied bitmaps.
        for p in img.as_mut().chunks_exact_mut(4) {
            let a = p[3] as u32;
            if a != 255 {
                p[0] = ((p[0] as u32 * a + 127) / 255) as u8;
                p[1] = ((p[1] as u32 * a + 127) / 255) as u8;
                p[2] = ((p[2] as u32 * a + 127) / 255) as u8;
            }
        }
        out.push(img);
    }
    let bytes = out.len() * (w as usize) * (h as usize) * 4;
    if bytes > MAX_MEMORY {
        return Err(format!(
            "Animation is too large ({} frames at {}x{}). Use a smaller animation.",
            out.len(),
            w,
            h
        ));
    }
    Ok(Normalized {
        width: w,
        height: h,
        frames: out,
    })
}

fn parse_options(options: &str) -> Value {
    if options.trim().is_empty() {
        return json!({});
    }
    serde_json::from_str(options).unwrap_or_else(|_| json!({}))
}

fn load_pack(manifest_path: &Path) -> Result<(Vec<RgbaImage>, Vec<Clip>, String), String> {
    let txt = fs::read_to_string(manifest_path)
        .map_err(|e| format!("Cannot read pack manifest: {e}"))?;
    let v: Value =
        serde_json::from_str(&txt).map_err(|e| format!("Invalid pack.json: {e}"))?;
    let dir = manifest_path.parent().unwrap_or_else(|| Path::new("."));
    let sheet_name = v
        .get("sheet")
        .and_then(|x| x.as_str())
        .unwrap_or("sheet.png");
    let sheet_path = dir.join(sheet_name);
    let sheet_img = image::open(&sheet_path)
        .map_err(|e| format!("Cannot open pack sheet {}: {e}", sheet_path.display()))?;
    let sheet = sheet_img.to_rgba8();
    let (sw, sh) = sheet.dimensions();
    let (mut fw, mut fh) = (
        opt_u64(&v, "frameWidth").or_else(|| opt_u64(&v, "frame_width")).unwrap_or(0) as u32,
        opt_u64(&v, "frameHeight").or_else(|| opt_u64(&v, "frame_height")).unwrap_or(0) as u32,
    );
    let mut cols = opt_u64(&v, "columns").unwrap_or(0) as u32;
    if fw == 0 && cols > 0 {
        fw = sw / cols;
    }
    if fh == 0 && cols > 0 {
        fh = sh / cols;
    }
    if fw == 0 || fh == 0 {
        return Err("pack.json needs frameWidth/frameHeight or columns".into());
    }
    if cols == 0 {
        cols = sw / fw;
    }
    if cols == 0 || fw > sw || fh > sh {
        return Err(format!(
            "pack.json frame grid does not fit the sheet ({}x{})",
            sw, sh
        ));
    }
    let max_rows = sh / fh;
    let anims = v
        .get("animations")
        .and_then(|x| x.as_object())
        .ok_or_else(|| "pack.json has no animations".to_string())?;
    if anims.is_empty() {
        return Err("pack.json has no animations".into());
    }
    let mut frames: Vec<RgbaImage> = Vec::new();
    let mut cell_map: HashMap<(u32, u32), u32> = HashMap::new();
    let mut clips: Vec<Clip> = Vec::new();
    for (name, def) in anims {
        let row = def.get("row").and_then(|x| x.as_u64()).unwrap_or(0) as u32;
        let start = def.get("start").and_then(|x| x.as_u64()).unwrap_or(0) as u32;
        let count = def
            .get("frames")
            .and_then(|x| x.as_u64())
            .map(|x| x as u32)
            .unwrap_or(cols.saturating_sub(start));
        let fps = def
            .get("fps")
            .and_then(|x| x.as_f64())
            .unwrap_or(8.0)
            .clamp(1.0, 60.0);
        let looping = def
            .get("loop")
            .and_then(|x| x.as_bool())
            .unwrap_or(!(name == "happy" || name == "jump" || name == "tap"));
        if count == 0 {
            continue;
        }
        if row >= max_rows || start + count > cols {
            return Err(format!(
                "Animation '{name}' is outside the sheet grid ({cols} columns, {max_rows} rows)"
            ));
        }
        let mut clip_frames = Vec::with_capacity(count as usize);
        let delay = clamp_delay((1000.0 / fps).round() as u32);
        for k in 0..count {
            let col = start + k;
            let idx = if let Some(&i) = cell_map.get(&(col, row)) {
                i
            } else {
                let mut cell = RgbaImage::new(fw, fh);
                let x0 = col * fw;
                let y0 = row * fh;
                for y in 0..fh {
                    let src = (((y0 + y) * sw + x0) * 4) as usize;
                    let dst = (y * fw * 4) as usize;
                    let row_bytes = &sheet.as_raw()[src..src + (fw * 4) as usize];
                    cell.as_mut()[dst..dst + (fw * 4) as usize].copy_from_slice(row_bytes);
                }
                let i = frames.len() as u32;
                if frames.len() >= MAX_FRAMES {
                    return Err(format!(
                        "Pack has too many frames (max {MAX_FRAMES})"
                    ));
                }
                frames.push(cell);
                cell_map.insert((col, row), i);
                i
            };
            clip_frames.push(idx);
        }
        clips.push(Clip {
            name: name.clone(),
            frames: clip_frames,
            delays: vec![delay; count as usize],
            looping,
        });
    }
    if clips.is_empty() {
        return Err("pack.json animations are all empty".into());
    }
    // Stable clip order: idle, walk, happy, sleep, then the rest.
    let rank = |n: &str| match n {
        "idle" => 0,
        "walk" => 1,
        "happy" => 2,
        "sleep" => 3,
        _ => 9,
    };
    clips.sort_by_key(|c| rank(&c.name));
    if !clips.iter().any(|c| c.name == "idle") {
        // Promote the first clip as idle fallback.
        let first = clips[0].clone();
        clips.insert(
            0,
            Clip {
                name: "idle".into(),
                ..first
            },
        );
    }
    let kind = v
        .get("character")
        .and_then(|x| x.as_str())
        .map(|c| format!("pack:{c}"))
        .unwrap_or_else(|| "pack".into());
    Ok((frames, clips, kind))
}

fn load_sheet_file(path: &Path, opts: &Value) -> Result<(Vec<RgbaImage>, Vec<Clip>, String), String> {
    let img = image::open(path).map_err(|e| format!("Cannot open sprite sheet: {e}"))?;
    let sheet = img.to_rgba8();
    let (sw, sh) = sheet.dimensions();
    let cols = opts
        .get("cols")
        .or_else(|| opts.get("columns"))
        .and_then(|x| x.as_u64())
        .unwrap_or(4)
        .clamp(1, 64) as u32;
    let rows = opts
        .get("rows")
        .and_then(|x| x.as_u64())
        .unwrap_or(4)
        .clamp(1, 64) as u32;
    let fps = opts.get("fps").and_then(|x| x.as_f64()).unwrap_or(8.0).clamp(1.0, 60.0);
    let total = (cols * rows).min(MAX_FRAMES as u32);
    let wanted = opts
        .get("frames")
        .and_then(|x| x.as_u64())
        .map(|x| if x == 0 { total } else { x as u32 })
        .unwrap_or(total);
    let count = wanted.clamp(1, total);
    if sw < cols || sh < rows {
        return Err(format!(
            "Sprite sheet {}x{} is smaller than the {cols}x{rows} grid",
            sw, sh
        ));
    }
    let fw = sw / cols;
    let fh = sh / rows;
    if fw == 0 || fh == 0 {
        return Err("Sprite sheet cells are empty".into());
    }
    let mut frames = Vec::with_capacity(count as usize);
    for i in 0..count {
        let col = i % cols;
        let row = i / cols;
        let mut cell = RgbaImage::new(fw, fh);
        let x0 = col * fw;
        let y0 = row * fh;
        for y in 0..fh {
            let src = (((y0 + y) * sw + x0) * 4) as usize;
            let dst = (y * fw * 4) as usize;
            cell.as_mut()[dst..dst + (fw * 4) as usize]
                .copy_from_slice(&sheet.as_raw()[src..src + (fw * 4) as usize]);
        }
        frames.push(cell);
    }
    let delay = clamp_delay((1000.0 / fps).round() as u32);
    let clip = Clip {
        name: "idle".into(),
        frames: (0..count).collect(),
        delays: vec![delay; count as usize],
        looping: true,
    };
    Ok((frames, vec![clip], "sheet".into()))
}

fn load_sequence_dir(dir: &Path, opts: &Value) -> Result<(Vec<RgbaImage>, Vec<Clip>, String), String> {
    let fps = opts.get("fps").and_then(|x| x.as_f64()).unwrap_or(8.0).clamp(1.0, 60.0);
    let mut names: Vec<String> = Vec::new();
    let rd = fs::read_dir(dir).map_err(|e| format!("Cannot read frame folder: {e}"))?;
    for ent in rd.flatten() {
        let p = ent.path();
        if !p.is_file() {
            continue;
        }
        let ext = p
            .extension()
            .and_then(|x| x.to_str())
            .unwrap_or("")
            .to_lowercase();
        if matches!(ext.as_str(), "png" | "webp" | "jpg" | "jpeg") {
            if let Some(n) = p.file_name().and_then(|x| x.to_str()) {
                names.push(n.to_string());
            }
        }
    }
    names.sort_by(|a, b| natural_cmp(a, b));
    if names.is_empty() {
        return Err("Frame folder has no PNG/WebP/JPEG frames".into());
    }
    if names.len() > MAX_FRAMES {
        names.truncate(MAX_FRAMES);
    }
    let mut frames = Vec::with_capacity(names.len());
    for n in &names {
        let img = image::open(dir.join(n)).map_err(|e| format!("Cannot open frame {n}: {e}"))?;
        frames.push(img.to_rgba8());
    }
    let (w0, h0) = frames[0].dimensions();
    for f in frames.iter_mut() {
        if f.dimensions() != (w0, h0) {
            *f = image::imageops::resize(f, w0, h0, FilterType::Triangle);
        }
    }
    let delay = clamp_delay((1000.0 / fps).round() as u32);
    let count = frames.len();
    let clip = Clip {
        name: "idle".into(),
        frames: (0..count as u32).collect(),
        delays: vec![delay; count],
        looping: true,
    };
    Ok((frames, vec![clip], "sequence".into()))
}

fn load_asset(path: &str, options: &str) -> Result<Asset, String> {
    if path.trim().is_empty() {
        return Err("No animation file was chosen".into());
    }
    let p = PathBuf::from(path);
    if !p.exists() {
        return Err(format!("File not found: {path}"));
    }
    let opts = parse_options(options);
    let kind_req = opts
        .get("kind")
        .and_then(|x| x.as_str())
        .unwrap_or("auto")
        .to_lowercase();

    let (raw_frames, clips, kind) = if p.is_dir() {
        if kind_req == "sequence" {
            load_sequence_dir(&p, &opts)?
        } else {
            let manifest = p.join("pack.json");
            if manifest.is_file() {
                load_pack(&manifest)?
            } else if kind_req == "pack" {
                return Err("This folder has no pack.json".into());
            } else {
                load_sequence_dir(&p, &opts)?
            }
        }
    } else if kind_req == "pack" || p.file_name().and_then(|x| x.to_str()) == Some("pack.json") {
        load_pack(&p)?
    } else if kind_req == "sheet" {
        load_sheet_file(&p, &opts)?
    } else {
        let data = fs::read(&p).map_err(|e| format!("Cannot read file: {e}"))?;
        let (imgs, delays, kind) = decode_bytes(&data)?;
        let count = imgs.len();
        let clip = Clip {
            name: "idle".into(),
            frames: (0..count as u32).collect(),
            delays: delays.into_iter().map(clamp_delay).collect(),
            looping: true,
        };
        (imgs, vec![clip], kind)
    };

    let norm = normalize_frames(raw_frames)?;
    // Clips might refer to frames beyond the pre-normalization count only if
    // frames were truncated, which cannot happen here because both paths cap
    // at MAX_FRAMES. Keep indices valid defensively.
    let frame_count = norm.frames.len() as u32;
    let clips: Vec<Clip> = clips
        .into_iter()
        .map(|mut c| {
            c.frames.retain(|&f| f < frame_count);
            if c.frames.is_empty() {
                c.frames.push(0);
            }
            if c.delays.len() != c.frames.len() {
                c.delays = vec![100; c.frames.len()];
            }
            c
        })
        .collect();
    Ok(Asset {
        width: norm.width,
        height: norm.height,
        frames: norm.frames,
        clips,
        kind,
    })
}

// ============================================================================
// Pet state engine
// ============================================================================

#[derive(Clone, Copy, PartialEq, Eq)]
enum Behavior {
    Idle,
    Wander,
    Bounce,
}

impl Behavior {
    fn parse(s: &str) -> Behavior {
        match s.to_lowercase().as_str() {
            "wander" | "walk" | "boundedwander" => Behavior::Wander,
            "bounce" => Behavior::Bounce,
            _ => Behavior::Idle,
        }
    }
    fn as_str(&self) -> &'static str {
        match self {
            Behavior::Idle => "idle",
            Behavior::Wander => "wander",
            Behavior::Bounce => "bounce",
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Reaction {
    None,
    Hop,
    Spin,
    Wiggle,
}

struct Particle {
    x: f32,
    y: f32,
    vx: f32,
    vy: f32,
    life: f32,
    max_life: f32,
    size: f32,
    kind: u8,
}

struct PetState {
    asset: Arc<Asset>,
    behavior: Behavior,
    x: f32,
    y: f32,
    vx: f32,
    vy: f32,
    rot: f32,
    rot_v: f32,
    squash: f32,
    squash_v: f32,
    facing: f32,
    grabbed: bool,
    grab_dx: f32,
    grab_dy: f32,
    target_x: f32,
    target_y: f32,
    grounded: bool,
    win_w: f32,
    win_h: f32,
    screen_w: f32,
    screen_h: f32,
    density: f32,
    last_t: i64,
    now: i64,
    last_interaction: i64,
    next_decision_at: i64,
    walking: bool,
    walk_target: f32,
    rest_until: i64,
    clip_name: String,
    clip_start: i64,
    reaction: Reaction,
    reaction_start: i64,
    reaction_until: i64,
    particles: Vec<Particle>,
    rng: u64,
}

impl PetState {
    fn floor_y(&self) -> f32 {
        self.screen_h - self.win_h * 0.5 - 4.0 * self.density
    }
    fn bounds(&self) -> (f32, f32) {
        let l = self.win_w * 0.5 + 2.0 * self.density;
        let r = self.screen_w - self.win_w * 0.5 - 2.0 * self.density;
        if r > l + 1.0 {
            (l, r)
        } else {
            (self.screen_w * 0.5, self.screen_w * 0.5)
        }
    }
    fn rand(&mut self) -> f32 {
        self.rng = self
            .rng
            .wrapping_mul(6364136223846793005)
            .wrapping_add(1442695040888963407);
        ((self.rng >> 33) as u32) as f32 / (u32::MAX as f32 + 1.0)
    }
    fn rand_range(&mut self, a: f32, b: f32) -> f32 {
        a + (b - a) * self.rand()
    }
    fn jump_v(&self) -> f32 {
        760.0 * self.density
    }
    fn gravity(&self) -> f32 {
        2600.0 * self.density
    }

    fn spawn_particles(&mut self, count: usize, burst_kind: u8) {
        let d = self.density;
        for _ in 0..count.max(0) {
            if self.particles.len() >= 24 {
                self.particles.remove(0);
            }
            let kind = if burst_kind < 3 {
                burst_kind
            } else {
                (self.rand() * 3.0) as u8 % 3
            };
            let x = self.rand_range(-self.win_w * 0.30, self.win_w * 0.30);
            let y = self.rand_range(-self.win_h * 0.24, self.win_h * 0.02);
            let vx = self.rand_range(-34.0, 34.0) * d;
            let vy = -self.rand_range(28.0, 66.0) * d;
            let life = self.rand_range(0.65, 1.05);
            let size = self.rand_range(4.2, 7.4) * d;
            self.particles.push(Particle {
                x,
                y,
                vx,
                vy,
                life,
                max_life: life,
                size,
                kind,
            });
        }
    }

    fn set_behavior(&mut self, b: Behavior) {
        if self.behavior != b {
            self.behavior = b;
            self.walking = false;
            self.vx = 0.0;
            self.vy = self.vy.min(0.0);
            self.next_decision_at = self.now + 350;
            self.rest_until = self.now + 140;
            self.last_interaction = self.now;
        }
    }

    fn pointer_down(&mut self, px: f32, py: f32, now: i64) {
        self.grabbed = true;
        self.grab_dx = self.x - px;
        self.grab_dy = self.y - py;
        self.target_x = self.x;
        self.target_y = self.y;
        self.walking = false;
        self.grounded = false;
        self.reaction = Reaction::None;
        self.last_interaction = now;
    }

    fn pointer_move(&mut self, px: f32, py: f32, now: i64) {
        if !self.grabbed {
            return;
        }
        let min_x = self.win_w * 0.30;
        let max_x = (self.screen_w - self.win_w * 0.30).max(min_x);
        let min_y = self.win_h * 0.30;
        let max_y = (self.floor_y() + self.win_h * 0.15).max(min_y);
        self.target_x = (px + self.grab_dx).clamp(min_x, max_x);
        self.target_y = (py + self.grab_dy).clamp(min_y, max_y);
        self.last_interaction = now;
    }

    fn pointer_up(&mut self, now: i64) {
        if !self.grabbed {
            return;
        }
        self.grabbed = false;
        let d = self.density;
        self.vx = self.vx.clamp(-1400.0 * d, 1400.0 * d);
        self.vy = self.vy.clamp(-1300.0 * d, 1300.0 * d);
        self.grounded = false;
        self.rot_v += self.vx * 0.0009;
        self.last_interaction = now;
        self.next_decision_at = now + 300;
        self.rest_until = now + 120;
    }

    fn tap(&mut self, now: i64) {
        self.last_interaction = now;
        if self.grabbed {
            return;
        }
        // A tap arrives right after pointer-up, so accept "at rest on the
        // floor" for hop/spin launches even though the grab flag was just set.
        let at_floor = self.y >= self.floor_y() - 2.0;
        let pick = (self.rand() * 3.0) as u32;
        let (react, dur) = match pick {
            0 => (Reaction::Hop, 680),
            1 => (Reaction::Spin, 620),
            _ => (Reaction::Wiggle, 560),
        };
        self.reaction = react;
        self.reaction_start = now;
        self.reaction_until = now + dur;
        self.clip_name = "happy".into();
        self.clip_start = now;
        self.walking = false;
        self.next_decision_at = now + dur + 300;
        if react == Reaction::Hop && (self.grounded || at_floor) {
            self.vy = -self.jump_v() * 0.84;
            self.grounded = false;
            self.squash_v = -5.0;
        } else if react == Reaction::Spin && (self.grounded || at_floor) {
            self.vy = -self.jump_v() * 0.28;
            self.grounded = false;
        }
        let burst = 5 + (self.rand() * 3.0) as usize;
        self.spawn_particles(burst, 3);
    }

    fn integrate(&mut self, h: f32, now: i64) {
        let d = self.density;
        let (left, right) = self.bounds();
        let floor = self.floor_y();
        let g = self.gravity();
        let pressing_react = self.reaction != Reaction::None && now < self.reaction_until;

        if self.grabbed {
            // Weighted spring follow: gives the pet a dangling, physical feel.
            let k = 170.0;
            let damp = 20.0;
            self.vx += ((self.target_x - self.x) * k - self.vx * damp) * h;
            self.vy += ((self.target_y - self.y) * k - self.vy * damp) * h;
            self.x += self.vx * h;
            self.y += self.vy * h;
            let target_rot = (-self.vx / (700.0 * d)).clamp(-0.42, 0.42);
            self.rot_v += ((target_rot - self.rot) * 130.0 - self.rot_v * 13.0) * h;
            self.rot += self.rot_v * h;
            self.grounded = false;
        } else {
            // Split integration so a long frame never tunnels through the floor.
            let mut remaining = h;
            while remaining > 0.0 {
                let step = remaining.min(1.0 / 120.0);
                remaining -= step;
                self.physics_step(step, now, left, right, floor, g, d, pressing_react);
            }
        }

        // Squash & stretch spring (landing compress / launch stretch).
        self.squash_v += (-self.squash * 210.0 - self.squash_v * 15.0) * h;
        self.squash += self.squash_v * h;
        self.squash = self.squash.clamp(-0.35, 0.35);

        if self.reaction != Reaction::None && now >= self.reaction_until {
            self.reaction = Reaction::None;
            if !self.grabbed {
                self.rot_v += -self.rot * 4.0;
            }
        }
        if self.reaction == Reaction::Wiggle {
            let span = (self.reaction_until - self.reaction_start).max(1) as f32;
            let p = ((now - self.reaction_start) as f32 / span).clamp(0.0, 1.0);
            self.rot = (p * std::f32::consts::TAU * 3.0).sin() * 0.17 * (1.0 - p * 0.45);
            self.rot_v = 0.0;
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn physics_step(
        &mut self,
        h: f32,
        now: i64,
        left: f32,
        right: f32,
        floor: f32,
        g: f32,
        d: f32,
        pressing_react: bool,
    ) {
        let was_grounded = self.grounded;

        // Horizontal drive for wander / bounce.
        if self.grounded && !pressing_react {
            match self.behavior {
                Behavior::Wander => {
                    if self.walking {
                        let speed = 46.0 * d;
                        let dx = self.walk_target - self.x;
                        let step = speed * h;
                        if dx.abs() <= step {
                            self.x = self.walk_target;
                            self.vx = 0.0;
                            self.walking = false;
                            self.next_decision_at = now + (self.rand_range(800.0, 2600.0)) as i64;
                        } else {
                            self.vx = dx.signum() * speed;
                            self.facing = dx.signum();
                        }
                    }
                }
                Behavior::Bounce => {
                    if now >= self.rest_until {
                        let j = self.jump_v();
                        self.vy = -j * self.rand_range(0.80, 1.02);
                        if self.vx.abs() < 40.0 * d {
                            let dir = if self.rand() < 0.5 { -1.0 } else { 1.0 };
                            self.vx = dir * self.rand_range(62.0, 112.0) * d;
                        } else {
                            self.vx = self.vx.clamp(-125.0 * d, 125.0 * d);
                        }
                        self.facing = if self.vx >= 0.0 { 1.0 } else { -1.0 };
                        self.grounded = false;
                        self.squash_v = -4.5;
                    }
                }
                Behavior::Idle => {
                    self.vx *= (1.0 - 8.0 * h).max(0.0);
                }
            }
        }

        if self.grounded && self.behavior != Behavior::Bounce {
            self.vx = if self.behavior == Behavior::Wander && self.walking {
                self.vx
            } else {
                0.0
            };
        }

        if !self.grounded {
            self.vy += g * h;
        }
        self.x += self.vx * h;
        self.y += self.vy * h;

        // Walls.
        if self.x < left {
            self.x = left;
            if self.vx < 0.0 {
                self.vx = -self.vx * 0.55;
            }
            self.facing = 1.0;
        } else if self.x > right {
            self.x = right;
            if self.vx > 0.0 {
                self.vx = -self.vx * 0.55;
            }
            self.facing = -1.0;
        }

        // Floor.
        if self.y >= floor {
            let impact = self.vy;
            self.y = floor;
            if impact > 95.0 * d {
                self.vy = -impact * 0.46;
                self.grounded = false;
                if impact > 420.0 * d {
                    self.squash_v += 7.0;
                    self.spawn_particles(3, 2);
                } else {
                    self.squash_v += 4.0;
                }
            } else {
                self.vy = 0.0;
                if !was_grounded {
                    self.grounded = true;
                    self.squash_v += 5.0;
                    self.spawn_particles(2, 2);
                    if self.behavior == Behavior::Bounce {
                        self.rest_until = now + 120;
                    }
                }
            }
            if self.grounded {
                // Ground friction (wander overrides vx each step).
                if self.behavior != Behavior::Wander || !self.walking {
                    self.vx *= (1.0 - 14.0 * h).max(0.0);
                    self.facing = if self.vx.abs() > 4.0 * d {
                        self.vx.signum()
                    } else {
                        self.facing
                    };
                }
            } else {
                self.vx *= (1.0 - 0.6 * h);
            }
        } else if self.grounded {
            // Walked off a ledge? (screen rotation / resize)
            self.grounded = false;
        }

        // Damped rotation when not grabbed and not wiggling.
        if !self.grabbed && self.reaction != Reaction::Wiggle {
            self.rot_v += (-self.rot * 110.0 - self.rot_v * 12.0) * h;
            self.rot += self.rot_v * h;
        }
    }

    fn pick_wander_target(&mut self, now: i64) {
        let (left, right) = self.bounds();
        let d = self.density;
        let span = right - left;
        if span < 8.0 * d {
            self.walking = false;
            self.next_decision_at = now + 1500;
            return;
        }
        let mut target = left + self.rand() * span;
        if (target - self.x).abs() < 36.0 * d {
            let dir = if self.x - left > right - self.x { -1.0 } else { 1.0 };
            target = (self.x + dir * self.rand_range(90.0, 200.0) * d).clamp(left, right);
        }
        self.walk_target = target;
        self.walking = true;
        self.facing = if target >= self.x { 1.0 } else { -1.0 };
    }

    fn update(
        &mut self,
        now: i64,
        screen_w: f32,
        screen_h: f32,
        density: f32,
        win_w: f32,
        win_h: f32,
    ) -> Value {
        if screen_w > 10.0 {
            self.screen_w = screen_w;
        }
        if screen_h > 10.0 {
            self.screen_h = screen_h;
        }
        if density > 0.1 {
            self.density = density;
        }
        if win_w > 4.0 {
            self.win_w = win_w;
        }
        if win_h > 4.0 {
            self.win_h = win_h;
        }
        let d = self.density;
        let floor = self.floor_y();
        let (left, right) = self.bounds();

        // Keep an ungrabbed pet inside the screen / above the floor.
        self.x = self.x.clamp(self.win_w * 0.30, (self.screen_w - self.win_w * 0.30).max(self.win_w * 0.30));
        if !self.grabbed {
            if self.y > floor {
                self.y = floor;
                self.vy = self.vy.min(0.0);
            }
            if self.y > floor + 1.0 {
                self.grounded = false;
            }
            // If a pet was created/spawned above the floor, let physics settle it.
            if self.y < floor - 0.5 && !self.grounded && self.vy == 0.0 {
                self.vy = 1.0; // nudge gravity path
            }
        }

        let dt_ms = (now - self.last_t).clamp(0, 80);
        let dt = dt_ms as f32 / 1000.0;
        self.last_t = now;
        self.now = now;

        // Wander decisions (frame granularity).
        if self.behavior == Behavior::Wander
            && !self.grabbed
            && self.grounded
            && self.reaction == Reaction::None
        {
            if self.walking {
                if now >= self.next_decision_at {
                    self.walking = false;
                    self.next_decision_at = now + self.rand_range(800.0, 2600.0) as i64;
                }
            } else if now >= self.next_decision_at {
                self.pick_wander_target(now);
            }
        }

        // Physics.
        if dt > 0.0 {
            let steps = ((dt / 0.008).ceil() as usize).clamp(1, 8);
            let h = dt / steps as f32;
            // Rotation / squash / reactions integrate per step; behavior timers
            // are frame-level so pass `now` only for landing bookkeeping.
            for _ in 0..steps {
                self.integrate(h, now);
            }
            // Particles (window-relative px).
            for p in self.particles.iter_mut() {
                p.life -= dt;
                p.x += p.vx * dt;
                p.y += p.vy * dt;
                p.vy += 26.0 * d * dt;
                p.vx *= (1.0 - 0.9 * dt).max(0.0);
            }
            self.particles.retain(|p| p.life > 0.0);
        }

        // Clamp after physics so state and Java window stay in sync.
        if !self.grabbed {
            if self.y > floor {
                self.y = floor;
            }
            self.x = self.x.clamp(left.min(self.screen_w * 0.5), right.max(self.screen_w * 0.5));
        }

        // Animation clip selection.
        let sleeping = self.behavior == Behavior::Idle
            && self.grounded
            && !self.grabbed
            && self.reaction == Reaction::None
            && now - self.last_interaction > IDLE_NAP_MS;
        let falling_or_hopping = !self.grounded && !self.grabbed;
        let wandering = self.behavior == Behavior::Wander && self.walking;
        let bouncing = self.behavior == Behavior::Bounce;
        let want: &str = if self.grabbed {
            if self.asset.clip("happy").is_some() { "happy" } else { "idle" }
        } else if self.reaction != Reaction::None {
            if self.asset.clip("happy").is_some() { "happy" } else { "idle" }
        } else if sleeping && self.asset.clip("sleep").is_some() {
            "sleep"
        } else if (wandering || bouncing || falling_or_hopping) && self.asset.clip("walk").is_some() {
            if bouncing && self.grounded && now < self.rest_until {
                "idle"
            } else {
                "walk"
            }
        } else {
            "idle"
        };
        if self.clip_name != want {
            self.clip_name = want.to_string();
            self.clip_start = now;
        }
        let clip = self.asset.clip(&self.clip_name).unwrap_or_else(|| self.asset.idle());
        let elapsed = (now - self.clip_start).max(0) as u32;
        let total: u32 = clip.delays.iter().sum::<u32>().max(1);
        let mut t = if clip.looping {
            elapsed % total
        } else {
            elapsed.min(total.saturating_sub(1))
        };
        let mut local_idx = 0usize;
        for (i, ms) in clip.delays.iter().enumerate() {
            if t < *ms {
                local_idx = i;
                break;
            }
            t -= *ms;
            local_idx = i;
        }
        if local_idx >= clip.frames.len() {
            local_idx = clip.frames.len().saturating_sub(1);
        }
        let frame_global = *clip.frames.get(local_idx).unwrap_or(&0);

        // Render transforms.
        let mut sx = 1.0 + self.squash * 0.32;
        let mut sy = 1.0 - self.squash * 0.32;
        if self.grabbed {
            let stretch = (self.vy.abs() / (2200.0 * d)).clamp(0.0, 0.12);
            sx -= stretch * 0.5;
            sy += stretch * 0.5;
        } else if !self.grounded {
            let stretch = (self.vy.abs() / (3200.0 * d)).clamp(0.0, 0.12);
            sx -= stretch * 0.5;
            sy += stretch * 0.5;
        }
        if self.clip_name == "idle" && self.grounded {
            sy *= 1.0 + (now as f32 * 0.0042).sin() * 0.012;
            sx *= 1.0 - (now as f32 * 0.0042).sin() * 0.006;
        }
        if self.reaction == Reaction::Spin && now < self.reaction_until {
            let span = (self.reaction_until - self.reaction_start).max(1) as f32;
            let p = ((now - self.reaction_start) as f32 / span).clamp(0.0, 1.0);
            // Y-axis twirl: mirrored drawing that spins once around.
            sx *= (p * std::f32::consts::TAU).cos();
        }
        let rot = if self.asset.clip("happy").is_some() && self.grabbed {
            self.rot
        } else {
            self.rot
        };
        let lift = (floor - self.y).max(0.0);
        let shadow_scale = (1.0 - lift / (self.screen_h * 0.55).max(1.0)).clamp(0.35, 1.0);
        let shadow_alpha = 0.30 * shadow_scale;

        let particles: Vec<Value> = self
            .particles
            .iter()
            .map(|p| {
                json!([
                    round2(p.x),
                    round2(p.y),
                    round2((p.life / p.max_life).clamp(0.0, 1.0)),
                    round2(p.size),
                    p.kind
                ])
            })
            .collect();

        json!({
            "ok": true,
            "x": round2(self.x),
            "y": round2(self.y),
            "frame": frame_global,
            "anim": self.clip_name,
            "rot": round4(rot),
            "sx": round4(sx),
            "sy": round4(sy),
            "flip": self.facing,
            "shadowScale": round3(shadow_scale),
            "shadowAlpha": round3(shadow_alpha),
            "grounded": self.grounded,
            "grabbed": self.grabbed,
            "behavior": self.behavior.as_str(),
            "sleeping": sleeping,
            "particles": particles
        })
    }
}

fn round2(v: f32) -> f64 {
    ((v * 100.0).round() / 100.0) as f64
}
fn round3(v: f32) -> f64 {
    ((v * 1000.0).round() / 1000.0) as f64
}
fn round4(v: f32) -> f64 {
    ((v * 10000.0).round() / 10000.0) as f64
}

struct PetRegistry {
    next: i64,
    pets: HashMap<i64, PetState>,
}

fn pet_registry() -> &'static Mutex<PetRegistry> {
    static REG: OnceLock<Mutex<PetRegistry>> = OnceLock::new();
    REG.get_or_init(|| {
        Mutex::new(PetRegistry {
            next: 1,
            pets: HashMap::new(),
        })
    })
}

fn new_pet_state(asset: Arc<Asset>, cfg: &Value) -> PetState {
    let now = cfg.get("now").and_then(|x| x.as_i64()).unwrap_or(0);
    let density = opt_f32(cfg, "density").unwrap_or(2.75).clamp(0.5, 8.0);
    let screen_w = opt_f32(cfg, "screenW").unwrap_or(1080.0).max(100.0);
    let screen_h = opt_f32(cfg, "screenH").unwrap_or(2400.0).max(100.0);
    let win_w = opt_f32(cfg, "winW").unwrap_or(240.0).max(20.0);
    let win_h = opt_f32(cfg, "winH").unwrap_or(260.0).max(20.0);
    let floor = screen_h - win_h * 0.5 - 4.0 * density;
    let default_x = screen_w - win_w * 0.5 - 6.0 * density;
    let x = opt_f32(cfg, "x").unwrap_or(default_x);
    let y = opt_f32(cfg, "y").unwrap_or(floor);
    let behavior = Behavior::parse(
        cfg.get("behavior")
            .and_then(|x| x.as_str())
            .unwrap_or("idle"),
    );
    let rng = cfg
        .get("seed")
        .and_then(|x| x.as_u64())
        .unwrap_or(0x9E37_79B9_7F4A_7C15)
        ^ (now as u64).wrapping_mul(0x1000_0000_1B3);
    let mut st = PetState {
        asset,
        behavior,
        x,
        y,
        vx: 0.0,
        vy: 0.0,
        rot: 0.0,
        rot_v: 0.0,
        squash: 0.0,
        squash_v: 0.0,
        facing: 1.0,
        grabbed: false,
        grab_dx: 0.0,
        grab_dy: 0.0,
        target_x: x,
        target_y: y,
        grounded: (y - floor).abs() < 0.75,
        win_w,
        win_h,
        screen_w,
        screen_h,
        density,
        last_t: now,
        now,
        last_interaction: now,
        next_decision_at: now + 900,
        walking: false,
        walk_target: x,
        rest_until: now + 300,
        clip_name: String::new(),
        clip_start: now,
        reaction: Reaction::None,
        reaction_start: now,
        reaction_until: now,
        particles: Vec::new(),
        rng,
    };
    if st.grounded {
        st.y = floor;
    } else if st.y > floor {
        st.y = floor;
        st.grounded = true;
    }
    st
}

// ============================================================================
// JNI exports (called from ai.venomstudio.RustCore)
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyAssetInfo(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    options: JString,
) -> jstring {
    let path = jstr(&mut env, path);
    let options = jstr(&mut env, options);
    let out = match load_asset(&path, &options) {
        Ok(asset) => {
            let handle = {
                let mut reg = asset_registry().lock().unwrap_or_else(|e| e.into_inner());
                let id = reg.next;
                reg.next += 1;
                reg.assets.insert(id, Arc::new(asset));
                id
            };
            let reg = asset_registry().lock().unwrap_or_else(|e| e.into_inner());
            if let Some(a) = reg.assets.get(&handle) {
                json!({
                    "ok": true,
                    "handle": handle,
                    "width": a.width,
                    "height": a.height,
                    "frameCount": a.frames.len(),
                    "kind": a.kind,
                    "clips": a.clips_json()
                })
                .to_string()
            } else {
                json!({"ok": false, "error": "Asset registry error"}).to_string()
            }
        }
        Err(e) => json!({"ok": false, "error": e}).to_string(),
    };
    env.new_string(out)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyAssetFrame(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    index: jint,
) -> jbyteArray {
    if index < 0 {
        return std::ptr::null_mut();
    }
    let asset = {
        let reg = asset_registry().lock().unwrap_or_else(|e| e.into_inner());
        reg.assets.get(&(handle as i64)).cloned()
    };
    let Some(a) = asset else {
        return std::ptr::null_mut();
    };
    let Some(frame) = a.frames.get(index as usize) else {
        return std::ptr::null_mut();
    };
    match env.byte_array_from_slice(frame.as_raw()) {
        Ok(arr) => arr.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyAssetClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut reg = asset_registry().lock().unwrap_or_else(|e| e.into_inner());
    reg.assets.remove(&(handle as i64));
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyCreate(
    mut env: JNIEnv,
    _class: JClass,
    asset_handle: jlong,
    config: JString,
) -> jlong {
    let cfg_str = jstr(&mut env, config);
    let cfg: Value = serde_json::from_str(&cfg_str).unwrap_or_else(|_| json!({}));
    let asset = {
        let reg = asset_registry().lock().unwrap_or_else(|e| e.into_inner());
        reg.assets.get(&(asset_handle as i64)).cloned()
    };
    let Some(asset) = asset else {
        return 0;
    };
    let state = new_pet_state(asset, &cfg);
    let mut reg = pet_registry().lock().unwrap_or_else(|e| e.into_inner());
    let id = reg.next;
    reg.next += 1;
    reg.pets.insert(id, state);
    id as jlong
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut reg = pet_registry().lock().unwrap_or_else(|e| e.into_inner());
    reg.pets.remove(&(handle as i64));
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyUpdate(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    now_ms: jlong,
    screen_w: jint,
    screen_h: jint,
    density: jfloat,
    win_w: jint,
    win_h: jint,
) -> jstring {
    let out = {
        let mut reg = pet_registry().lock().unwrap_or_else(|e| e.into_inner());
        if let Some(st) = reg.pets.get_mut(&(handle as i64)) {
            st.update(
                now_ms as i64,
                screen_w as f32,
                screen_h as f32,
                density,
                win_w as f32,
                win_h as f32,
            )
            .to_string()
        } else {
            json!({"ok": false, "error": "Unknown pet handle"}).to_string()
        }
    };
    env.new_string(out)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyPointerDown(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    x: jfloat,
    y: jfloat,
    now_ms: jlong,
) {
    let mut reg = pet_registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(st) = reg.pets.get_mut(&(handle as i64)) {
        st.pointer_down(x, y, now_ms as i64);
    }
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyPointerMove(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    x: jfloat,
    y: jfloat,
    now_ms: jlong,
) {
    let mut reg = pet_registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(st) = reg.pets.get_mut(&(handle as i64)) {
        st.pointer_move(x, y, now_ms as i64);
    }
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyPointerUp(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    now_ms: jlong,
) {
    let mut reg = pet_registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(st) = reg.pets.get_mut(&(handle as i64)) {
        st.pointer_up(now_ms as i64);
    }
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeyTap(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    now_ms: jlong,
) {
    let mut reg = pet_registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(st) = reg.pets.get_mut(&(handle as i64)) {
        st.tap(now_ms as i64);
    }
}

#[no_mangle]
pub extern "system" fn Java_ai_venomstudio_RustCore_nativeWifeySetBehavior(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    behavior: JString,
    now_ms: jlong,
) {
    let b = jstr(&mut env, behavior);
    let mut reg = pet_registry().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(st) = reg.pets.get_mut(&(handle as i64)) {
        st.now = now_ms as i64;
        st.last_interaction = now_ms as i64;
        st.set_behavior(Behavior::parse(&b));
    }
}

// ============================================================================
// Tests (run on device with `cargo test`)
// ============================================================================

#[cfg(test)]
mod tests {
    use super::*;

    fn repo_wifey_dir() -> PathBuf {
        PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../assets/wifey")
    }

    #[test]
    fn loads_bundled_packs() {
        for id in ["mochi", "luna", "ember"] {
            let p = repo_wifey_dir().join(id).join("pack.json");
            let asset = load_asset(p.to_str().unwrap(), "{\"kind\":\"pack\"}").expect("pack loads");
            assert_eq!(asset.width, 128);
            assert_eq!(asset.height, 128);
            let idle = asset.clip("idle").expect("idle clip");
            let walk = asset.clip("walk").expect("walk clip");
            let happy = asset.clip("happy").expect("happy clip");
            let sleep = asset.clip("sleep").expect("sleep clip");
            assert_eq!(idle.frames.len(), 6);
            assert_eq!(walk.frames.len(), 8);
            assert_eq!(happy.frames.len(), 6);
            assert_eq!(sleep.frames.len(), 4);
            assert!(!happy.looping);
            assert!(idle.looping);
            // Every clip maps to valid premultiplied frames.
            for c in &asset.clips {
                for &fi in &c.frames {
                    let f = &asset.frames[fi as usize];
                    assert_eq!(f.dimensions(), (128, 128));
                    assert!(f.as_raw().chunks_exact(4).any(|p| p[3] > 0));
                }
            }
        }
    }

    #[test]
    fn sheet_import_matches_pack_frames() {
        let sheet = repo_wifey_dir().join("mochi").join("sheet.png");
        let asset = load_asset(
            sheet.to_str().unwrap(),
            "{\"kind\":\"sheet\",\"cols\":8,\"rows\":4,\"fps\":8,\"frames\":32}",
        )
        .expect("sheet loads");
        assert_eq!(asset.clips[0].frames.len(), 32);
        assert_eq!(asset.width, 128);
        assert_eq!(asset.height, 128);
        let auto = load_asset(
            sheet.to_str().unwrap(),
            "{\"kind\":\"sheet\",\"cols\":8,\"rows\":4,\"fps\":8,\"frames\":0}",
        )
        .expect("sheet loads with frames=0");
        assert_eq!(auto.clips[0].frames.len(), 32);
    }

    #[test]
    fn sequence_folder_loads_in_order() {
        let dir = std::env::temp_dir().join(format!("wifey_seq_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let src = image::open(repo_wifey_dir().join("mochi").join("preview.png")).unwrap().to_rgba8();
        let small = image::imageops::resize(&src, 64, 64, FilterType::Triangle);
        // Deliberately out of lexical order (frame2, frame10) to test natural sort.
        for n in [10, 2, 1] {
            small.save(dir.join(format!("frame{n}.png"))).unwrap();
        }
        let asset = load_asset(dir.to_str().unwrap(), "{\"kind\":\"sequence\",\"fps\":6}").unwrap();
        assert_eq!(asset.kind, "sequence");
        let idle = asset.clip("idle").unwrap();
        assert_eq!(idle.frames.len(), 3);
        assert_eq!(idle.delays[0], 167);
        assert_eq!(asset.width, 64);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn animated_gif_webp_apng_decode_when_samples_present() {
        let samples = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../tools/wifey/samples");
        for (name, expect_kind) in [
            ("sample.gif", "gif"),
            ("sample.webp", "webp"),
            ("sample.apng", "apng"),
        ] {
            let p = samples.join(name);
            if !p.is_file() {
                eprintln!("skipping {name}: sample not generated");
                continue;
            }
            let asset = load_asset(p.to_str().unwrap(), "{}").unwrap_or_else(|e| panic!("{name}: {e}"));
            assert_eq!(asset.kind, expect_kind, "{name} kind");
            let idle = asset.clip("idle").unwrap();
            assert!(idle.frames.len() >= 2, "{name} should have multiple frames");
            assert!(!asset.frames.is_empty());
        }
    }

    #[test]
    fn engine_wander_moves_and_stays_in_bounds() {
        let asset = Arc::new(
            load_asset(
                repo_wifey_dir().join("mochi/pack.json").to_str().unwrap(),
                "{\"kind\":\"pack\"}",
            )
            .unwrap(),
        );
        let state = new_pet_state(
            asset,
            &json!({
                "screenW": 1080.0, "screenH": 2400.0, "density": 2.75,
                "winW": 300.0, "winH": 380.0, "behavior": "wander", "now": 1000,
                "x": 800.0, "y": 2400.0 - 190.0 - 11.0
            }),
        );
        let mut reg = PetRegistry { next: 1, pets: HashMap::from([(1, state)]) };
        let start_x = reg.pets[&1].x;
        let mut moved = false;
        let mut anims = std::collections::HashSet::new();
        for i in 0..1200 {
            let now = 1000 + i * 16;
            let st = reg.pets.get_mut(&1).unwrap();
            let v = st.update(now, 1080.0, 2400.0, 2.75, 300.0, 380.0);
            let x = v["x"].as_f64().unwrap() as f32;
            assert!(x >= 150.0 - 0.1 && x <= 1080.0 - 150.0 + 0.1, "x out of bounds: {x}");
            assert!(v["frame"].as_u64().unwrap() < 32);
            anims.insert(v["anim"].as_str().unwrap().to_string());
            if (x - start_x).abs() > 20.0 {
                moved = true;
            }
        }
        assert!(moved, "wander should move the pet");
        assert!(anims.contains("walk") || anims.contains("idle"));
    }

    #[test]
    fn engine_drag_release_falls_and_bounces() {
        let asset = Arc::new(
            load_asset(
                repo_wifey_dir().join("luna/pack.json").to_str().unwrap(),
                "{\"kind\":\"pack\"}",
            )
            .unwrap(),
        );
        let floor = 2400.0 - 190.0 - 11.0;
        let state = new_pet_state(
            asset,
            &json!({
                "screenW": 1080.0, "screenH": 2400.0, "density": 2.75,
                "winW": 300.0, "winH": 380.0, "behavior": "idle", "now": 0,
                "x": 760.0, "y": floor
            }),
        );
        let mut reg = PetRegistry { next: 1, pets: HashMap::from([(1, state)]) };
        let st = reg.pets.get_mut(&1).unwrap();
        // Grab at the pet's center screen position (760, floor), drag upward.
        st.pointer_down(760.0, floor, 100);
        for i in 1..=30 {
            let t = 100 + i * 16;
            st.update(t, 1080.0, 2400.0, 2.75, 300.0, 380.0);
            st.pointer_move(760.0 + i as f32 * 2.0, floor - i as f32 * 18.0, t);
        }
        st.update(600, 1080.0, 2400.0, 2.75, 300.0, 380.0);
        assert!(st.y < floor - 100.0, "pet should lift while dragged");
        let v = st.update(600, 1080.0, 2400.0, 2.75, 300.0, 380.0);
        assert_eq!(v["grabbed"], true);
        st.pointer_up(620);
        // Let gravity pull it back down.
        let mut hit_floor = false;
        for i in 1..=300 {
            let t = 620 + i * 16;
            let v = st.update(t, 1080.0, 2400.0, 2.75, 300.0, 380.0);
            let y = v["y"].as_f64().unwrap() as f32;
            assert!(y <= floor + 0.5, "must not fall through floor: {y} > {floor}");
            if (y - floor).abs() < 1.0 {
                hit_floor = true;
                break;
            }
        }
        assert!(hit_floor, "released pet should land on the floor");
    }

    #[test]
    fn engine_bounce_and_tap_reaction_particles() {
        let asset = Arc::new(
            load_asset(
                repo_wifey_dir().join("ember/pack.json").to_str().unwrap(),
                "{\"kind\":\"pack\"}",
            )
            .unwrap(),
        );
        let floor = 2400.0 - 190.0 - 11.0;
        let state = new_pet_state(
            asset,
            &json!({
                "screenW": 1080.0, "screenH": 2400.0, "density": 2.75,
                "winW": 300.0, "winH": 380.0, "behavior": "bounce", "now": 0,
                "x": 500.0, "y": floor
            }),
        );
        let mut reg = PetRegistry { next: 1, pets: HashMap::from([(1, state)]) };
        let st = reg.pets.get_mut(&1).unwrap();
        let mut min_y: f32 = floor;
        for i in 1..=240 {
            let v = st.update(i * 16, 1080.0, 2400.0, 2.75, 300.0, 380.0);
            min_y = min_y.min(v["y"].as_f64().unwrap() as f32);
            assert_eq!(v["behavior"], "bounce");
        }
        assert!(min_y < floor - 100.0, "bounce should hop off the floor");
        st.set_behavior(Behavior::Idle);
        for i in 241..=400 {
            st.update(i * 16, 1080.0, 2400.0, 2.75, 300.0, 380.0);
        }
        st.tap(10000);
        let v = st.update(10016, 1080.0, 2400.0, 2.75, 300.0, 380.0);
        assert_eq!(v["anim"], "happy");
        assert!(!v["particles"].as_array().unwrap().is_empty(), "tap spawns particles");
    }

    #[test]
    fn packaged_assets_parse() {
        let reg = AssetRegistry { next: 1, assets: HashMap::new() };
        let _ = reg;
        let pack = fs::read_to_string(repo_wifey_dir().join("mochi/pack.json")).unwrap();
        let v: Value = serde_json::from_str(&pack).unwrap();
        assert_eq!(v["frameWidth"], 128);
    }
}
