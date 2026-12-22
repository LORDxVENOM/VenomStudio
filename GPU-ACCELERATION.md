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

- `auto` — picks the first GPU the probe reports, except on Mali Vulkan:
  that path is known to corrupt diffusion output, so Auto uses OpenCL when
  the probe reports it and otherwise runs on CPU. On other GPUs the engine
  picks its full-GPU default (no `--backend` argument).
- `vulkan` / `opencl` — exact device id (`Vulkan0` / `OpenCL0`) is passed as
  `--backend <id>`; if the probe did not list that device, the app falls back
  (OpenCL → OpenCL engine binary, then CPU). Selecting `vulkan` on a Mali GPU
  is routed to CPU with a status note instead of producing a corrupt image.
- `both` — maps to `diffusion=<device>,te=cpu,vae=cpu`; the text encoder and
  VAE always run on CPU. On Mali it uses OpenCL diffusion if available,
  otherwise CPU.
- `cpu` — CPU only.

On any GPU-related engine error the UI automatically switches to CPU
(Toast + retry) instead of leaving the task stuck on a dead GPU, and
Image Studio shows the active Mali fallback in its device/backend status lines.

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

## Mali Vulkan diffusion corruption (unresolved)

The queue and buffer-address fixes above stop the `vkQueueSubmit` crash, and
Vulkan can run image generation to completion. However the resulting image is
**corrupted** on Mali-G57 / MT6789 (MediaTek), so it is not a usable output
path yet.

- A node-by-node comparison of Vulkan against the CPU graph shows numeric
  drift starting deep in the UNet: around node 563 the relative error is
  ~1.8%, and by node 600 it is ~2.4% (`maxdiff≈0.068`, `rms≈0.0106`). These
  small differences grow through the remaining blocks and turns the decoded
  image into noise.
- Tested without success: explicit Vulkan flash attention, disabling FP16
  tensors, disabling shader fusion, forcing direct convolution, and other
  conservative execution variants. The comparison harness stalled/OOM-killed
  around node 600, so the exact failing op is not yet isolated.
- OpenCL is not available on this Mali device: `sd-cli-opencl` reports
  `ggml_opencl: platform IDs not available` and ggml's OpenCL backend targets
  Adreno. Mali acceleration is therefore unavailable for diffusion.

`ImageClient` treats Mali Vulkan diffusion as blocked: `auto` uses OpenCL
when the probe actually reports it, otherwise CPU; explicit `vulkan` and
`both` also fall back to CPU instead of returning a corrupt PNG. This is
reported in the Image Studio device/backend status text.

## Flash attention at higher resolutions

This optimization is retained for non-Mali Vulkan GPUs. Without flash
attention, Vulkan attention materialises the QK^T matrix. At 512×512 (4096
tokens at SD 1.5) that FP32 matrix is about 1 GiB, which exceeds the buffer
limit ggml-vulkan accepts on Mali, so the scheduler can silently move that
part of the UNet to the CPU. The generic Vulkan attention path has also
been reported to produce structured/repeated noise on some mobile drivers
(upstream sd.cpp issue #1449). `ImageClient` passes `--attn-type
diffusion=flash` for Vulkan GPU generation, and the explicit flag avoids
`sd-cli`'s auto probe timing out on slow phone GPUs. On Mali this path is
currently disabled entirely by the corruption workaround above.

## Quality tiers and Auto detection

Attention cost grows with the square of the token count, so phone-friendly
presets are deliberately small. `Auto (detect)` resolves to:

- `Fast` — 256×256, 8 steps, `euler_a`: default on phones below 8 GB RAM
  (and on CPU-only phones, including Mali where Vulkan diffusion is blocked).
- `Low` — 512×512, 20 steps, `euler_a`: GPU phones with 8–12 GB RAM (or
  CPU-only devices with 12 GB+).
- `Mid` — 768×768, 25 steps, `dpm++2m`: GPU phones with 12–16 GB RAM.
- `High` — 1024×1024, 30 steps, `dpm++2m`: GPU phones with 16 GB+ RAM.

The UI also exposes an explicit Fast option, and width/height/steps can
always be overridden manually. On CPU-only low-end phones mid/high sizes and
step counts can take many minutes; 256–512px is the practical range there.
Generation progress only trusts real sampling lines (`1/8 - ...s/it`,
`step 5/20`), not tensor loading counters, and shows VAE decoding separately
before marking 100% when the PNG is saved.

## Verified on TECNO KM6 (MediaTek MT6789, Mali-G57 MC2)

- `--list-devices` reports `Vulkan0  Mali-G57 MC2` and `CPU  CPU`.
- CPU reference generation works: 512×512, 4 steps, `euler_a` took 71.5 s
  for sampling and 44.1 s for VAE decode and saved the PNG. This is the path
  Auto selects on this phone now that Mali Vulkan diffusion is blocked.
- Vulkan runs after the queue/buffer patches but still produces corrupted
  output (see above), so it is not used by the app.
- OpenCL: `sd-cli-opencl` needs `libOpenCL.so` (public vendor library on this
  device). ggml's OpenCL backend targets Adreno and rejects Mali-G57, so no
  OpenCL acceleration on this phone. On Adreno (Qualcomm) devices the OpenCL
  backend should work and the app keeps the `opencl` option for those.
- MNN: the prebuilt MNN Android libraries (`libMNN*.so`) were inspected but
  are **not** bundled. Image generation uses stable-diffusion.cpp, not MNN.

## Known limitations

- Mali Vulkan diffusion output is corrupted; the app falls back to
  OpenCL/CPU. Fixing the numeric drift needs the failing Vulkan op isolated.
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
