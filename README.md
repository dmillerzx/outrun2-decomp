# 📱 OutRun 2006 Coast 2 Coast — Community Native Android Port

<p align="center">
  <a href="https://github.com/dmillerzx/outrun2-decomp/releases/latest">
    <img src="https://img.shields.io/github/v/release/dmillerzx/outrun2-decomp?label=Latest%20Android%20APK&color=brightgreen&style=for-the-badge" alt="Latest Android APK">
  </a>
  <a href="https://github.com/dmillerzx/outrun2-decomp/releases">
    <img src="https://img.shields.io/badge/Platform-Android%20arm64--v8a-blue?style=for-the-badge&logo=android" alt="Platform: Android arm64-v8a">
  </a>
  <img src="https://img.shields.io/badge/Graphics-Vulkan%201.1%2B%201080p%2060FPS-red?style=for-the-badge&logo=vulkan" alt="Vulkan 1080p 60FPS">
  <img src="https://img.shields.io/badge/Updates-Obtainium%20Ready-purple?style=for-the-badge" alt="Obtainium Ready">
  <a href="https://github.com/dmillerzx/outrun2-decomp/issues">
    <img src="https://img.shields.io/github/issues/dmillerzx/outrun2-decomp?style=for-the-badge&color=orange" alt="GitHub Issues">
  </a>
</p>

> [!NOTE]
> **Native Android-Only Fork**: This repository is a community-driven fork maintained by [dmillerzx](https://github.com/dmillerzx) dedicated **exclusively to the native Android (`arm64-v8a`) handheld port** (verified on the Retroid Pocket 5 / Snapdragon 865 / Adreno 650).
>
> * **Android Releases Only**: We do **not** publish Windows, macOS, Switch, PS5, or Xbox releases from this repository. For other platforms and upstream decompilation work, visit [r4dius/outrun2-decomp](https://github.com/r4dius/outrun2-decomp).
> * **Shared Vulkan Renderer & Handheld Optimizations**: Built on upstream's shared `src/render/vulkan/` backend with persistent pipeline caching (`OR2_PS5_VK_CACHE`), Adreno `UNORM*255` vertex fallback, TBDR occlusion & render-pass optimizations, `recreate_swapchain()` sleep/wake recovery, 60 Hz FIFO frame pacing, Xbox C2C force-feedback haptics, onscreen touch controls (auto-hidden when a physical gamepad is connected), and `WindowInsetsController` immersive mode.
> * **Issue Reporting**: Please report Android-specific issues on [dmillerzx/outrun2-decomp/issues](https://github.com/dmillerzx/outrun2-decomp/issues) rather than upstream desktop/console trackers.

---

## Status

All core modes (**OutRun**, **Heart Attack**, **Time Attack**, **OutRun2SP**, **Coast 2 Coast**, and **Online** community servers) run natively on Android (`arm64-v8a`) with upstream's integrated enhancements:
- **Arcade (*OutRun 2 SP SDX*) & Visual Enhancements**: Optional Arcade textures, course/car models, car lighting, HUD artwork, sky glow, `OutRun2006Tweaks` HD texture pack support, selectable PlayStation / Xbox / Switch button icon packs, and custom FLAC / WAV music.
- **Performance & Rendering**: Race-loop CPU reductions (traffic, course objects, render queue, culling), >60 FPS interpolated cars/camera (60 Hz logic), and FXAA / SMAA / CMAA2 / MSAA options.
- **OutRun2006Tweaks Suite**: Integrated natively (`hi_def_characters`, `double_side_shading_fix`, `lens_flare_path_fix`, `right_bunki_anim_fix`, `sky_glow`, `car_base_shadow`, `particle_rendering_fix`, `screen_edge_cull_fix`, `anisotropic_filtering`, `z_precision_fix`, `pegasus_clop_fix`).

<p align="center">
  <img src="docs/assets/icon.png" width="128" height="128" alt="OutRun 2006 Coast 2 Coast Icon" /><br>
  <b>Native Android Handheld Port (arm64-v8a / Vulkan)</b><br>
  <i>Verified at 1080p 60 FPS on Retroid Pocket 5 (Snapdragon 865 / Adreno 650)</i>
</p>

| In-Game 1080p 16:9 Widescreen (RP5) | Main Menu (RP5) |
| :---: | :---: |
| ![OutRun 2006 Coast 2 Coast in-game widescreen on Retroid Pocket 5](docs/assets/android-gameplay.png) | ![OutRun 2006 Coast 2 Coast main menu on Retroid Pocket 5](docs/assets/android-menu.png) |

---

## What You Need From Your Game

This repository holds code only and **contains no game data or original executable**.

- Copy your **OutRun 2006: Coast 2 Coast** PC (**Steam**) installation folder (`OR2006C2C.EXE`, `Media/`, `Cars/`, `Stage/`, `Scripts/`, `Sprite/`, etc.) onto your Android device into one of these auto-scanned paths, **or** place it anywhere on internal/SD storage and select it from the in-app **Choose Folder** prompt on first launch:
  - `<MicroSD>/ROMs/ports/outrun2006/` *(recommended — any SD card UUID is detected automatically)*
  - `/sdcard/ROMs/ports/outrun2006/`
  - `/sdcard/Android/data/org.outrun2.c2c/files/` *(requires no special storage permission)*
- On first launch, the port reads `OR2006C2C.EXE` on-device, verifies every range against SHA-256 hashes (`src/system/exe_image_ranges.inc`), and generates `OR2006C2C.cache` automatically.
- Diagnostics are written to `/sdcard/Android/data/org.outrun2.c2c/files/outrun2006.log`.

### Handheld Controls, Touch Overlay & Obtainium

| Input | Action |
| :--- | :--- |
| **Left Stick / D-Pad** | Steer / Menu Navigation |
| **RT (`ZR`) / `A`** | Accelerate / Confirm |
| **LT (`ZL`) / `B`** | Brake / Drift / Back |
| **LB (`L1`) / RB (`R1`)** | Shift Down / Shift Up (Manual) |
| **Start (`+`) / Select (`-`)** | Pause / View Change (hold Select or press Back for Quit prompt) |
| **Touchscreen** | Onscreen steering, pedals, gear shift, and menu swipe/tap (auto-hides when a physical gamepad is connected) |

- **Obtainium**: Add `https://github.com/dmillerzx/outrun2-decomp` in Obtainium with APK filter `outrun2-c2c-android-.*\.apk$` to receive automatic updates.
