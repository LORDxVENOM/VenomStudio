# VenomStudio

**Offline AI studio for Android.** Chat with local GGUF (llama.cpp) and
LiteRT-LM models, generate images with local diffusion GGUFs, edit code,
run commands in Android shell or a real Termux environment, and use
**Agent mode** — where the local model can call tools (files, shell,
downloads) under your confirmation. No account, no API key, no cloud,
no token limits: everything runs on your phone.

## Features

- **Chat** — GGUF and LiteRT-LM models, image attachments with vision
  models (SmolVLM-500M / Qwen2.5-VL-3B with their mmproj projector),
  offline voice input (on-device speech recognition) and read-aloud
  replies (offline TTS) with a picker for any installed offline voice,
  both using the selected app language, file
  attachments, personas, skills/plugins
- **20 UI languages** — English, Español, Português, Français, Deutsch,
  हिन्दी, العربية (RTL), Bahasa Indonesia, Русский, 简体中文, 日本語, 한국어,
  Italiano, Türkçe, Tiếng Việt, ไทย, বাংলা, اردو (RTL), فارسی (RTL), Polski;
  pick one in Settings → Language (falls back to English for untranslated text);
  AI replies also follow the selected language (chat, agent and Minecraft chat)
- **Agent mode** — the local model uses tools (`shell`, `listDir`,
  `readFile`, `writeFile`, `download`) with a confirmation popup before
  shell/write/download actions, max 10 steps; greetings and casual chat
  answer directly without tools, and the agent won't inspect model files
  unless asked
- **Wifey (floating companions)** — open the Wifey tab to create
  companion characters with their own name and look. Three original
  characters are bundled — Mochi (pink bunny), Luna (lavender cat) and
  Ember (coral fox) — each drawn and animated by the Rust Wifey engine
  (`rust/venomcore/src/wifey.rs`) with idle, wander and bounce behaviors,
  drag-and-dangle physics, landing reactions, tap particles and shadows.
  Bring your own animation too: Animated file (GIF, WebP, APNG or still
  image), Sprite sheet (columns/rows/FPS/frame count) or Frame folder
  (numbered PNG/WebP/JPEG frames). Each Wifey stays on
  your screen over other apps like a floating pet (needs “display over
  other apps” permission); tap her to chat, hear replies with your
  offline TTS voice in the selected app language, or ask her to open any
  app on your phone (for example “open WhatsApp”). The first time per app
  she asks for confirmation, remembers it, and opens it instantly next
  time. Requires a loaded GGUF or LiteRT model for deeper chat; simple
  greetings and app opening work without one
- **Monitor** — live on-device CPU (total and per-core), GPU, RAM, swap,
  battery/charging power and temperatures, network rate, display refresh,
  UI FPS and thermal status, all read locally from Android and `/proc`.
  Includes a history graph and an optional draggable floating HUD over
  other apps (tap to expand CPU/GPU/RAM details and a live sparkline).
  On MediaTek phones GPU load and clock come from the GED `/proc/ged`
  bridge when `sysfs_ged` nodes are blocked by SELinux.
  Nothing leaves the device; sensors the OS does not expose show “—”
- **Image Studio** — single-file diffusion GGUFs (SD 1.5/2.x/SDXL…),
  Vulkan/OpenCL acceleration with flash attention at 512px and above,
  practical quality tiers (Auto picks Fast 256×256 on 8 GB-class phones,
  higher tiers on larger-RAM devices), and "Recommended for this device".
  On Mali GPUs where Vulkan diffusion is known to corrupt the image,
  Auto uses OpenCL if available and otherwise falls back to CPU so the
  saved PNG is reliable
- **Models** — built-in catalog, Hugging Face search, paste-a-link and
  local import; resumable downloads that survive restarts
- **Editor + Terminal + Git** — file manager, Android shell or bundled
  Termux (`pkg install …` works), git summary/actions
- **Minecraft chats** — chat about a world/addon source

Models and chats live in shared storage under `VenomStudio/`
(`models/GGUF`, `models/LiteRT-LM`, `Chat/`), so they survive app updates.

## Building

```sh
# requires: JDK, d8, aapt2/aapt, apksigner, zipalign, Android SDK platform jar
# and a Rust toolchain for rust/venomcore (optional; build falls back to Java)
bash build.sh   # -> VenomStudio.apk
```

`build.sh` signs with `keystore.jks` using the password from
`keystore-pass.txt` (git-ignored — create your own keystore/pass file,
or set the `KEYSTORE_PASS` environment variable).

Prebuilt native binaries (`assets/engine/` — llama.cpp / stable-diffusion.cpp
/ git; `assets/linux/` — proot + Termux bootstrap) are **not in git**
(they are large). The release APK on the Releases page contains them.
To build a full APK yourself, place compatible aarch64 binaries in those
folders first.

## Security

- No API keys, no analytics, no tracking. Model downloads go directly
  over HTTPS to Hugging Face / the link you paste.
- `allowBackup=false` — app data is not backed up to the cloud.
- HTTPS-only networking (plain HTTP allowed only to the on-device
  llama.cpp server at `127.0.0.1`). See `res/xml/network_security_config.xml`.
- WebView file-URL access restricted; mixed content blocked;
  Safe Browsing on; WebView debugging socket only in debug builds.
- Only the launcher activity is exported; the foreground service is not.
- Signing key + password are never committed (see `.gitignore`).

## License

GPLv3 for this project's own code (see `LICENSE`). Bundled third-party
components keep their own licenses (llama.cpp, stable-diffusion.cpp,
proot, Termux packages, LiteRT-LM, …). See `THIRD_PARTY_NOTICES.md` for
the animaEngine MIT attribution and license text covering the Wifey
animation engine design.
