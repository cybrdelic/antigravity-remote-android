# Antigravity Remote Android

Native Android remote companion (`com.cybrdelic.antigravity`) and local Node.js bridge daemon for monitoring, inspecting, and interacting with Google Antigravity sessions over LAN or Tailscale.

## Highlights

- **Pure Android SDK Java UI** (zero Gradle / third-party Android dependencies, compiled directly with `aapt2`, `javac -source 17`, `d8`, `zipalign`, and `apksigner`).
- **Two-Tier AGSL Liquid Glass & Volumetric Global Illumination** (`GiBackdropView`, `LiveBlurBackdropView`, `LiquidGlassLensView`, `GlassSurfaceDrawable`):
  - **Clear Liquid Glass** for floating composers and action orbs with live backdrop capture, refraction, chromatic dispersion, and Fresnel highlights (API 33+, with clean Canvas fallback on API 29–32).
  - **Thick Frosted Smoked Glass** for dense overlay panels (Sidebar Drawer, Settings, Overview, File/Diff previews, Usage & Context).
- **Physics-Driven Gestures & FLIP Layout Transitions** (`Spring`, `FlipAnimator`, `GestureHelper`): damped spring physics, edge & in-chat horizontal swipes to open Chats/Overview, swipe-to-pin/star rows, pull-to-refresh, and drag-to-dismiss sheets.
- **Full Session Telemetry & Controls**:
  - Live transcript streaming, collapsible thought/tool steps, inline Markdown with pill code badges, diff highlights, image gallery viewer, interactive questions/approvals, usage/context meters, and project grouping/filtering.
  - Supports both Desktop Sync and official interactive `agy` ACP sessions via [bridge/acp-manager.mjs](bridge/acp-manager.mjs).

## Project Layout

- `src/com/cybrdelic/antigravity/` — Native Java Android client (`MainActivity`, `SheetsController`, `ApiClient`, `MarkdownRenderer`, `MediaViewer`, `UiWidgets`, shaders, physics, gestures, themes).
- `bridge/` — Dependency-free Node.js HTTP/SSE bridge (`server.mjs`, `acp-manager.mjs`, `start-bridge.ps1`).
- `res/`, `assets/`, `AndroidManifest.xml` — Android resources and Material icon font.
- `build.ps1` — Command-line APK build & signing script targeting Android SDK 35 (`minSdk 29`).

## Quick Start

### 1. Configure & Start the Host Bridge

```powershell
cd bridge
Copy-Item bridge-config.example.json bridge-config.json
# Edit bridge-config.json with your LAN / Tailscale IP and a random bearer token
.\start-bridge.ps1
```

Optional environment variables:
- `ANTIGRAVITY_BRAIN_ROOT` (defaults to `~/.gemini/antigravity/brain`)
- `ANTIGRAVITY_SCRATCH_ROOT` (defaults to `~/.gemini/antigravity/scratch`)
- `ANTIGRAVITY_AGENTAPI_BAT` (defaults to `~/.gemini/antigravity/bin/agentapi.bat`)
- `ANTIGRAVITY_LS_ADDRESS` & `ANTIGRAVITY_CSRF_TOKEN`

### 2. Build & Install the Android APK

Prerequisites: Android SDK (`platforms/android-35`, `build-tools/35.0.0`, `platform-tools`) and JDK 17+ under `C:\android-build` (or update paths in `build.ps1`).

```powershell
.\build.ps1          # Compiles and signs build\antigravity-remote.apk
.\build.ps1 -Install # Builds and installs via adb
```

`build.ps1` reads your gitignored `bridge\bridge-config.json` at build time and writes defaults to the gitignored `res\values\bridge_defaults.xml`. You can also configure LAN/Tailscale URLs and bearer token at runtime inside **Settings -> Bridge Connection**.
