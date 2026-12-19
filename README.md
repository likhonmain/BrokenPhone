# BrokenPhone v2.0

**All-in-One Wireless Phone ↔ Windows Bridge — On-Demand Microphone, Two-Way Clipboard Sync, and Clutter-Free File Transfer**

Built on top of `BrokenMic`'s 4-tier zero-conflict connectivity engine (**USB ADB → LAN Wi-Fi → Tailscale Mesh → Bluetooth Classic RFCOMM** + BLE beacon + hardware Wake-on-Packet + OxygenOS/AOSP anti-freeze hooks), `BrokenPhone` unites three independent modules under one Liquid Glass interface with **live two-way Settings, Feature, and Appearance sync**.

## Features

### 1. Core Connectivity Engine
- **4-Tier Auto-Switching Transport Mesh:** USB ADB → LAN Wi-Fi → Tailscale Mesh (with instant two-way ON/OFF toggle) → Bluetooth Classic RFCOMM.
- **Built-in Offline QR Scanner** (Android CameraX + ZXing core, zero Google Play Services) to pair directly with the Windows QR code, plus manual JSON paste.
- **Live Two-Way Sync:** Toggling modules (`Mic`, `Clipboard`, `Files`), settings (Clipboard rules, Mic DSP/codec/capture mode, Tailscale toggle, File transfer defaults), or Appearance syncs immediately between Windows and Android.

### 2. Wireless Microphone *(100% BrokenMic Parity)*
- Windows **WASAPI On-Demand Capture** — phone microphone stays closed until Discord, Meet, Zoom, OBS, or Antigravity requests audio.
- **48 kHz Opus + FEC** over low-latency UDP (`<20 ms` LAN RTT), 32-bar live acoustic visualizer, Input Gain (`0.2x–4.0x`), 80 Hz Low-Cut, Noise Gate, optional RNNoise, 1-click Virtual Mic rename (`Broken Mic`), and Auto-Appearing Floating Live HUD.
- **Root / KernelSU Next + Vector/LSPosed Integration:** Real-time 2×2 shield diagnostics (KernelSU Root, Doze Shield, LSPosed Hook, Storage), Pre-Emptive Mic Yield, and Screen-Off Capture (with full non-root fallback).

### 3. Two-Way Clipboard Sync *(Text, Links & Images)*
- Instant event-driven sync (**Windows `AddClipboardFormatListener` ↔ Android `ClipboardManager`**) over the persistent TCP Data lane (`48821`) or Bluetooth RFCOMM.
- **Root / LSPosed `ClipboardService` Hook:** Removes Android 10–16 background clipboard restrictions and suppresses repetitive paste-toast banners strictly for `com.likhon.brokenphone`.
- Preserves PNG transparency on Windows, uses a rolling private cache on Android (zero `Pictures/` or `Downloads/` clutter), blocks password/sensitive clips, prevents echo loops via SHA-256 hashing, and displays subtle Android confirmation toasts on sync.

### 4. Frictionless, Clutter-Free File Transfer *(Parallel Bulk TCP Lane `48823`)*
- **Phone → PC (Icon-Rich Smart Choices on Mobile + Hybrid PC Drop Card):**
  - Tap **Share → BrokenPhone** to choose:
    1. **Floating Card on PC (Temporary):** Pops up an always-on-top, non-focus-stealing draggable card with thumbnail preview to drop straight into WhatsApp, Facebook, Telegram, Antigravity, or Explorer — plus **`Ctrl+Alt+V` Smart Paste** (leaves your text/image clipboard untouched and works in Windows File Open dialogs!) and auto-cleaning temporary staging.
    2. **Save to PC Default Folder (Permanent)**
    3. **Choose Save Location on PC (Permanent — Windows Save As Dialog)**
    4. **Copy File to PC Clipboard (`Ctrl+V` in Explorer or any app)**
    5. **Open Directly on PC**
- **PC → Phone (Zero `Downloads/` Clutter):**
  - Send from Windows via **Windows 11 Top-Level Right-Click Menu** (native C++ COM `IExplorerCommand` Sparse MSIX), **Right-Click → Send to → BrokenPhone**, **`Ctrl+Alt+S`** on selected Explorer **or Desktop** files, **`Ctrl+Alt+Shift+S`** for copied files/screenshots, the visible **Quick-Drop Screen-Edge Dock**, or drag-and-drop onto the BrokenPhone window.
  - Receives immediately into invisible Android staging even when locked, shows an Android confirmation toast, and opens a **1-Tap Quick-Folder Popup** (`Confirm Default`, `Pinned Folders`, `Choose Other Folder`, `Share Directly`, `Open Temp`, or `Install APK & Delete`).

### 5. Synced Liquid Glass Appearance Studio
- 5 curated themes (**Obsidian Lime**, **System Adaptive** [tracks Windows & Android Light/Dark live], **Graphite Mono**, **Daylight Paper**, **Nordic Slate**), 3 font presets (**Jakarta**, **System**, **Mono**), and 8 accent swatches — syncing live between Windows and Android.

## Downloads

Get the latest pre-built binaries from [GitHub Releases](https://github.com/likhonmain/BrokenPhone/releases):
- **`BrokenPhone-Windows-x64-Setup.exe`** — **Recommended** standard Windows 11/10 x64 installer (self-contained, no .NET runtime required; native Setup Wizard supporting All-Users `Program Files` or Per-User install, Start Menu + Desktop + `SendTo` shortcuts with taskbar pinning support, Explorer context menu, silent tray auto-start, and clean uninstaller).
- **`BrokenPhone-Windows-x64.msi`** — Standard Windows Installer `.msi` package (self-contained, per-machine `Program Files` install with Repair/Modify/Uninstall support and `msiexec` deployment).
- **`BrokenPhone-Windows-x64-Portable.zip`** — True self-contained portable Windows edition (no install, no .NET runtime, and no signing required; keeps config and staging locally in `./Data`).
- **`BrokenPhone-Android-v2.0.0.apk`** — Android 10–16 app + embedded LSPosed module + offline QR scanner in a single APK.
- **`SHA256SUMS.txt`** — SHA-256 verification checksums.

## Building from Source

```powershell
# Build Windows Release + Native Win11 ShellExt + Run 34 Unit Tests + Package Setup Installer
.\build-all.ps1 -Release -PublishWindows -SkipAndroid

# Build Android Release APK (and optionally install via wireless ADB)
.\build-all.ps1 -Release -SkipWindows -InstallToDevice -AdbTarget 192.168.10.98:5555
```

---
**Created by Tanvir Ahamed Likhon** • [GitHub](https://github.com/likhonmain/BrokenPhone) • MIT License
