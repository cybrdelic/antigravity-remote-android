# CybrRemote for Antigravity

Independent native Android remote companion (`com.cybrdelic.antigravity`) and local Node.js bridge daemon for monitoring, inspecting, and interacting with Google Antigravity™ sessions over LAN or Tailscale.

<p align="center">
  <a href="docs/media/trailer.mp4">
    <img src="docs/media/trailer_preview.gif" alt="CybrRemote for Antigravity Cinematic Reveal Trailer" width="100%" />
  </a>
  <br />
  <sub>
    <b>3D Product Reveal</b> &middot; Rendered at 1080p 60fps &mdash;
    <a href="docs/media/trailer.mp4">▶ Watch Full 1080p60 Trailer (MP4)</a>
  </sub>
</p>

## Screenshots

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/home.png" alt="Home Session Feed" width="250" /><br />
      <b>Home Command Feed</b><br />
      <sub>Live status dots, filters, swipe-peek Pin/Star &amp; Clear Glass composer</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/chat.png" alt="Chat Stream & Liquid Glass Composer" width="250" /><br />
      <b>Chat &amp; Liquid Glass HUD</b><br />
      <sub>Pill code badges, diff bars, checklist dock &amp; refractive bottom composer</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/media_stream.png" alt="Rich Media & Tool Stream" width="250" /><br />
      <b>Live Media &amp; Tool Stream</b><br />
      <sub>Inline image previews, horizontal media carousels &amp; step timelines</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/sidebar.png" alt="Thick Frosted Glass Sidebar" width="250" /><br />
      <b>Thick Frosted Sidebar</b><br />
      <sub>36dp frosted smoked drawer with zero background bleed (swipe-right)</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/overview.png" alt="Overview Sheet" width="250" /><br />
      <b>Session Overview Sheet</b><br />
      <sub>Tasks, Subagents, Review Changes, Files &amp; Usage meters (swipe-left)</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/settings.png" alt="Themes & Settings" width="250" /><br />
      <b>Themes &amp; Bridge Settings</b><br />
      <sub>21 themes, accent chips, Glass &amp; GI tiers, and ACP / Desktop Sync toggle</sub>
    </td>
  </tr>
</table>

## Highlights

- **Pure Android SDK Java UI** — zero Gradle or third-party Android UI dependencies; built directly with `aapt2`, `javac -source 17`, `d8`, `zipalign`, and `apksigner`.
- **Two-Tier AGSL Liquid Glass & Volumetric Global Illumination** (`GiBackdropView`, `LiveBlurBackdropView`, `LiquidGlassLensView`, `GlassSurfaceDrawable`):
  - **Clear Liquid Glass** for floating composers and action orbs with live backdrop capture, meniscus refraction, chromatic dispersion, and Fresnel specular rims (API 33+, with Canvas fallback on API 29–32).
  - **Thick Frosted Smoked Glass** (`36–40dp` blur + smoked tint) for text-dense panels (`Sidebar`, `Overview`, `Settings`, `Review Changes`, `Usage`).
- **Spring Physics, FLIP Animations & Gestures** (`Spring`, `FlipAnimator`, `GestureHelper`): damped spring choreography, FLIP list/card reordering transitions, edge back swipe, in-chat horizontal swipes (`→` Sidebar / `←` Overview), row swipe-peek Pin/Star, pull-to-refresh, and drag-to-dismiss sheets.
- **Full Session Telemetry & Controls**:
  - Live SSE/polling transcript streaming, collapsible thought/tool disclosures, Markdown with rounded inline code pills (`RoundedCodeSpan`), diff viewer, pinch-to-zoom lightbox + PDF page viewer, interactive questions/approvals, and context/quota meters.
  - Supports both Desktop Sync and official interactive `agy` ACP sessions via [bridge/acp-manager.mjs](bridge/acp-manager.mjs).

## Project Layout

- `src/com/cybrdelic/antigravity/` — Native Java Android client (`MainActivity`, `SheetsController`, `ApiClient`, `MarkdownRenderer`, `MediaViewer`, `UiWidgets`, AGSL shaders, springs, gestures, themes).
- `bridge/` — Dependency-free Node.js HTTP/SSE bridge (`server.mjs`, `acp-manager.mjs`, `start-bridge.ps1`).
- `res/`, `assets/`, `AndroidManifest.xml` — Android resources and Material icon font.
- `docs/` — Curated device screenshots (`docs/screenshots/`) and cinematic reveal trailer (`docs/media/`).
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

Prerequisites: Android SDK (`platforms/android-35`, `build-tools/35.0.0`, `platform-tools`) and JDK 17+ under `C:\android-build` (or adjust paths in `build.ps1`).

```powershell
.\build.ps1          # Compiles and signs build\antigravity-remote.apk
.\build.ps1 -Install # Builds and installs via adb
```

`build.ps1` reads your gitignored `bridge\bridge-config.json` at build time and writes defaults into the gitignored `res\values\bridge_defaults.xml`. You can also configure LAN/Tailscale URLs and bearer token at runtime inside **Settings -> Bridge Connection**.

## Terms of Service & Brand Compliance

This is an independent open-source personal companion project by Cybrdelic and is not affiliated with, sponsored by, or endorsed by Google LLC. Google and Antigravity are trademarks of Google LLC; CybrRemote uses original Cybrdelic app icons and branding.

In accordance with **Clause 6 of the Google Antigravity Additional Terms of Service**, this repository:
- Connects strictly to your own unmodified local Antigravity installation via sanctioned local interfaces (`agy acp --stdio` Agent Client Protocol, local `ConversationService` / `agentapi`, and read-only local session files).
- Contains **zero OAuth token shims or credential extraction**, **zero model/inference proxying**, **zero runtime binary patching**, and **zero multi-user account pooling**.
- Keeps live bridge and local host tokens out of version control via [.gitignore](.gitignore).

