<div align="center">

<img src="windows/BrokenPhone.App/Assets/Msix/Square150x150Logo.png" width="88" height="88" alt="BrokenPhone Logo" />

# BrokenPhone

### All-in-One Wireless Android ↔ Windows Continuity Bridge

*On-demand 48 kHz wireless microphone, instant two-way clipboard sync (text, links &amp; images), and clutter-free hybrid file transfer — united over a rock-solid 4-tier transport mesh that never drops and never hijacks your Wi-Fi.*

<p>
  <a href="https://github.com/likhonmain/BrokenPhone/releases/latest">
    <img src="https://img.shields.io/github/v/release/likhonmain/BrokenPhone?style=for-the-badge&color=0A84FF&label=Latest%20Release" alt="Latest Release" />
  </a>
  <a href="https://github.com/likhonmain/BrokenPhone/actions/workflows/build-and-release.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/likhonmain/BrokenPhone/build-and-release.yml?style=for-the-badge&label=CI%20Build" alt="CI Build Status" />
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-30D158?style=for-the-badge" alt="MIT License" />
  </a>
</p>

<p>
  <img src="https://img.shields.io/badge/Version-v2.0.3-0A84FF?style=flat-square" alt="Version v2.0.3" />
  <img src="https://img.shields.io/badge/Windows-10%20%2F%2011%20(.NET%208)-0078D6?style=flat-square&logo=windows" alt="Windows 10/11" />
  <img src="https://img.shields.io/badge/Android-10%20%E2%80%93%2016%20(Root%20%2B%20Non--Root)-30D158?style=flat-square&logo=android&logoColor=white" alt="Android 10-16" />
  <img src="https://img.shields.io/badge/Tests-40%20%2F%2040%20Passing-22A847?style=flat-square" alt="40/40 Tests Passing" />
  <img src="https://img.shields.io/badge/Audio-Opus%2048kHz%20%2B%20FEC-F9572A?style=flat-square" alt="Opus 48 kHz + FEC" />
</p>

<p>
  <a href="https://github.com/likhonmain/BrokenPhone/releases/latest"><b>⬇️ Download Windows &amp; Android (v2.0.3)</b></a>
  &nbsp;&bull;&nbsp;
  <a href="#-visual-tour"><b>🖼️ Screenshots</b></a>
  &nbsp;&bull;&nbsp;
  <a href="#-core-features"><b>✨ Features</b></a>
  &nbsp;&bull;&nbsp;
  <a href="#-whats-included-vs-whats-not"><b>⚖️ Scope &amp; Limitations</b></a>
  &nbsp;&bull;&nbsp;
  <a href="#-2-minute-quick-start"><b>🚀 Quick Start</b></a>
  &nbsp;&bull;&nbsp;
  <a href="FEATURES_LIST.md"><b>🤖 AI Context &amp; Full Feature Spec</b></a>
</p>

<br />

<img src="docs/images/hero-showcase.png" alt="BrokenPhone v2.0.1 — Windows Control Studio and Android Core Hub" width="100%" />

</div>

---

## 💡 Why BrokenPhone?

Daily phone-to-PC workflows on Windows are fragmented across half-working apps:
- **OEM Bridges (OnePlus Device Connect, etc.)** drop connections constantly, never auto-reconnect cleanly, refuse to work over mobile data / Bluetooth, and dump received files into buried folders you have to dig through in File Explorer.
- **Quick Share** routinely stalls on device discovery, crawls, or drops mid-transfer.
- **Microsoft Phone Link** locks you into one primary device (e.g., your Samsung tablet) and leaves your second phone stranded — forcing you to send files to yourself on Telegram.
- **Standalone Mic Apps (WO Mic, AudioRelay)** keep your Android mic locked 24/7, breaking WhatsApp/Messenger voice notes and phone calls.

**BrokenPhone** replaces all of them with one minimalist, open-source ecosystem built on top of [`BrokenMic`](https://github.com/likhonmain/BrokenMic)'s battle-tested 4-tier connectivity engine — uniting **Wireless Microphone**, **Two-Way Clipboard Sync**, and **Clutter-Free Hybrid File Transfer** with instant auto-reconnect and live two-way settings sync.

| Capability | **BrokenPhone v2.0.3** | Microsoft Phone Link | OEM Device Connect | Quick Share | AudioRelay / WO Mic |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **On-Demand Wireless Mic** *(phone mic closed when idle)* | **✅ WASAPI + Opus 48 kHz** | ❌ No | ❌ No | ❌ No | ⚠️ Always open |
| **Android Mic Yield** *(calls / WhatsApp never break)* | **✅ Non-Root + LSPosed** | — | — | — | ❌ Often conflicts |
| **Two-Way Clipboard** *(Text, Links &amp; Images)* | **✅ Live + LSPosed Bypass** | ⚠️ Samsung/select OEMs | ⚠️ Drops frequently | ❌ No | ❌ No |
| **Phone → PC Drag-Ready Floating Drop Card + `Ctrl+Alt+V`** | **✅ Yes (Zero Explorer)** | ❌ Folder dump | ❌ Folder dump | ❌ Folder dump | ❌ No |
| **PC → Phone Without Dumping Into `Downloads/`** | **✅ System-Wide Overlay** | ⚠️ Downloads dump | ⚠️ Flaky / drops | ⚠️ Downloads dump | ❌ No |
| **Works Over Mobile Data / 2nd Wi-Fi / Offline BT** | **✅ USB · Wi-Fi · Tailscale · BT** | ⚠️ Cloud / Wi-Fi | ❌ Same Wi-Fi / USB | ⚠️ Wi-Fi / BT flaky | ❌ LAN / USB only |
| **Instant Auto-Reconnect + Screen-Off Wake** | **✅ Broadcast + BLE + WoWLAN** | ⚠️ Inconsistent | ❌ Manual reconnect | ❌ Manual discovery | ❌ Manual click |
| **No Account / No Cloud / 100% Open Source** | **✅ MIT · Local / Direct** | ❌ Microsoft Account | ❌ Proprietary | ❌ Google / Closed | ❌ Paid / Closed |

---

## 🖼️ Visual Tour

### Windows Control Studio *(Live Captures)*
Resizable macOS-HIG sidebar interface with live acoustic metering, synced clipboard history, drag-and-drop file transfer, and a 5-theme Appearance Studio that tracks Windows &amp; Android Light/Dark mode automatically.

<p align="center">
  <img src="docs/images/windows-modules.png" alt="BrokenPhone Windows Control Studio — Microphone, Clipboard, Files, and Settings" width="100%" />
</p>

### Android Experience *(Porcelain Light, Frosted Bento Share &amp; System-Wide Overlay)*
Jetpack Compose Apple-HIG two-layer UI: calm high-contrast surfaces for content (`WCAG ≥ 4.5:1`), translucent frosted Liquid Glass for the floating 5-tab dock, Android 12+ hardware-blurred `1 + 2×2` Pastel Bento Share Sheet, and a true `TYPE_APPLICATION_OVERLAY` popup that renders over **any** foreground app on Android 10–16.

<p align="center">
  <img src="docs/images/android-showcase.png" alt="BrokenPhone Android UI — Porcelain Light Core Hub, Frosted Bento Share Sheet, and PC-to-Phone System Overlay" width="100%" />
</p>

### Hybrid Clutter-Free File Transfer *(Phone ↔ PC)*
Zero Explorer hunting on Windows and zero `Downloads/` spam on Android.

<p align="center">
  <img src="docs/images/hybrid-transfer-flow.png" alt="BrokenPhone Hybrid File Transfer — Floating Drop Card, Smart Paste, Win11 Context Menu, and Quick-Drop Edge Dock" width="100%" />
</p>

---

## ✨ Core Features

### 1. 🔌 4-Tier Zero-Conflict Connectivity Engine
BrokenPhone **never** creates a phone hotspot and **never** disconnects your laptop from Wi-Fi. It continuously probes and seamlessly switches across four transports in priority order:

| Priority | Transport | When It Activates Automatically |
| :---: | :--- | :--- |
| **1** | **🔌 USB (`adb reverse`)** | Phone plugged into your PC via USB (auto-bridged on ports `48821` + `48823`) |
| **2** | **📶 LAN Wi-Fi (UDP + TCP)** | Same local network — discovered automatically via UDP broadcast (`48819`), `/24` sweep, BLE beacon, and TCP/UDP Wake-on-Packet (`48822`) |
| **3** | **🌐 Tailscale Mesh** | Mobile data, second Wi-Fi, or away from your desk — live two-way **Tailscale ON/OFF** toggle in `Core` and Quick Settings |
| **4** | **🔵 Bluetooth Classic RFCOMM** | Completely offline fallback when both Wi-Fi and mobile data are unavailable (zero HFP audio degradation!) |

- **Built-In Offline QR Pairing:** Scan the Windows QR code directly inside Android using the bundled CameraX + ZXing scanner (zero Google Play Services needed) — or copy/paste Pairing JSON.
- **Live Two-Way Sync (`PacketType 10 / 11 / 19`):** Toggling any module (`Mic`, `Clipboard`, `Files`), changing Clipboard/Mic/Tailscale/File settings, or switching Themes/Fonts/Accents updates the other device live with monotonic revision conflict resolution.

---

### 2. 🎙️ Wireless Microphone *(100% BrokenMic Parity)*
- **True On-Demand Capture (Windows WASAPI + Privacy Fallback):** Phone `AudioRecord` stays completely **closed** in Standby (`0%` idle mic hold) and activates in ~250 ms the moment Discord, Google Meet, Zoom, OBS, or Antigravity opens the mic.
- **Studio-Clean 48 kHz Opus + FEC (or Raw PCM16):** Adaptive jitter buffer, bit-transparent raw voice default, live **Input Gain (`0.2x–4.0x`)** with soft-knee limiter, optional **80 Hz Low-Cut**, **Smooth Noise Gate (`-48 dB`)**, and drop-in **AI Noise Suppression (`rnnoise.dll`)**.
- **Works on Root &amp; Non-Root Phones:**
  - *Non-Root:* Intelligent mic-sharing backoff (`AudioRecordingCallback` / `TelephonyCallback`) + background FGS arming.
  - *Root / KernelSU Next + Vector/LSPosed:* Synchronous `<15 ms` `AppOpsService` Pre-Emptive Mic Yield (`0` leaked frames when Messenger/WhatsApp/Calls start), `ActiveServices` screen-off mic FGS exemption, and OxygenOS/ColorOS `HansCGroup` / `OplusProxyWakeLock` anti-freeze protection.
- **1-Click Virtual Mic Rename (`Broken Mic`):** Renames Windows' VB-CABLE input via CoreAudio COM `IPropertyStore` without UAC, plus auto-appearing Floating Live Voice HUD on Windows and draggable Live Pill on Android.

---

### 3. 📋 Two-Way Clipboard Sync *(Text, Links &amp; Images)*
- **Instant Event-Driven Sync:** Windows `AddClipboardFormatListener` ↔ Android `ClipboardManager` over the persistent reliable TCP Data lane (`48821`) or Bluetooth RFCOMM.
- **Text, URLs &amp; Screenshots/Images:** Preserves PNG transparency on Windows, supports configurable max image size (`5 / 10 / 15 / 25 MB`), optional Bluetooth JPEG compression, and rolling private Android cache (max 8 files — never spams your Gallery or `Downloads/`).
- **LSPosed Background Clipboard Hook (Rooted Phones):** Hooks `ClipboardService.clipboardAccessAllowed` strictly for `com.likhon.brokenphone` to remove Android 10–16 background clipboard read blocks and silence repetitive *"BrokenPhone pasted from your clipboard"* spam banners. *(Non-root users can tap the 1-tap **Sync Clip** button anytime.)*
- **Smart Safety &amp; Feedback:** SHA-256 dual-window echo-loop suppression, password/sensitive-clip filtering (`IS_SENSITIVE` / KeePass / Bitwarden / Windows `ExcludeClipboardContentFromMonitorProcessing`), 20-item history with 1-tap re-copy, and subtle debounced Android completion toasts.

---

### 4. 📁 Clutter-Free Hybrid File Transfer *(Parallel TCP Lane `48823`)*

#### Phone → PC *(Zero Explorer Hunting)*
Share any single or multi-file selection from Gallery, Files, or any Android app → **BrokenPhone** to open the **Android 12+ Hardware-Blurred Frosted Pastel Bento Sheet** and choose:
1. **Floating Card on PC *(Temporary — Default)*:** Stages invisibly in `%LOCALAPPDATA%\BrokenPhone\Staging\` (auto-cleans after 24h) and pops up an always-on-top, non-focus-stealing **Floating Drop Card** (`WS_EX_NOACTIVATE`) with non-locking image thumbnail — drag straight into WhatsApp, Facebook, Telegram, Antigravity, or Explorer, or press **`Ctrl + Alt + V` (Secret Smart Paste)** to paste directly into chats or Windows File Open (`#32770`) dialogs **without overwriting your normal clipboard**!
2. **Save to Default Folder *(Permanent)*:** Saves straight into `Documents\BrokenPhone` (or your custom PC folder).
3. **Choose Location *(Permanent)*:** Pops up a native Windows **Save As** dialog immediately.
4. **PC Clipboard:** Copies as `CF_HDROP` so you can navigate anywhere in Explorer and hit `Ctrl + V`.
5. **Open on PC:** Opens immediately in your laptop's default viewer while still letting you drag/save from the drop card.

#### PC → Phone *(Zero `Downloads/` Clutter)*
Send files or entire folders from Windows in **5 effortless ways**:
- **Windows 11 Top-Level Right-Click Menu** *(Native C++ x64 COM `IExplorerCommand` + Sparse MSIX — 1-click Enable in `Files` settings)*
- **Windows `Send to → BrokenPhone`** &amp; classic right-click menu *(works immediately, zero UAC)*
- **Visible Quick-Drop Screen-Edge Dock** *(always-accessible frosted pill at screen edge; drag &amp; drop files, click to browse, drag vertically to reposition, right-click to dock Left/Right or hide)*
- **`Ctrl + Alt + S`** *(sends currently selected files in File Explorer **or on your Windows Desktop**!)* &amp; **`Ctrl + Alt + Shift + S`** *(sends copied files/screenshots from clipboard!)*
- **Window-Wide Drag &amp; Drop** *(drop files anywhere onto the BrokenPhone window)*

On Android, files receive immediately into private staging even while locked (giving Windows an instant `DELIVERED` ACK and SHA-256 verification), and when unlocked pop up a **true system-wide `TYPE_APPLICATION_OVERLAY` Liquid Glass sheet** right over whatever app you're using — letting you:
- **1-Tap Save to Default** (`Documents/BrokenPhone`)
- **Tap a Pinned Quick-Save Folder** (`Documents/Study`, `Pictures/Saved`, `Documents/Work`, or your own custom pins)
- **Choose Folder…** *(Android SAF folder picker)*
- **Share Directly** · **Open Temp** · **Install APK &amp; Auto-Delete Installer** *(silent root `pm install -r` or system installer)* · **Discard**

---

### 5. 🎨 Synced Apple-HIG Appearance Studio
- **5 Curated Themes:** `Adaptive` *(tracks Windows &amp; Android Light/Dark live)*, `Porcelain Light`, `OLED Dark`, `Nordic Slate`, `Studio Mono`.
- **4 Typography Presets:** `Clean Sans` *(bundled Inter)*, `System`, `Jakarta` *(Plus Jakarta Sans)*, `Mono` *(JetBrains Mono)*.
- **7 WCAG-Verified Accent Swatches:** `Cobalt`, `Emerald`, `Indigo`, `Teal`, `Coral`, `Amber`, `Graphite` — with automatic foreground/link contrast calculation.

---

## ⚖️ What's Included vs. What's Not

Transparency matters. Here is the exact scope of **BrokenPhone v2.0.3**:

| ✅ Included &amp; Working Today | ❌ Intentionally Not Included / Current Limitations |
| :--- | :--- |
| 4-tier direct mesh (**USB ADB · LAN Wi-Fi · Tailscale · BT RFCOMM**) + BLE &amp; WoWLAN wake | **No cloud relay or user accounts** — works strictly over direct local network, Tailscale mesh, USB, or Bluetooth |
| Full **On-Demand 48 kHz Opus / PCM16 Wireless Mic** + DSP + Multi-phone primary/switch + Pre-emptive Yield | **No screen mirroring / remote Android app streaming** *(use `scrcpy` if you need screen control)* |
| **Two-Way Clipboard Sync** for text, URLs &amp; images + LSPosed Android 10–16 background read bypass | **No SMS, phone-call dialer, or Android notification mirroring** *(focused strictly on Mic, Clipboard &amp; Files)* |
| **Hybrid Bidirectional File Transfer** with Floating Drop Card, `Ctrl+Alt+V` Smart Paste, Win11 ShellExt, Quick-Drop Dock &amp; Android System-Wide Overlay | **Windows + Android only** — no macOS, Linux, or iOS clients yet |
| **Android 10–16 Root + Non-Root** support + 1-Tap KernelSU Next / OxygenOS optimizer + Offline QR scanner | **No folder-hierarchy zip/tree sync** — dragging a Windows folder expands and transfers its contained files; Android Share sends files only |
| **Standard Windows Installers** (Inno Setup `.exe`, WiX `.msi`) + **Self-Contained Portable `.zip`** (`./Data` mode) | **No transport-layer TLS on raw LAN/BT sockets** — relies on trusted LAN/USB/BT pairing or Tailscale's WireGuard encryption |
| **40 Automated Unit &amp; Integration Tests** covering protocol, audio, DSP, arbitration, config persistence, dual-lane clipboard, file-lane self-heal &amp; two-way sync | **Platform OS prerequisites:** Virtual mic requires free one-time **VB-CABLE**; Android background clipboard auto-read needs **LSPosed/root** (non-root uses 1-tap `Sync Clip`); Win11 top-level right-click menu needs Developer Mode or 1-click local cert trust (classic `SendTo`, Edge Dock &amp; hotkeys work with zero UAC) |

---

## 🧠 System Architecture

```mermaid
flowchart LR
    subgraph Android["📱 Android 10–16 (Single APK · Compose + Embedded LSPosed)"]
        UI["Apple-HIG Compose UI<br/>Core · Mic · Clip · Files · Settings<br/>+ Offline CameraX/ZXing QR Scanner"]
        MIC["MicCaptureEngine<br/>AudioRecord 48kHz → Opus/PCM16<br/>(Closed when PC Idle)"]
        CLIP_A["ClipboardSyncManager<br/>ClipboardManager + FileProvider Cache"]
        FILE_A["FileTransferManager<br/>Bento Share + TYPE_APPLICATION_OVERLAY"]
        HOOK["BrokenPhoneHook (LSPosed)<br/>AppOps Yield · ActiveServices FGS<br/>Hans Anti-Freeze · ClipboardService"]
        TM["4-Tier TransportManager<br/>USB · Wi-Fi · Tailscale · BT RFCOMM"]

        MIC --> TM
        CLIP_A <--> TM
        FILE_A <--> TM
        HOOK -.->|127.0.0.1:48899| MIC
        HOOK -.->|Bg Read Exemption| CLIP_A
        UI <--> TM
    end

    subgraph Windows["💻 Windows 10 / 11 (.NET 8 WPF + C++ COM ShellExt)"]
        ORCH["TransportOrchestrator<br/>UDP :48820 · Data TCP :48821<br/>File TCP :48823 · Wake :48822 · BT/BLE"]
        AUD["AudioPipeline + DSP<br/>Jitter Buffer · Opus FEC · Gain/HPF/Gate/RNNoise<br/>→ WASAPI Virtual Mic ('Broken Mic')"]
        CLIP_W["ClipboardSyncEngine + Bridge<br/>AddClipboardFormatListener + SHA-256 Guard"]
        FILE_W["FileTransferEngine + Overlays<br/>FloatingDropCard · EdgeDropPortal<br/>SmartPaste (Ctrl+Alt+V)"]
        SHELL["BrokenPhone.ShellExt.dll (C++ COM)<br/>Win11 Top-Level Menu + SendTo + Named Pipe"]

        ORCH --> AUD
        ORCH <--> CLIP_W
        ORCH <--> FILE_W
        SHELL -->|BrokenPhone_SendIpc_Pipe_v1| FILE_W
    end

    TM <==>|"BPHN v1 Binary Protocol (19 Packet Types)<br/>Media UDP :48820 · Control/Clip TCP :48821 · Bulk File TCP :48823"| ORCH
```

> 📖 For full wire-format tables see [`protocol/PROTOCOL.md`](protocol/PROTOCOL.md).  
> 🤖 For the complete technical architecture, invariants, file map, and AI modification guide see **[`FEATURES_LIST.md`](FEATURES_LIST.md)**.

---

## 🚀 2-Minute Quick Start

### Step 1 — Windows PC
1. Download from the [**Latest Release (v2.0.3)**](https://github.com/likhonmain/BrokenPhone/releases/latest):
   - **`BrokenPhone-Windows-x64-Setup.exe`** *(Recommended)* — Native Inno Setup wizard installing to the canonical `C:\Program Files\BrokenPhone` path (matching `.msi`), automatically migrating legacy installs, refreshing Start Menu + Desktop + Taskbar pinned + `SendTo` shortcuts &amp; Firewall rules, and launching unelevated; no .NET download needed.
   - **`BrokenPhone-Windows-x64.msi`** — Standard per-machine Windows Installer package (`C:\Program Files\BrokenPhone`, same canonical path as `.exe`) with pre-validate stop, cross-installer migration, shortcut &amp; Firewall repair, Finish-screen launch, and `msiexec` support.
   - **`BrokenPhone-Windows-x64-Portable.zip`** — Zero-install, zero-signing self-contained portable edition (`portable.mode` keeps config &amp; staging inside `./Data`).
2. Allow **Private &amp; Public** networks if Windows Defender Firewall prompts.
3. *(For Wireless Mic)* Under **Microphone**, install **VB-CABLE** once (1-click) and click **Rename** to set it to **`Broken Mic`**, then select **`Broken Mic`** as your default Windows **Input** device *(keep your normal speakers/headphones as Output)*.
4. *(Optional — Win11 Top-Level Right-Click)* Under **Files**, click **Enable** next to **Windows 11 Top-Level Menu** once to register the native COM `IExplorerCommand` menu item.

### Step 2 — Android Phone
1. Download and install **`BrokenPhone-Android-v2.0.3.apk`** from the [**Latest Release**](https://github.com/likhonmain/BrokenPhone/releases/latest).
2. Open **BrokenPhone → Core**, tap **Workstation / Scan QR**, and scan the QR code shown on your PC.
3. Grant **Display over other apps** so PC → Phone files pop up over any foreground app (instead of only inside BrokenPhone).
4. **Root / KernelSU Next + Vector/LSPosed users *(Recommended Power Mode)*:**
   - Enable **BrokenPhone** in LSPosed/Vector with scope **`System Framework` (`android`)** and reboot once.
   - Open **Settings → Apply 1-Tap KernelSU Optimizations** (auto-whitelists Doze/OxygenOS freezer and grants Audio, Overlay, Clipboard, All-Files &amp; APK install AppOps).
5. Flip the **Master Switch** ON — your phone and PC now stay seamlessly linked!

---

## ⌨️ Global Windows Hotkeys

| Hotkey | Action |
| :---: | :--- |
| **`Ctrl + Alt + V`** | **Secret Smart Paste** — pastes your latest phone drop into any app or Windows File Open dialog (`#32770`) while restoring your original clipboard |
| **`Ctrl + Alt + S`** | **Send Selected to Phone** — sends highlighted file(s) from File Explorer *or* Windows Desktop immediately |
| **`Ctrl + Alt + Shift + S`** | **Send Clipboard to Phone** — sends copied file(s) or a copied screenshot directly to your phone |
| **`Ctrl + Alt + M`** | **Mute / Unmute** Wireless Microphone globally (shows brief glass HUD banner) |
| **`Ctrl + Alt + P`** | **Master Power ON / OFF** across Mic, Clipboard &amp; Files |
| **`Ctrl + Alt + B`** | **Summon / Hide** the BrokenPhone Windows Control Studio |

---

## 🛠️ Building from Source

### Prerequisites
- **Windows:** [.NET 8 SDK](https://dotnet.microsoft.com/download/dotnet/8.0), [Inno Setup 6](https://jrsoftware.org/isinfo.php) *(for `.exe`)*, WiX v5 (`dotnet tool install --global wix --version 5.0.2`, *for `.msi`*), optional Visual Studio C++ Build Tools *(for `BrokenPhone.ShellExt.dll`)*
- **Android:** JDK 17 + Android SDK (API 36) + Gradle 8.13

### One-Command Local Build
```powershell
# Build Windows Release + run all 40 tests + package Setup.exe, .msi, and Portable.zip
.\build-all.ps1 -Release -PublishWindows -SkipAndroid

# Build Android Release APK (and optionally install via wireless ADB)
.\build-all.ps1 -Release -SkipWindows -InstallToDevice -AdbTarget 192.168.10.98:5555

# Build everything (Windows + Tests + Android)
.\build-all.ps1 -Release
```

### Automated Releases (GitHub Actions)
Pushes to `main`, `v*` tags, or manual `workflow_dispatch` runs trigger [`.github/workflows/build-and-release.yml`](.github/workflows/build-and-release.yml), which automatically builds the native Shell Extension, runs all **40 Windows tests**, packages `Setup.exe` + `.msi` + `Portable.zip`, builds the Android Release APK, generates `SHA256SUMS.txt`, and publishes to **GitHub Releases**.

---

## 📚 Documentation

- **[`FEATURES_LIST.md`](FEATURES_LIST.md)** — Exhaustive feature inventory, internal mechanisms, file map, invariants, and modification cookbooks *(designed as a drop-in AI context document)*.
- **[`protocol/PROTOCOL.md`](protocol/PROTOCOL.md)** — Complete `BPHN v1` binary frame layout, packet types (`1–19`), ports, and UUID specification.

---

<div align="center">

**Created by Tanvir Ahamed Likhon** • Licensed under the [MIT License](LICENSE)

</div>
