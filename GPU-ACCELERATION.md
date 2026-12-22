# GPU acceleration for Image Studio (Vulkan + OpenCL)

Offline Android app. Image Studio uses the bundled `sd-cli` (stable-diffusion.cpp)
builds as the image engine. Two engine binaries are shipped:

- `assets/engine/bin/sd-cli` — Vulkan build (primary, default)
- `assets/engine/bin/sd-cli-opencl` — OpenCL build

`assets/engine/lib/libc++_shared.so` is shipped for both binaries; the engine
binaries use `$ORIGIN/../lib` as runpath.

## Backend selector (Image Studio)

The backend `<select>` offers `auto`, `vulkan`, `opencl`, `both`, `cpu`.
Legacy `gpu` still loads and is treated as `auto`.

- `auto` — picks the first GPU the probe reports. On Mali Vulkan iGPUs the UNet
  runs on the GPU with `diffusion=<device>,te=cpu,vae=cpu` because GPU VAE
  decode is slower than CPU on these small graphs; other GPUs let the engine
  choose its full-GPU default (no `--backend` argument).
- `vulkan` / `opencl` — exact device id (`Vulkan0` / `OpenCL0`) is passed as
  `--backend <id>`; if the probe did not list that device, the app falls back
  (OpenCL → OpenCL engine binary, then CPU).
- `both` — maps to `diffusion=<device>,te=cpu,vae=cpu`; the text encoder and
  VAE always run on CPU.
- `cpu` — CPU only.

On any GPU-related engine error the app automatically falls back to CPU
(Toast + retry) instead of leaving the UI stuck on a dead GPU.

## Device probe

Every bundled sd-cli variant is run with `--list-devices` (hard timeout,
deduplicated, 15 s cache). `imageDeviceInfo()` / `imageGpuDiagnostics()`
expose Vulkan/OpenCL availability, devices, probe log, and system-driver
libraries (Mali/Vulkan/OpenCL).

## Patches applied to the vendored stable-diffusion.cpp source

The source lives in the Termux workspace
(`/data/user/0/ai.antigem/files/usr/tmp/sd.cpp`, commit `baf0da0`):

1. **Null queue on Mali (root cause of the `vkQueueSubmit` SIGSEGV)**:
   on this driver `vkGetDeviceQueue2` returns `VK_NULL_HANDLE` without any
   error even for a valid queue family/index (`vkGetDeviceQueue` returns a
   working queue). `ggml_vk_create_queue` stored that null handle, and the
   crash happened later in `vkQueueHandle::submit` (null dispatch pointer,
   fault address 0x0). The fix uses `vkGetDeviceQueue` when no queue flags
   are required, falls back to it when `getQueue2` returns null, and throws
   if the queue is still null.
2. **Buffer device address gating**: `vkGetBufferDeviceAddress` exists only
   when Vulkan 1.2 is enabled (or `VK_KHR_buffer_device_address` is enabled
   as a device extension). On the Vulkan 1.1 Mali driver the Vulkan12Features
   query reports `bufferDeviceAddress = true` but the function pointer stays
   null, so `ggml_vk_create_buffer` crashed when allocating the first buffer.
   `buffer_device_address` (and `vulkan_memory_model`) are now only enabled
   when `device->properties.apiVersion >= VK_API_VERSION_1_2`.

The rebuilt binary is patched to need `libvulkan.so` (the Android system
soname, not the SDK's `libvulkan.so.1`) and keeps the `$ORIGIN/../lib`
runpath.

## Flash attention at higher resolutions

Without flash attention, Vulkan attention materialises the QK^T matrix. At
512×512 (4096 tokens at SD 1.5) that FP32 matrix is about 1 GiB, which
exceeds the buffer limit ggml-vulkan accepts on Mali, so the scheduler
silently moves that part of the UNet to the CPU:

- 512×512, 1 step, `diffusion=Vulkan0,te=cpu,vae=cpu`, default auto flash
  probe → probe timed out, flash off: UNet compute buffers 250.8 MB VRAM +
  **1054.6 MB RAM on CPU**; step took **388.75 s** (about 6.5 minutes on all
  8 CPU cores); VAE decode (CPU) 148.07 s; total ≈ 9.5 min for one step.
- Same run with `--attn-type flash`: UNet buffers 246.1 MB VRAM + 0.58 MB
  CPU; step took **109.68 s** (3.5× faster); VAE decode (CPU) 149.89 s;
  total ≈ 4.4 min. Output matches the non-flash image.

`ImageClient` therefore passes `--attn-type diffusion=flash` for every
Vulkan GPU generation, not only at 512px+. Besides keeping the UNet on the
GPU, the generic Vulkan attention path produces structured/repeated noise
on mobile drivers such as Mali-G57 (the same symptom as upstream sd.cpp
issue #1449, where explicit Vulkan flash attention fixes the output). The
`auto` probe in `sd.cpp` can exhaust its time budget on slow phone GPUs
before it gets to flash attention, so the explicit flag is required.

## Quality tiers and Auto detection

Attention cost grows with the square of the token count, so phone-friendly
presets are deliberately small. `Auto (detect)` resolves to:

- `Fast` — 256×256, 8 steps, `euler_a`: default on GPU phones below 8 GB RAM
  (and on CPU-only phones). Completes in a few minutes on a Mali-G57.
- `Low` — 512×512, 20 steps, `euler_a`: GPU phones with 8–12 GB RAM (or
  CPU-only devices with 12 GB+).
- `Mid` — 768×768, 25 steps, `dpm++2m`: GPU phones with 12–16 GB RAM.
- `High` — 1024×1024, 30 steps, `dpm++2m`: GPU phones with 16 GB+ RAM.

The UI also exposes an explicit Fast option, and width/height/steps can
always be overridden manually. Mid/High take many minutes per step on
low-end mobile GPUs such as Mali-G57; 256–512px is the practical range there.
Generation progress only trusts real sampling lines (`1/8 - ...s/it`,
`step 5/20`), not tensor loading counters, and shows VAE decoding separately
before marking 100% when the PNG is saved.

## Verified on TECNO KM6 (MediaTek MT6789, Mali-G57 MC2) at 512×512

- 512×512, 1 step, `diffusion=Vulkan0,te=cpu,vae=cpu` + flash attention:
  PNG saved (592 KB), UNet 109.68 s, VAE (CPU) 149.89 s.
- VAE decode on CPU is the remaining slow stage at high resolution
  (~2.5 min at 512×512); the `both` backend is faster than full `auto` here
  because Vulkan VAE attention is slow on Mali.

## Verified on TECNO KM6 (MediaTek MT6789, Mali-G57 MC2)

- `--list-devices` reports `Vulkan0  Mali-G57 MC2` and `CPU  CPU`.
- Vulkan image generation now works: 256×256, 4 steps with
  `--backend diffusion=Vulkan0,te=cpu,vae=cpu` completes and saves the PNG.
- GPU sampling was ~26 s/step for SD 1.5 Q4_0 (CPU is ~38 s/step), and VAE
  decode on the Mali GPU is slower than on CPU (89 s vs 42 s at 256×256),
  so `both` (diffusion on GPU, TE/VAE on CPU) is the faster choice here.
- OpenCL: `sd-cli-opencl` needs `libOpenCL.so` (public vendor library on this
  device). ggml's OpenCL backend targets Adreno and rejects Mali-G57, so no
  OpenCL acceleration on this phone. On Adreno (Qualcomm) devices the OpenCL
  backend should work and the app keeps the `opencl` option for those.
- MNN: the prebuilt MNN Android libraries (`libMNN*.so`) were inspected but
  are **not** bundled. Image generation uses stable-diffusion.cpp, not MNN.

## Known limitations

- GPU temperature and VRAM are not exposed to ordinary apps on the TECNO
  KM6 (thermal sysfs is SELinux-denied and `/proc/ged` has no temperature or
  VRAM query), so the Monitor shows “—” for those.
- Vulkan compute on Mali is slow for this workload; large resolutions and
  step counts can take many minutes.

## Engine version

`Engine.VERSION` is `1.9.2-vulkan-opencl`; bumping it re-extracts the engine
binaries from assets.

## Rebuild

```
./build.sh
```
