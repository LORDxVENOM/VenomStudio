# Rust migration status (hybrid) — no /Start needed

## Goal
Make VenomStudio run smoother on low-end devices by moving pure logic into Rust (no GC pauses, lower RAM churn), while keeping the parts that must stay Java.

## Architecture (final / agreed)
- **Rust core (`rust/venomcore`, cdylib `libvenomcore.so`)**: pure decision/format logic. Loaded via JNI (`RustCore.java`) with **Java fallback** for every function (safe if .so missing).
- **Java/Kotlin (kept on purpose)**: LiteRT-LM SDK/runtime (Kotlin/Google AAR — no Rust API), Android UI/WebView bridge, filesystem/network/download/process/permission glue.
- **Native binaries (kept as-is)**: `llama.cpp` (`llama-server`) and `stable-diffusion.cpp` (`sd-cli`) — already native C++; Rust would not make them faster.
- **WebView UI**: unchanged (HTML/CSS/JS). UI rendering is separate from this migration.

## What is already ported to Rust (live, fallback-safe)
All covered by `cargo test` (24 tests) and wired through JNI:
- `ModelStore`: `formatOf`, `isCacheFile`, `sanitize`, `normalizeCacheName`, `human`
- `ImageClient`: backend mapping (`auto/cpu/gpu/both` + CPU-only fallback), `kindOf` (image/text/unsupported), gallery image-name filter, `clamp`, `parsePercent`
- `ChatClient`: `templateFor`, `fitToContext` (UTF-16 budget to match Java), `stops_json`
- `LlamaServer`: GGUF arch-support gate (`ok|diffusion|auraflow|unsupported`)
- `Bridge/HF image filter`: `isImageRepo`, `isImageFile`
- `Downloader/Bridge decisions`: `downloadBlockReason`, `downloadActiveMatch`
- HF JSON parsing: `parse_hf_search`, `parse_hf_files`, `filter_gguf_litert` (JNI: `hfParseSearch`, `hfParseFiles`)

## Last build / install (auto-maintained)
- 2026-12-10: Image Studio lag fixes built and installed (`./build.sh` → `SIGNATURE_OK`; `adb install -r VenomStudio.apk` on the connected device; `I VenomStudio: RustCore loaded (libvenomcore.so)` in logcat).
  - `assets/app.js`: Image Studio load now deferred 150 ms after the sidebar closes.
  - `Bridge.java`: model/image/gallery listings cached with a 5 s TTL (shared between Models and Image Studio).
- 2026-12-10 (latest): Image Studio model switcher + live progress built and installed on `localhost:33137` (`SIGNATURE_OK`, installed, relaunched; `RustCore loaded` confirmed, no fatal).
- 2026-12-10 (latest fix): Image model card layout fixed (vertical, no-overlap rows: icon+name / badge+size+res / actions; separate Loaded badge) — built+installed on `localhost:33137`, `RustCore loaded`, no fatal.
- 2026-12-10 (latest): Focus Mode (foreground service + wakelock/wifilock + DND-optional + pause/resume focus-paused downloads + banner) and real sd-cli Both backend status/log + GPU-fallback-to-CPU built & installed on `localhost:33137` (`RustCore loaded`, no fatal). Note: sd-cli uses `--backend diffusion=gpu,te=cpu,vae=cpu` for Both; no app-killing (Android forbids).
  - `assets/index.html`/`assets/app.js`/`assets/styles.css`: collapsible image-model list (count, load/unload/delete, expand/select) + structured progress UI (step/ETA/phase, 500ms-throttled).
  - `ImageClient.java`: structured progress events (step/total/percent/phase/elapsedMs), 500ms throttle, raw sd-cli output moved to Logcat (`Log.v`).
- Any future change to Java/JS/Rust: run `./build.sh`, then `adb install -r VenomStudio.apk` and relaunch, then check logcat for `RustCore loaded`.

## Build / verify
- Rust toolchain: Termux `pkg install rust` (cargo/rustc 1.100.1, `aarch64-linux-android`).
- Build Rust: `cd rust/venomcore && cargo test && cargo build --release`
- Build APK (bundles `lib/arm64-v8a/libvenomcore.so` + zipalign): `cd /data/user/0/ai.antigem/files/home/projects/venomstudio && ./build.sh`
- Install/launch: `adb install -r VenomStudio.apk && adb shell am start -n ai.venomstudio/.MainActivity`
- Confirm load: `adb logcat -d | grep RustCore` -> `I VenomStudio: RustCore loaded (libvenomcore.so)`

## Migration tool
- `rust-anything` 5.2.0 built from source. **Use this binary** (PATH npm shim is broken on this device):
  `/data/user/0/ai.antigem/files/home/.cargo/bin/rust-anything`
- `doctor`/`analyze` already run; it flags the Java unit as JNI/caution (expected for Android glue).

## HF JSON parsing (Bridge.hfSearch / hfFiles / hfSearchImages / hfFilesImages) — ported
- Rust: `parse_hf_search` (HfModel: id, downloads, likes, tags, files, gated, pipeline_tag), `parse_hf_files` (HfFile: filename, size, download_url, format; skips Unknown-format files like the Java), `filter_gguf_litert` (keep GGUF/LiteRT, sort by size asc).
- JNI doors: `Java_ai_venomstudio_RustCore_hfParseSearch` / `Java_ai_venomstudio_RustCore_hfParseFiles` (returns a JSON array, or `{"error":...}`).
- Java (Bridge.java) uses Rust when `RustCore.rustHfAvailable()`, logs "HF parse via Rust" / "HF parse via Java fallback"; Java parsing kept as fallback.
- Tests: `parse_search_valid`, `parse_search_empty`, `parse_search_malformed`, `parse_files_gguf_filter`, `filter_gguf_litert_keeps_and_sorts`, `parse_search_pipeline_tag`.

## What remains Java (intentionally)
- LiteRT-LM load/chat (SDK constraint), GGUF server process control, sd-cli process control, downloads/network/storage, Android permissions/services/UI bridge, JSON/file I/O.
- These are mostly I/O-bound glue; porting them to Rust would be high-risk/low-perf gain vs the pure-logic ports already done.

## How to continue (no /Start ritual)
Just tell me what you want next, e.g. "port X", "add feature Y", "fix Z". For any new pure-logic unit: add Rust fn + test in `rust/venomcore/src/lib.rs`, expose JNI in RustCore.java, call it with Java fallback, then `cargo test && ./build.sh && install`.
