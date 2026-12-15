# Terminal with Termux support

The Terminal has two modes, toggled by the small button next to the stop key:

| Button | Runs commands in | Use for |
|---|---|---|
| `Android` | `/system/bin/sh` (phone shell, app sandbox) | Android paths, `getprop`, app workspace files |
| `Linux` | **real Termux** (bootstrap packages, run through proot path mapping) | `pkg install`, `apt`, bash, real Termux tools |

## First switch

The Termux bootstrap is bundled in the APK (zip ~32 MB), so setup is offline:

1. Open **Terminal**.
2. Tap the mode button next to the stop key (it shows `Android`).
3. Wait a few seconds (one-time extraction of the Termux prefix).
4. The button shows **Linux** and commands now run inside Termux.

The choice is remembered across restarts and app updates.

## What works

```sh
echo hello                 # inside real bash
pkg update                 # update Termux packages
pkg install python git curl # install packages
python -c 'print(1+1)'
cd ~/storage/emulated/0/VenomStudio   # workspace shared via bind
bash --version
```

Termux hardcodes its prefix as `/data/data/com.termux/files/usr`, so the app extracts the bootstrap
into its private storage and uses proot to bind that path. You never see the path.

## Limits

- No real root: the terminal runs as your normal app user (like Termux).
- The workspace is shared: `~/storage/emulated/0/VenomStudio` inside the guest is the same folder as
  the app's workspace.
- Not a full interactive terminal (each command is a new line-based shell), so full-screen apps
  like vim/top are limited.
- Android may show a Play Protect warning on install (the app targets SDK 28, which is required so
  bundled binaries can execute).

## Licensing

- The bundled bootstrap contains Termux packages under their own licenses, plus proot (GPLv2).
- For publishing, the safest overall license is **GPLv3**, which is compatible with bundling proot
  and Termux components.

## Next step (not implemented yet)

Letting the chat model run commands itself needs a tool-calling loop (model asks → app runs command
→ result goes back to the model). The real Termux environment is the foundation.
