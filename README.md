# 📱 OutRun 2006 Coast 2 Coast — Community Android & Handheld Port

<p align="center">
  <a href="https://github.com/dmillerzx/outrun2-decomp/releases/latest">
    <img src="https://img.shields.io/github/v/release/dmillerzx/outrun2-decomp?label=Latest%20Android%20APK&color=brightgreen&style=for-the-badge" alt="Latest Android APK">
  </a>
  <a href="https://github.com/dmillerzx/outrun2-decomp/releases">
    <img src="https://img.shields.io/badge/Platform-Android%20arm64--v8a-blue?style=for-the-badge&logo=android" alt="Platform: Android arm64-v8a">
  </a>
  <img src="https://img.shields.io/badge/Graphics-Vulkan%201.1%2B%201080p%2060FPS-red?style=for-the-badge&logo=vulkan" alt="Vulkan 1080p 60FPS">
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/dmillerzx/outrun2-decomp">
    <img src="https://img.shields.io/badge/Updates-Obtainium%20Ready-purple?style=for-the-badge" alt="Obtainium Ready">
  </a>
  <img src="https://img.shields.io/badge/Verified-Retroid%20Pocket%205-blueviolet?style=for-the-badge" alt="Verified on Retroid Pocket 5">
  <a href="https://github.com/dmillerzx/outrun2-decomp/blob/main/LICENSE">
    <img src="https://img.shields.io/github/license/dmillerzx/outrun2-decomp?style=for-the-badge&color=lightgrey" alt="License">
  </a>
  <img src="https://img.shields.io/badge/Game%20Data-BYOD%20Required-blue?style=for-the-badge" alt="BYOD Required">
  <a href="https://github.com/sponsors/dmillerzx">
    <img src="https://img.shields.io/badge/Sponsor-%40dmillerzx-pink?style=for-the-badge&logo=githubsponsors" alt="Sponsor @dmillerzx">
  </a>
  <a href="https://ko-fi.com/dmillerzx">
    <img src="https://img.shields.io/badge/Ko--fi-%40dmillerzx-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white" alt="Ko-fi @dmillerzx">
  </a>
  <a href="https://droidports.com/games/outrun-2006-coast-2-coast/">
    <img src="https://img.shields.io/badge/Listed%20on-DroidPorts-2ea44f?style=for-the-badge" alt="Listed on DroidPorts">
  </a>
  <br>
  <a href="https://github.com/dmillerzx/outrun2-decomp/issues">
    <img src="https://img.shields.io/github/issues/dmillerzx/outrun2-decomp?style=for-the-badge&color=orange" alt="GitHub Issues">
  </a>
  <a href="https://github.com/dmillerzx/outrun2-decomp/releases">
    <img src="https://img.shields.io/github/downloads/dmillerzx/outrun2-decomp/total?style=for-the-badge&color=teal" alt="Total Downloads">
  </a>
  <a href="https://github.com/dmillerzx/outrun2-decomp/commits/main">
    <img src="https://img.shields.io/github/last-commit/dmillerzx/outrun2-decomp/main?style=for-the-badge&label=Last%20Commit&color=blue" alt="Last Commit">
  </a>
  <a href="https://github.com/dmillerzx/outrun2-decomp/actions/workflows/android.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/dmillerzx/outrun2-decomp/android.yml?branch=main&style=for-the-badge&label=Android%20CI" alt="Android CI">
  </a>
</p>

> [!NOTE]
> **Native Android-Only Fork**: This repository is a community-driven fork maintained by [dmillerzx](https://github.com/dmillerzx) dedicated **exclusively to native Android (`arm64-v8a`) handheld releases** — actively maintained and verified on the **Retroid Pocket 5** (Qualcomm Snapdragon 865, Adreno 650, Android 13) and generic ARM64 handhelds.
>
> * **Android Releases Only**: We do **not** publish Windows, macOS, Switch, PS5, or Xbox releases from this repository. For other platforms and upstream decompilation work, visit [r4dius/outrun2-decomp](https://github.com/r4dius/outrun2-decomp).
> * **Issue Reporting**: Please report Android-specific issues on [dmillerzx/outrun2-decomp/issues](https://github.com/dmillerzx/outrun2-decomp/issues) rather than upstream desktop/console trackers.
> * **No Game Assets**: This repository and its releases contain **no game data or original executable**. You must provide your own legally obtained **OutRun 2006: Coast 2 Coast** PC (**Steam**) installation files.

> [!TIP]
> **Save Data & Checksum Verification**: Save files, pipeline caches, and runtime logs live in `/sdcard/Android/data/org.outrun2.c2c/files/` (back up this folder before uninstalling if a signing key ever rotates). Every release includes a `.sha256` file (`sha256sum -c outrun2-c2c-android-*.apk.sha256`).

<p align="center">
  <img src="docs/assets/icon.png" width="128" height="128" alt="OutRun 2006 Coast 2 Coast Icon" /><br>
  <b>Native Android Handheld Port (arm64-v8a / Vulkan)</b><br>
  <i>Verified at 1080p 60 FPS on Retroid Pocket 5 (Snapdragon 865 / Adreno 650)</i>
</p>

| In-Game 1080p 16:9 Widescreen (RP5) | Main Menu (RP5) |
| :---: | :---: |
| ![OutRun 2006 Coast 2 Coast in-game widescreen on Retroid Pocket 5](docs/assets/android-gameplay.png) | ![OutRun 2006 Coast 2 Coast main menu on Retroid Pocket 5](docs/assets/android-menu.png) |

---

### Upstream vs. This Fork

> **Latest Verified Build:** [`v1.1.21-preview`](https://github.com/dmillerzx/outrun2-decomp/releases/latest) — verified 1080p 60 FPS on Retroid Pocket 5 (Snapdragon 865 / Adreno 650)

| | Upstream (`r4dius/outrun2-decomp`) | This Fork (`dmillerzx/outrun2-decomp`) |
| :--- | :--- | :--- |
| **Target Hardware** | Desktop & consoles (Windows/Linux/Switch/PS5/Xbox) | Android `arm64-v8a` handhelds (RP5 primary target) |
| **APK Releases / Obtainium** | No Android release APKs | Signed, Obtainium-ready APKs + `.sha256` checksums |
| **Key Additions** | Core decomp & shared Vulkan renderer | In-app HD pack downloads, Edit Controls (`controls.ini`) & per-pad profiles, moveable touch controls, sleep/wake recovery, Adreno fixes |
| **Issue Tracker** | Upstream desktop/console tracker | [Android Issues](https://github.com/dmillerzx/outrun2-decomp/issues) |

### What Makes This Android Fork Different

| Feature | Android Handheld Implementation |
| :--- | :--- |
| **Shared Vulkan Renderer & Adreno Fixes** | Built on upstream's shared `src/render/vulkan/` backend with persistent pipeline caching (`OR2_PS5_VK_CACHE`), Adreno `UNORM*255` vertex fallback, and TBDR occlusion & render-pass optimizations |
| **Sleep/Wake, Clean Quit & 60 Hz Frame Pacing** | `recreate_swapchain()` sleep/wake recovery prevents black screens after Android OLED sleep; `SDL_QUIT`/`SDL_APP_TERMINATING` + `Ps5Audio` pause prevent background audio/hangs on quit; 60 Hz FIFO frame pacing and `WindowInsetsController` sticky immersive mode |
| **Zero-Touch, SAF & Read-Only Storage Fallback** | Auto-scans `<MicroSD>/ROMs/ports/outrun2006/`, `/sdcard/ROMs/ports/outrun2006/`, and `Android/data/org.outrun2.c2c/files/`, or lets you pick any folder via **Choose Folder**; falls back `options.ini` (`hd_pack`) and `SaveGame` to `Android/data/org.outrun2.c2c/files/` when the game root is read-only |
| **On-Device Executable Verification** | Reads `OR2006C2C.EXE` on-device, verifies every range against SHA-256 hashes (`src/system/exe_image_ranges.inc`), and generates `OR2006C2C.cache` automatically on first launch |
| **Handheld Controls, Touch & Haptics** | Xbox C2C force-feedback haptics with per-event sliders, opt-in gyro steering, native `16:9` / `4:3` / ultra-wide safe-area toggle, Xbox / Nintendo `PAD LAYOUT` toggle, procedural 3D Xbox ABXY badges, **in-app Edit Controls** (`controls.ini` remapping, per-controller profiles, trigger threshold, stick swap/invert, backup/restore), Power Menu **Arcade HUD** & **Direct Steering** toggles, and moveable/resizable onscreen touch controls with Edit Layout mode & opacity slider (auto-hidden when a physical gamepad is connected) |

---

### Exact Required Files & Checksums

Only the unmodified **Steam PC** release of *OutRun 2006: Coast 2 Coast* works. On first launch, the app extracts fixed data ranges from `OR2006C2C.EXE`, checks every range against pinned SHA-256 hashes in [`src/system/exe_image_ranges.inc`](src/system/exe_image_ranges.inc), and writes `OR2006C2C.cache`. Retail DVD, GOG, cracked, or patched executables have different layouts and will fail verification.

| File / Folder | Required? | Exact Spec / Verification | Android Path |
| :--- | :--- | :--- | :--- |
| `OR2006C2C.EXE` *(or pre-generated `OR2006C2C.cache`)* | **Required** | Unmodified **Steam PC** build (`962,560` bytes; every extracted range verified against `src/system/exe_image_ranges.inc` SHA-256 hashes) | `<game_root>/OR2006C2C.EXE` |
| `Cars/`, `Media/`, `Scripts/`, `Stage/`, `Sprite/` | **Required** | Unmodified Steam PC asset directories | `<game_root>/` |
| HD Texture Packs (`*.zip` or unpacked folders) | Optional | `OutRun2006Tweaks`-compatible packs (supports in-app download in **OPTIONS > INTERFACE > HD PACK** or manual copy) | `<game_root>/packs/<pack>.zip` or `<game_root>/packs/<pack>/` |
| Arcade (*OutRun 2 SP SDX* Lindbergh) | Optional | Original arcade `data/` tree (`or2g/disk0/Jennifer/data`) for arcade textures & models | `<game_root>/arcade/data/` (or directly in `<game_root>/arcade/`) |
| Xbox Bonus Courses (*OutRun 2* Xbox) | Optional | Original Xbox `media/data2.cvm` (Scud Race 6A–6D & Daytona USA 2 7A–7C) | `<game_root>/xbox/data2.cvm` |
| Scud Race F40 Extra Car | Optional | Original Scud Race ROM archive (auto-converted to `extra/scud_f40_gte_pmt.sz`) | `<game_root>/extra/scud.zip` |

---

### 🎮 Android Quick Start & Hardware Compatibility

1. **Download**: Grab the latest `outrun2-c2c-android-*.apk` from [GitHub Releases](https://github.com/dmillerzx/outrun2-decomp/releases/latest).
2. **Game Data Setup**: Copy your **OutRun 2006: Coast 2 Coast** PC (**Steam**) installation folder (`OR2006C2C.EXE`, `Media/`, `Cars/`, `Stage/`, `Scripts/`, `Sprite/`, etc.) to one of these auto-scanned paths, **or** place it anywhere on internal/MicroSD storage and select it via the in-app **Choose Folder** prompt on first launch:
   - `<MicroSD>/ROMs/ports/outrun2006/` *(recommended — any SD card UUID is detected automatically)*
   - `/sdcard/ROMs/ports/outrun2006/`
   - `/sdcard/Android/data/org.outrun2.c2c/files/` *(requires no special storage permission)*
3. **Diagnostic Logs**: Runtime and Vulkan diagnostics are written to `/sdcard/Android/data/org.outrun2.c2c/files/outrun2006.log`.
4. **Verified Hardware**: Locked 60 FPS at native 1080p on **Retroid Pocket 5** (Snapdragon 865 / Adreno 650, Android 13) and compatible ARM64 Android 11–14 handhelds.
5. **Obtainium Auto-Updates**: Add `https://github.com/dmillerzx/outrun2-decomp` in Obtainium with APK filter `outrun2-c2c-android-.*\.apk$` to receive automatic updates.

---

## Features

- **All Core Modes + Online / LAN**: **OutRun**, **Heart Attack**, **Time Attack**, **OutRun2SP**, **Coast 2 Coast**, **LAN** (UDP ports `41455..41457` with Wi-Fi `MulticastLock`), and community **Online** (`clarissa.port0.org` default via `online_server=`, with UPnP / chat / notices) run natively on Android (`arm64-v8a`). See [`android/README.md`](android/README.md#online--lan-multiplayer) for toggling `HIDE ONLINE TEXT` or changing the server.
- **Arcade (*OutRun 2 SP SDX*), Xbox Bonus Courses & Visual Enhancements**: Optional Arcade textures/models (`arcade/`), Xbox bonus courses (`xbox/data2.cvm`), Scud Race F40 (`extra/scud.zip`), HD texture packs (`packs/*.zip` via in-app download or manual copy), selectable PlayStation / Xbox / Switch button icon packs, and custom FLAC / WAV music.
- **Performance & Anti-Aliasing**: Race-loop CPU reductions (traffic, course objects, render queue, culling), >60 FPS interpolated cars/camera (60 Hz logic), opt-in mobile TBDR-tuned MIT **SMAA 1x** / FXAA / Off picker (defaults to Off), conservative Vulkan mode toggle (`OR2_CONSERVATIVE_MOBILE`), dynamic speed camera, mid-race radio skip toast, and SAF ZIP save backup/restore.
- **OutRun2006Tweaks Suite**: Integrated natively (`hi_def_characters`, `double_side_shading_fix`, `lens_flare_path_fix`, `right_bunki_anim_fix`, `sky_glow`, `car_base_shadow`, `particle_rendering_fix`, `screen_edge_cull_fix`, `anisotropic_filtering`, `z_precision_fix`, `pegasus_clop_fix`).

### Handheld Controls & Touch Overlay

| Input | Action |
| :--- | :--- |
| **Left Stick / D-Pad** | Steer / Menu Navigation |
| **RT (`ZR`) / `A`** | Accelerate / Confirm |
| **LT (`ZL`) / `B`** | Brake / Drift / Back |
| **LB (`L1`) / RB (`R1`)** | Shift Down / Shift Up (Manual) |
| **Start (`+`) / Select (`-`)** | Pause / View Change (hold Select or press Back for the quick menu: **Edit Controls**, **Edit Layout**, Quit) |
| **Touchscreen** | Moveable & resizable onscreen steering, pedals, sequential gear shift, and menu swipe/tap via **Edit Layout** (auto-hides when a physical gamepad is connected) |

> **Tip:** Open **Edit Controls** from the quick menu to remap gamepad buttons or keyboard keys, tune stick deadzone and analog trigger threshold, swap/invert sticks, save per-controller profiles (`controls_<pad>.ini`), or back up/restore `controls.ini`.

---

## Upstream Project & Credits

This Android port is based on **[r4dius/outrun2-decomp](https://github.com/r4dius/outrun2-decomp)**. Upstream decompilation, shared Vulkan renderer architecture, and `OutRun2006Tweaks` integration belong to the upstream contributors and original Sumo Digital / Sega AM2 release.

---

## More Android Ports

Check out my other native Android ports on [github.com/dmillerzx](https://github.com/dmillerzx) (**OutRun 2006**, **Castlevania: SotN**, **Diddy Kong Racing**, **Banjo-Kazooie**, **SSX 3**, **TimeSplitters Collection**), or track automatic APK updates with [Obtainium-Emulation-Pack](https://github.com/dmillerzx/Obtainium-Emulation-Pack).

---

## Support

Every port I maintain stays free and open source. If this build saved you some tinkering or brought a favorite game back to your handheld, you can toss a tip toward my AI dev usage and extra Mali/Snapdragon test hardware on [GitHub Sponsors](https://github.com/sponsors/dmillerzx), [Ko-fi](https://ko-fi.com/dmillerzx), or [Buy Me a Coffee](https://buymeacoffee.com/dmillerzx). Zero pressure—just playing it and filing bug reports helps plenty.
