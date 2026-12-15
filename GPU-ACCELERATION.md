# GPU acceleration for Image Studio (Vulkan + OpenCL)

Offline Android app. Image Studio uses the bundled `sd-cli` (stable-diffusion.cpp)
builds as the image engine. Two engine binaries are shipped:

- `assets/engine/bin/sd-cli` — Vulkan build (primary, default)
- `assets/engine/bin/sd-cli-opencl` — OpenCL build (MNN-style GPU API)

`assets/engine/lib/libc++_shared.so` is shipped for both binaries; the engine
binaries use `$ORIGIN/../lib` as runpath.

## Backend selector (Image Studio)

The backend `<select>` offers `auto`, `vulkan`, `opencl`, `both`, `cpu`.
Legacy `gpu` still loads and is treated as `auto`.

- `auto` — the engine picks its GPU-preferred default (no `--backend` argument).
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

The source lives in the Termux workspace (e.g.
`/data/user/0/ai.antigem/files/usr/tmp/opencode/sd.cpp`):

1. **Vulkan 1.1 devices (Mali-G57 MC2)**: buffer device address support is now
   only advertised when the physical device actually supports Vulkan 1.2
   (`device->properties.apiVersion >= VK_API_VERSION_1_2`). Previously the
   `VkPhysicalDeviceVulkan12Features` chain was not filled for Vulkan 1.1
   devices, so `vkGetBufferDeviceAddress` stayed null and any Vulkan buffer
   creation crashed the process (SIGSEGV inside `ggml_vk_create_buffer`).
2. **Backend probe execution disabled**: the sd-cli backend probes
   (flash attention / conv direct detection) execute probe graphs; on this
   device they crash the Vulkan driver (SIGSEGV in `vkQueueSubmit`). Probing
   only chooses kernels and is not required for generation, so the probe now
   reports "not supported" instead of killing the process.

## Known limitations (device: TECNO-KM6, Mali-G57 MC2)

- `--list-devices` works: `Vulkan0  Mali-G57 MC2` and `CPU  CPU`.
- Vulkan instance/device discovery works, but Vulkan *compute dispatches*
  crash the Mali driver (SIGSEGV inside `vkQueueSubmit`) when the image
  engine builds and runs its graphs. Generation therefore falls back to CPU
  (the app detects the engine crash and switches to CPU).
- OpenCL (`sd-cli-opencl`) needs `libOpenCL.so`; on this device it is a
  public vendor library, so it can be loaded by the app process. It could not
  be exercised from Termux (namespace restriction) and must be verified on
  the device.
- ggml's OpenCL backend is written for Qualcomm Adreno GPUs (precompiled
  binary kernels, Adreno tuning). Mali-G57 is rejected by design, so on this
  device no OpenCL acceleration. On Adreno (Qualcomm) devices the OpenCL
  backend should work; the app keeps the `opencl` backend option for those.
- MNN: the prebuilt MNN Android libraries (`libMNN*.so`) were inspected but
  are **not** bundled. Image generation uses stable-diffusion.cpp, not MNN.
  The OpenCL engine is the ggml OpenCL backend (Adreno-optimized), not MNN.

## Engine version

`Engine.VERSION` is `1.9-vulkan-opencl`; bumping it re-extracts the engine
binaries from assets. Stale `sd-cli.cpu.bak` / `.bak2` files were removed.

## Rebuild

```
./build.sh
```
