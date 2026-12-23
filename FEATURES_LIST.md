# BrokenPhone — Complete Feature Inventory & AI Technical Context (`v2.0.3`)

> **Purpose of this document:** This file is the single-source-of-truth architectural specification and AI context briefing for **BrokenPhone** (`https://github.com/likhonmain/BrokenPhone`, created by **Tanvir Ahamed Likhon**).  
> Feed this file to any AI coding assistant so it immediately understands **what every feature does**, **how every internal mechanism works**, **which files own each behavior**, **what invariants must never be broken**, and **exact checklists for safely adding or modifying features**.

---

## 1. System Identity, Scope & High-Level Architecture

**BrokenPhone** is a dual-platform (**Windows 10/11 .NET 8 WPF + C++ COM ShellExt** ↔ **Android 10–16 Jetpack Compose + embedded LSPosed module**) direct continuity bridge. It extends `BrokenMic`'s 4-tier wireless connectivity engine to unite three independently toggleable modules under a single Apple-HIG two-layer UI with live two-way sync:

1. **Core Connectivity Engine:** 4-tier zero-conflict transport waterfall (`USB ADB` → `LAN Wi-Fi` → `Tailscale Mesh` → `Bluetooth Classic RFCOMM`) + BLE beacon + WoWLAN wake + offline QR pairing + multi-phone arbitration.
2. **Wireless Microphone *(100% BrokenMic Parity)*:** Windows WASAPI on-demand trigger, 48 kHz Opus/PCM16 streaming, adaptive jitter buffer, transparent raw-default DSP chain, 1-click Virtual Mic rename (`Broken Mic`), non-root mic-sharing backoff + rooted LSPosed `<15 ms` pre-emptive mic yield & screen-off capture.
3. **Two-Way Clipboard Sync:** Event-driven text, link, and image sync with SHA-256 dual-window echo suppression, sensitive/password filtering, Bluetooth compression, rolling private cache, Android completion toasts, and LSPosed background read bypass.
4. **Clutter-Free Hybrid File Transfer:** Parallel bulk TCP lane (`48823`) with SHA-256 verification and zero `Downloads/` spam:
   - **Phone → PC:** Android Frosted Pastel Bento Share Sheet (5 modes) → Windows always-on-top `FloatingDropCardWindow` (`WS_EX_NOACTIVATE`) + `Ctrl+Alt+V` Secret Smart Paste (preserves normal clipboard + injects paths into `#32770` File Open dialogs) + auto-cleaning staging.
   - **PC → Phone:** Native C++ COM `IExplorerCommand` Win11 top-level right-click menu + `SendTo` + classic shell menu + visible `EdgeDropPortalWindow` Quick-Drop Dock + `Ctrl+Alt+S` (Explorer + Desktop) + `Ctrl+Alt+Shift+S` → Android system-wide `WindowManager.TYPE_APPLICATION_OVERLAY` 1-tap Quick-Folder popup + 1-tap APK Install & Delete.

### Critical Design Invariants ("DO NOT BREAK")
1. **Isolated from `BrokenMic`:** Uses dedicated ports (`48819–48823`, `48899`), protocol magic `"BP"` (`0x42, 0x50`), discovery magic `"BPHN_DISCOVER_V1"`, wake magic `"BPHN_WAKE"`, BLE magic `"BPHN"`, RFCOMM UUID `7b425048-4e00-4e45-5400-42524f4b454e`, and package ID `com.likhon.brokenphone`. Never collide with `BrokenMic` (`48719–48722`, `48799`, `com.likhon.brokenmic`).
2. **Never Hijack Laptop Wi-Fi:** Never create a Wi-Fi Direct / mobile hotspot bridge. Always stay strictly on the 4-tier zero-conflict mesh.
3. **Zero Idle Mic Lock:** In `AutoOnDemand` mode, Android `AudioRecord` must stay closed whenever Windows `WasapiMicMonitor` reports no active capture client.
4. **Never Send `PONG` to an Unregistered Peer:** If Windows receives `PING` from an expired/unknown peer, reply with `GOODBYE(REHELLO_REQUIRED)` — never `PONG` (which traps Android in a zombie Standby state).
5. **Never Crash `AppConfig.Save()` on `double.NaN` / `Infinity`:** All nullable window coordinates (`HudLeft`, `HudTop`, `DropDockTop`, `WindowLeft`, `WindowTop`, `WindowWidth`, `WindowHeight`) and float gain/threshold values MUST be sanitized before `JsonSerializer.Serialize` and written atomically via `.tmp` + `File.Move(..., overwrite: true)`.
6. **Zero Disk Locks on Staged Files:** Windows image thumbnails in `FloatingDropCardWindow` MUST load via `File.ReadAllBytes()` → `MemoryStream` (`BitmapCacheOption.OnLoad`), never `UriSource`, so Explorer/WhatsApp/auto-clean can move or delete files freely.
7. **Always Use `TYPE_APPLICATION_OVERLAY` for Background Android File Popups:** On Android 14–16 / OxygenOS 16, calling `context.startActivity()` from a background service is silently dropped even with `SYSTEM_ALERT_WINDOW`. Always render `IncomingFileOverlay` directly via `WindowManager` when overlay permission is granted, and use `ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED` on `PendingIntent` when launching SAF/Share/View intents from the overlay.
8. **Zero Downloads Clutter:** Neither Windows nor Android ever drops temporary transfers into the user's `Downloads` folder. Windows uses `%LOCALAPPDATA%\BrokenPhone\Staging\` (or `./Data/Staging` in portable mode); Android uses `context.cacheDir/staged_incoming/`.
9. **Monotonic LWW Sync & Echo Suppression:** All synced state (`FeatureSync`, `AppearanceSync`, `SettingsSync`) uses monotonic `max(nowUtcMs, rev + 1)` revisions with strict `remoteRev > localRev` adoption, and clipboard uses dual-window SHA-256 hash guards so ping-pong loops cannot occur.
10. **Hook Safety:** Every LSPosed hook in `BrokenPhoneHook.kt` must be wrapped in `try/catch(Throwable)`, scoped strictly to `com.likhon.brokenphone`, and never block `system_server` > 40 ms (`35 ms` socket read timeout on `127.0.0.1:48899`).

---

## 2. Complete Repository & File Map

### Windows (`windows/`)
| Layer | File | Responsibility |
| :--- | :--- | :--- |
| **Protocol** | `windows/BrokenPhone.Core/Protocol/Packet.cs` | 16-byte `BPHN v1` serializer/parser, `ReadFromStreamAsync`, JSON & Ping/Pong helpers |
| **Protocol** | `windows/BrokenPhone.Core/Protocol/Models.cs` | `ProtocolConstants`, `PacketType` (`1–19`), `PacketFlags`, all JSON payload DTOs, `BinaryChunkCodec`, `LiveTelemetrySnapshot` |
| **Config** | `windows/BrokenPhone.Core/Config/AppConfig.cs` | Full persisted config, `portable.mode` (`./Data`) detection, NaN/range sanitization, atomic `.tmp` save, `%TEMP%\brokenphone_config_err.txt` logging |
| **Transports** | `windows/BrokenPhone.Core/Transports/TransportOrchestrator.cs` | Central state machine: UDP audio (`48820`), Data TCP (`48821`), File TCP (`48823`), Discovery (`48819`), WoWLAN wake (`48822`), BLE beacon, BT RFCOMM, ADB reverse auto-bridge, multi-phone arbitration, `FeatureSync` / `AppearanceSync` / `SettingsSync` reconciliation |
| **Transports** | `windows/BrokenPhone.Core/Transports/UdpAudioServer.cs` | UDP socket server for low-latency LAN/Tailscale Opus audio & LAN discovery broadcast responder |
| **Transports** | `windows/BrokenPhone.Core/Transports/TcpAudioServer.cs` | Framed TCP stream server (instantiated for Data lane `:48821` and Bulk File lane `:48823`) |
| **Transports** | `windows/BrokenPhone.Core/Transports/BluetoothRfcommServer.cs` | WinRT `RfcommServiceProvider` listener for offline Bluetooth Classic RFCOMM (`7b425048-4e00-4e45-5400-42524f4b454e`) |
| **Transports** | `windows/BrokenPhone.Core/Transports/BleBeaconPublisher.cs` | WinRT `BluetoothLEAdvertisementPublisher` broadcasting `"BPHN"` + IPv4 + UDP port + flags under Company ID `0xFFFF` |
| **Transports** | `windows/BrokenPhone.Core/Transports/NetworkInfoHelper.cs` | Enumerates active LAN IPv4, Tailscale `100.64.0.0/10` IPv4, and local Bluetooth adapter MAC |
| **Audio/Mic** | `windows/BrokenPhone.Core/Audio/AudioPipeline.cs` | Concentus Opus 48 kHz decoder, adaptive sequence jitter buffer (`1–6` frames; transport-hinted `USB=1, LAN=2, TS=3, BT=4`), FEC/PLC concealment, RFC 3550 jitter estimator |
| **Audio/Mic** | `windows/BrokenPhone.Core/Audio/DspProcessor.cs` | Raw transparent default + optional 80 Hz 2nd-order Butterworth HPF, optional native `rnnoise.dll`, smooth `-48 dB` Noise Gate, `0.2x–4.0x` Gain + soft-knee limiter |
| **Audio/Mic** | `windows/BrokenPhone.Core/Audio/WasapiAudioOutput.cs` | NAudio WASAPI low-latency renderer feeding the virtual microphone cable (VB-CABLE Input) |
| **Audio/Mic** | `windows/BrokenPhone.Core/Audio/WasapiMicMonitor.cs` | `IAudioSessionManager2` capture monitor + Windows Privacy ConsentStore registry fallback; excludes own PID; configurable grace period (`1500 ms`) |
| **Audio/Mic** | `windows/BrokenPhone.Core/Audio/VirtualCableHelper.cs` | VB-CABLE detection, 1-click installer helper, and zero-UAC CoreAudio COM `IPropertyStore` rename to `"Broken Mic"` |
| **Audio/Mic** | `windows/BrokenPhone.Core/Audio/LevelMeter.cs` | Peak/RMS dBFS acoustic meter with smooth decay |
| **Clipboard** | `windows/BrokenPhone.Core/Clipboard/ClipboardSyncEngine.cs` | Two-way text/link/chunked-image sync (`48 KB` TCP / `16 KB` BT chunks), SHA-256 echo guard (`3.0 s` remote / `1.2 s` local), 20-item history |
| **Files** | `windows/BrokenPhone.Core/Files/FileTransferEngine.cs` | Bidirectional chunked transfer (`64 KB` TCP / `16 KB` BT), SHA-256 verification, multi-file batch collector, PC staging & 30-min periodic auto-clean timer |
| **App Host** | `windows/BrokenPhone.App/App.xaml` & `App.xaml.cs` | Single-instance mutex (`BrokenPhone_SingleInstance_Mutex`), CLI `--send` & bare-path parsing, 6 global Win32 hotkeys, phone batch action router, power suspend/resume hooks |
| **App UI** | `windows/BrokenPhone.App/MainWindow.xaml` & `.cs` | Resizable (`860×620`, min `740×520`) Apple macOS-HIG sidebar window (`WindowChrome`), 5 tabs (`Core`, `Microphone`, `Clipboard`, `Files`, `Settings`), QR pairing (`QRCoder`), 28-bar 60 fps visualizer, live badges |
| **Overlays** | `windows/BrokenPhone.App/FloatingDropCardWindow.xaml` & `.cs` | Always-on-top non-focus-stealing (`WS_EX_NOACTIVATE`) frosted drop card with non-locking thumbnail, `DragDrop.DoDragDrop` (`CF_HDROP`), `Copy / Save / Save As... / Open` |
| **Overlays** | `windows/BrokenPhone.App/EdgeDropPortalWindow.xaml` & `.cs` | Visible screen-edge **Quick-Drop Dock** pill (`36×102` resting → `248×136` drag-expanded), vertical drag positioning (`DropDockTop`), click-to-browse, right-click Left/Right/Hide menu |
| **Overlays** | `windows/BrokenPhone.App/LiveHudWindow.xaml` & `.cs` | Auto-appearing `WS_EX_NOACTIVATE` Floating Live Voice HUD (12-bar meter, transport/RTT, active recording app, quick mute, transient toast banners) |
| **App Services** | `windows/BrokenPhone.App/Services/ThemeManager.cs` | 5 synced themes, 4 fonts (`Inter`, `Segoe UI Variable`, `Plus Jakarta Sans`, `JetBrains Mono`), 7 WCAG accents, live `SystemEvents.UserPreferenceChanged` listener |
| **App Services** | `windows/BrokenPhone.App/Services/WindowsClipboardBridge.cs` | Hidden Win32 `AddClipboardFormatListener` HWND, PNG transparency preservation, sensitive clipboard format detection, temporary suppression during Smart Paste |
| **App Services** | `windows/BrokenPhone.App/Services/SmartPasteHelper.cs` | `Ctrl+Alt+V`: backs up current clipboard, injects `CF_HDROP` (or quoted paths + `Enter` if foreground HWND class is `#32770` File Open dialog), sends `Ctrl+V`, restores original clipboard after `420 ms` |
| **App Services** | `windows/BrokenPhone.App/Services/ShellIntegrationService.cs` | Named-pipe IPC server (`BrokenPhone_SendIpc_Pipe_v1`, `240 ms` multi-file batcher), HKCU classic shell keys, `SendTo` shortcut, Sparse MSIX registration & interactive UAC cert trust |
| **App Services** | `windows/BrokenPhone.App/Services/ExplorerSelectionHelper.cs` | COM `Shell.Application` / `IShellWindows` inspector retrieving highlighted items from foreground File Explorer **or** Windows Desktop (`Progman`/`WorkerW` via `SWC_DESKTOP = 8`) |
| **Tray & Win32** | `windows/BrokenPhone.App/TrayController.cs`, `NativeMethods.cs` | Color-coded dynamic tray icon, tray context menu, Win32 P/Invokes (`RegisterHotKey`, `EnsureTopmostNoActivate`, DWM dark/border styling, Start Menu / SendTo `.lnk` creation) |
| **Win11 ShellExt** | `windows/BrokenPhone.ShellExt/BrokenPhoneShellExt.cpp`, `.def`, `AppxManifest.xml`, `build-shellext.ps1` | Pure C++ x64 COM `IExplorerCommand` DLL (`CLSID {B7D8F140-6A12-4F53-9B9C-488210B90001}`) packaged as signed Sparse MSIX (`Likhon.BrokenPhone.ShellExt`) forwarding selected files over `BrokenPhone_SendIpc_Pipe_v1` |
| **Installers** | `windows/installer/BrokenPhone.iss`, `BrokenPhone.wxs`, `License.rtf` | Unified per-machine Inno Setup 6 `.exe` and WiX v5 `.msi` both targeting `C:\Program Files\BrokenPhone` (`AppId` / `UpgradeCode {9F3E7A12-4C8B-4E21-9A63-5D2B1F80C4E1}`, `AppUserModelID TanvirLikhon.BrokenPhone`) with cross-installer cleanup, pre-validate process stop, Firewall reset, `--repair-integration` Taskbar/Start Menu/Desktop/SendTo/MSIX refresh, and unelevated post-install launch |
| **Tests** | `windows/BrokenPhone.Tests/*.cs` | 40 xUnit automated tests across 7 test files (protocol, audio, DSP, orchestrator, hardware integration, live device, ecosystem) |

### Android (`android/app/src/main/`)
| Layer | File | Responsibility |
| :--- | :--- | :--- |
| **Manifest** | `AndroidManifest.xml` | Permissions (`RECORD_AUDIO`, `CAMERA`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`, `SYSTEM_ALERT_WINDOW`, `MANAGE_EXTERNAL_STORAGE`, `REQUEST_INSTALL_PACKAGES`, `BLUETOOTH_*`), LSPosed metadata, `ShareDispatchActivity` (`SEND` / `SEND_MULTIPLE`), isolated `taskAffinity` on `IncomingFileActivity`, `FileProvider` (`com.likhon.brokenphone.fileprovider`), Quick Settings tiles, `BootReceiver` |
| **Protocol** | `protocol/Packet.kt` | `ProtocolConstants` (ports, `TYPE_* 1..19`, flags, actions), `BinaryChunkCodec`, `BmicPacket` |
| **Storage** | `data/PrefsManager.kt` | `SharedPreferences("brokenphone_prefs")`, device UUID, synced toggles/revisions, endpoints, pinned folders, `applyPairingJson()`, JSON builders |
| **Core Service** | `service/BrokenPhoneService.kt` | Foreground service (`connectedDevice\|microphone`) owning `TransportManager`, `MicCaptureEngine`, `MicYieldCoordinator`, `ClipboardSyncManager`, `FileTransferManager`, `LiveOverlayPill`, `PhoneUiState` StateFlow, two-way reconciliation |
| **Transport** | `transport/TransportManager.kt` | 4-tier priority link manager (`USB > LAN > Tailscale > BT`), dual-plane companion Data (`:48821`) & File (`:48823`) TCP sockets, LAN UDP broadcast & `/24` discovery, Tailscale 3-try WireGuard warmup, TCP+UDP Wake-on-Packet listener (`:48822`), BT RFCOMM secure/insecure fallback & paired PC lookup |
| **BLE** | `ble/BleBeaconScanner.kt`, `BleScanReceiver.kt` | Low-power background `PendingIntent` BLE scanner waking `BrokenPhoneService` on `"BPHN"` advertisements |
| **Audio** | `audio/MicCaptureEngine.kt` | 48 kHz mono `AudioRecord` + Concentus Opus (`libs/concentus-1.0.2.jar`) / PCM16 encoder, optional Android Hardware `NoiseSuppressor`, real-time RMS meter |
| **Audio Yield** | `audio/MicYieldCoordinator.kt` | Local loopback TCP IPC server (`127.0.0.1:48899`) receiving `YIELD:<pkg>`, `RESUME:<pkg>`, `HOOK_ALIVE` from `BrokenPhoneHook` + non-root `AudioRecordingCallback` / `TelephonyCallback` / `OnModeChangedListener` fallback |
| **Clipboard** | `clipboard/ClipboardSyncManager.kt` | `ClipboardManager.OnPrimaryClipChangedListener`, image URI streaming + BT JPEG compression, sensitive clip check (`EXTRA_IS_SENSITIVE`), rolling 8-file `clip_cache` via `FileProvider`, SHA-256 echo guard, debounced toasts |
| **Files** | `files/FileTransferManager.kt` | Phone → PC streaming (`64 KB` TCP / `16 KB` BT) with SHA-256; PC → Phone hidden `cacheDir/staged_incoming` + `inbox.json` manifest; direct `/sdcard/` save (when `MANAGE_EXTERNAL_STORAGE` granted) + MediaStore fallback + SAF tree URI save + `FileProvider` Share/Open + root `pm install -r` APK auto-delete + `IncomingFileOverlay` trigger + rich notification actions |
| **Overlays** | `service/IncomingFileOverlay.kt` | True `WindowManager.TYPE_APPLICATION_OVERLAY` Liquid Glass bottom sheet rendering over **any** foreground app on Android 10–16, multi-file queue, async thumbnail decode, Back/scrim dismiss, inset-aware bottom padding, Android 14+ BAL-aware `launchActivityFromService()` |
| **Overlays** | `service/LiveOverlayPill.kt` | Compact draggable `TYPE_APPLICATION_OVERLAY` live mic status pill shown only while PC is capturing audio (tap to mute/unmute) |
| **Root & LSPosed** | `root/RootHelper.kt`, `xposed/BrokenPhoneHook.kt` | KernelSU Next `su -c` 1-tap optimizer (Doze whitelist, AppOps, OxygenOS `/data/oplus/os/battery/*` & cgroup unfreeze, `pm grant`, `pm install -r`); embedded LSPosed `system_server` hook (scope: `android`) |
| **UI** | `ui/BrokenPhoneTheme.kt`, `ui/LiquidPrimitives.kt`, `ui/MainActivity.kt` | Apple-HIG semantic two-layer design system (5 themes, 4 fonts, 7 WCAG accents), spring-animated 5-tab navigation (`Core`, `Mic`, `Clip`, `Files`, `Settings`), floating Liquid Glass 5-tab dock, 32-bar visualizer, live Permissions & 2×2 Root/Doze/LSPosed/Storage diagnostics |
| **UI Sheets** | `ui/ShareDispatchActivity.kt`, `ui/IncomingFileActivity.kt`, `ui/QrScannerActivity.kt` | Android 12+ `FLAG_BLUR_BEHIND` Variant B `1 + 2×2` Frosted Pastel Bento Share Sheet; standalone-affinity `IncomingFileActivity` (SAF folder picker + fallback sheet); offline CameraX `1.4.2` + ZXing `3.5.3` QR pairing scanner |
| **System Helpers** | `service/BrokenPhoneTileService.kt`, `RemoteModeTileService.kt`, `IncomingFileActionReceiver.kt`, `BootReceiver.kt`, `util/ToastHelper.kt` | Quick Settings tiles (Master ON/OFF & synced Tailscale Remote Link), notification action broadcast receiver, boot auto-start, debounced UI completion toasts |

---

## 3. Wire Protocol (`BPHN v1`) & Port Map

### 16-Byte Little-Endian Frame Header
`[0..1] Magic "BP" (0x42 0x50)` · `[2] Version (1)` · `[3] Type (uint8)` · `[4..5] Flags (uint16)` · `[6..7] Seq (uint16)` · `[8..11] TimestampMs (uint32)` · `[12..15] PayloadLen (uint32, max 4 MB)`

### Ports & Identifiers
| Port / ID | Protocol | Purpose |
| :--- | :--- | :--- |
| **`48819`** | UDP | LAN auto-discovery broadcast (`BPHN_DISCOVER_V1`) + JSON response (`pcName`, `lanIp`, `tailscaleIp`, `udpPort`, `tcpPort`, `filePort`, `btMac`) |
| **`48820`** | UDP | Low-latency real-time audio media (LAN Wi-Fi & Tailscale Opus/PCM16) + lightweight heartbeats |
| **`48821`** | TCP | Reliable Control & Clipboard plane (USB `adb reverse tcp:48821 tcp:48821` primary + LAN/Tailscale companion Data lane) |
| **`48822`** | TCP + UDP | Hardware WoWLAN Wake-on-Packet (`BPHN_WAKE`) — PC pokes sleeping phone before capture or transfer |
| **`48823`** | TCP | Dedicated Parallel Bulk File Transfer lane (USB `adb reverse tcp:48823 tcp:48823` + LAN/Tailscale) — keeps large files from blocking audio or clipboard |
| **`48899`** | TCP Loopback | Local-only `127.0.0.1:48899` IPC from `BrokenPhoneHook` (`system_server`) → `MicYieldCoordinator` |
| **RFCOMM UUID** | Bluetooth | `7b425048-4e00-4e45-5400-42524f4b454e` (multiplexes all planes over single stream when offline) |
| **BLE Beacon** | BLE Adv | Company ID `0xFFFF`, Magic `"BPHN"` + 4B IPv4 + 2B UDP port + flags |
| **Windows Pipe** | Named Pipe | `\\.\pipe\BrokenPhone_SendIpc_Pipe_v1` (Win11 ShellExt / CLI `--send` → running app, `240 ms` batch window) |

### Packet Types (`1–19`)
| ID | Constant | Plane | Direction | Key Fields / Behavior |
| :-: | :--- | :--- | :--- | :--- |
| `1` | `HELLO` | Any | Phone → PC | `deviceId`, `deviceName`, `transport`, `channel` (`PRIMARY\|DATA\|FILE`), `codec`, embedded `features`, `appearance`, `settings` |
| `2` | `HELLO_ACK` | Any | PC → Phone | `accepted`, `role` (`ACTIVE\|STANDBY`), `captureActive`, `pcName`, `lanIp`, `tailscaleIp`, ports, `btMac`, reconciled `features`, `appearance`, `settings` |
| `3` | `AUDIO_OPUS` | Media | Phone → PC | Raw 48 kHz mono 20 ms (960-sample) Opus frame |
| `4` | `AUDIO_PCM` | Media | Phone → PC | Raw 48 kHz mono 20 ms signed 16-bit LE PCM frame |
| `5` | `CMD_CAPTURE` | Control | PC → Phone | `capture` (bool), `role`, `reason` |
| `6` | `STATUS` | Control | Phone → PC | `state` (`IDLE\|STREAMING\|MUTED\|YIELDED\|ERROR`), `yieldedBy`, `batteryPct`, `encodeUs`, `detail` |
| `7` | `PING` | Any | Either | 8B sender high-res timestamp; PC sets `FLAG_ROLE_ACTIVE (0x20)` & `FLAG_PC_WANT_CAPTURE (0x10)` for 1 s self-healing |
| `8` | `PONG` | Any | Either | Echoes 8B timestamp for EMA-smoothed RTT (`0.7 * prev + 0.3 * cur`) |
| `9` | `GOODBYE` | Any | Either | `reason` (`USER_OFF`, `TAILSCALE_DISABLED`, `REHELLO_REQUIRED`, `SERVICE_DESTROY`, etc.) |
| `10` | `FEATURE_SYNC` | Reliable | Either | `micEnabled`, `clipboardEnabled`, `filesEnabled`, `revision`, `sender` |
| `11` | `APPEARANCE_SYNC` | Reliable | Either | `themeId`, `fontId`, `accentHex`, `revision`, `sender` |
| `12` | `CLIP_TEXT` | Reliable | Either | `clipId`, `sha256`, `originDeviceId`, `text` (max 512 KB), `isSensitive`, `timestampUtcMs` |
| `13` | `CLIP_IMAGE_META` | Reliable | Either | `clipId`, `sha256`, `originDeviceId`, `mimeType`, `byteLength`, `totalChunks`, `isSensitive` |
| `14` | `CLIP_IMAGE_CHUNK` | Reliable | Either | Binary: `[4B idLen][clipId UTF-8][4B chunkIdx][raw bytes]` |
| `15` | `FILE_OFFER` | File Lane | Either | `transferId`, `batchId`, `batchIndex`, `batchTotal`, `fileName`, `mimeType`, `fileSize`, `sha256`, `action`, `persistence`, `originDeviceId` |
| `16` | `FILE_CHUNK` | File Lane | Either | Binary: `[4B idLen][transferId UTF-8][8B offset][raw bytes]` |
| `17` | `FILE_COMPLETE` | File Lane | Either | `transferId`, `batchId`, `sha256`, `ok`, `error` |
| `18` | `FILE_ACK` | File Lane | Either | `transferId`, `status` (`ACCEPTED\|DELIVERED\|SAVED\|CANCELLED\|ERROR`), `detail` |
| `19` | `SETTINGS_SYNC` | Reliable | Either | 14 synced fields (`tailscaleEnabled`, `clipSyncImages`, `clipIgnoreSensitive`, `clipCompressOnBluetooth`, `clipMaxImageMb`, `micCaptureMode`, `micCodec`, `micInputGain`, `micHighPass`, `micNoiseGate`, `micNoiseSuppression`, `defaultPhoneToPcMode`, `stagingAutoCleanHours`, `autoCopyTempDropsToClipboard`) + `revision`, `sender` |

---

## 4. Detailed Feature-by-Feature Mechanisms

### 4.1 Core Connectivity Engine & Multi-Phone Arbitration
- **4-Tier Auto-Switch (`TransportManager.kt` & `TransportOrchestrator.cs`):**
  - Priority order: `USB (4) > LAN (3) > Tailscale (2) > Bluetooth (1)`.
  - Windows runs an ADB polling watcher (`EnableUsbAdbBridge`) that automatically executes `adb reverse tcp:48821 tcp:48821` and `adb reverse tcp:48823 tcp:48823` whenever an Android device connects via USB.
  - On LAN Wi-Fi, Android connects Primary UDP (`48820`) AND automatically brings up companion Reliable Data TCP (`48821`, `channel="DATA"`) and Bulk File TCP (`48823`, `channel="FILE"`). On USB or Bluetooth, control/clipboard/file traffic seamlessly multiplexes if dedicated TCP lanes aren't separate.
  - **Tailscale Enforcement:** Toggling `TailscaleEnabled = false` on either side syncs via `PacketType 19`, disconnects any active `TransportKind.Tailscale` peer with `GOODBYE("TAILSCALE_DISABLED")`, and prevents `TransportManager` from probing Tailscale IPs until re-enabled.
  - **Bluetooth Pairing Resolution:** `TransportManager.getPairedPcBluetoothLabel()` resolves paired PCs by exact saved MAC → saved PC name → `BluetoothClass.Device.Major.COMPUTER`, and connects via secure RFCOMM with insecure socket fallback.
- **Zero-Touch Discovery & Screen-Off Wake:**
  - Android broadcasts `BPHN_DISCOVER_V1` on UDP `48819` + probes cached LAN IP + `/24` sweep + responds to BLE `"BPHN"` beacons.
  - Windows listens/pokes `LastKnownPhoneIps` on TCP+UDP `48822` (`BPHN_WAKE`) whenever on-demand mic capture starts or a user initiates a file transfer while the phone is sleeping.
- **Self-Healing Heartbeat & Zombie Prevention:**
  - Every `PING` from PC carries `FLAG_ROLE_ACTIVE` + `FLAG_PC_WANT_CAPTURE`, so Android immediately reconciles capture state even if a `CMD_CAPTURE` packet was lost in transit.
  - Android link liveness timeout is `26 s` (`lastRxMs`). Windows drops stale peers and responds with `REHELLO_REQUIRED` on any orphaned `PING`/`STATUS`/`AUDIO` packet.
- **Multi-Phone Arbitration:**
  - First connected phone becomes `Active`, unless a configured `PrimaryPhoneDeviceId` connects (without overriding an explicit manual `Use Now` user selection during that session).

### 4.2 Two-Way Synced State & Persistence
- **Three Independent Synced State Channels:**
  1. `FEATURE_SYNC (10)`: `micEnabled`, `clipboardEnabled`, `filesEnabled`
  2. `APPEARANCE_SYNC (11)`: `themeId`, `fontId`, `accentHex`
  3. `SETTINGS_SYNC (19)`: All 14 cross-device settings (Tailscale, Clipboard, Mic Mode/Codec/DSP, Shared File defaults)
- **Conflict Resolution:** Embedded in `HELLO` and `HELLO_ACK` on every handshake AND pushed live over the reliable Data lane on every UI change. Strictly adopts incoming state when `incoming.Revision > localRevision`; if `localRevision > incoming.Revision`, immediately replies with local state so the older peer converges.
- **Windows Config & Portable Mode (`AppConfig.cs`):**
  - If `portable.mode` exists next to `BrokenPhone.exe`, `ConfigPath = ./Data/config.json` and `StagingRootPath = ./Data/Staging`, and auto-start / Explorer registry mutations default OFF.
  - Otherwise, `ConfigPath = %APPDATA%\BrokenPhone\config.json` and `StagingRootPath = %LOCALAPPDATA%\BrokenPhone\Staging`.
  - Every save sanitizes `NaN`/`Infinity` floats/doubles, clamps valid ranges, serializes with `AllowNamedFloatingPointLiterals`, and swaps atomically via `.tmp`.

### 4.3 Wireless Microphone & Root/LSPosed System Hooks
- **Windows On-Demand Detection (`WasapiMicMonitor.cs`):**
  - Watches `IAudioSessionManager2` sessions on the virtual capture endpoint (VB-CABLE Output / `"Broken Mic"`), ignoring BrokenPhone's own PID.
  - Supplements WASAPI with Windows Microphone Privacy ConsentStore registry fallback (`LastUsedTimeStop == 0`) to catch UWP/browser/sandboxed capture apps.
  - Applies a `1500 ms` (`OnDemandGraceMs`) hold-off before sending `CMD_CAPTURE(false)` to prevent flutter during brief app handoffs.
- **Audio Decode & DSP Chain (`AudioPipeline.cs`, `DspProcessor.cs`, `WasapiAudioOutput.cs`):**
  - 48 kHz mono 20 ms (`960` samples) frames via Concentus Opus (with FEC + PLC concealment) or raw PCM16.
  - All DSP filters default **OFF** for bit-transparent raw voice. Optional stages in order: 80 Hz 2nd-order Butterworth IIR HPF → optional drop-in native `rnnoise.dll` (480-sample frames) → smooth `-48 dB` envelope Noise Gate → `0.2x–4.0x` Gain + soft-knee limiter.
- **Embedded LSPosed Hook (`BrokenPhoneHook.kt`, scope: `android` / `system_server`):**
  1. **Pre-Emptive Mic Yield (`com.android.server.appop.AppOpsService`):** Hooks `startOperationImpl`, `startProxyOperationImpl`, `finishOperationImpl`, `finishProxyOperationImpl` for `OP_RECORD_AUDIO (27)` and `OP_PHONE_CALL_MICROPHONE (100)`. Synchronously sends `YIELD:<pkg>` over `127.0.0.1:48899` (`35 ms` timeout) so BrokenPhone closes `AudioRecord` *before* WhatsApp/Messenger/Dialer opens the audio HAL; asynchronously sends `RESUME:<pkg>` on finish and `HOOK_ALIVE` when BrokenPhone itself touches mic or clipboard.
  2. **Android 14–16 Screen-Off Mic FGS Exemption (`com.android.server.am.ActiveServices`):** Hooks `canAllowWhileInUsePermissionInFgsLocked`, `canStartForegroundServiceLocked`, `shouldAllowFgsWhileInUsePermissionLocked`, `shouldAllowFgsStartForeground*Locked`, and `isBgFgsRestrictionEnabled` strictly for `com.likhon.brokenphone`.
  3. **OxygenOS / ColorOS + AOSP Anti-Freeze (`HansCGroup`, `OplusHansImportance`, `OplusHansManager`, `OplusHansProcessFreeze`, `OplusHansFreezeManagerService`, `HansAppStateMachine`, `OplusHansRestriction`, `OplusProxyWakeLock`, `OplusPartialWakeLockCheck`, `CachedAppOptimizer`):** Prevents cgroup-v2 process freezing and WakeLock proxying/stripping during screen-off Deep Doze.
  4. **Android 10–16 Background Clipboard Exemption (`com.android.server.clipboard.ClipboardService`):** Hooks `clipboardAccessAllowed` to return `true` for `com.likhon.brokenphone` (emitting throttled `HOOK_ALIVE` every 25 s) and hooks `showAccessNotificationLocked` / `notifyClipboardAccessLocked` to suppress repetitive Android 13–16 paste-access toast spam strictly for BrokenPhone.
- **1-Tap KernelSU Next Optimizer (`RootHelper.kt`):**
  - Runs `dumpsys deviceidle whitelist`, `cmd appops set` (`RUN_IN_BACKGROUND`, `RUN_ANY_IN_BACKGROUND`, `SYSTEM_ALERT_WINDOW`, `START_FOREGROUND`, `RECORD_AUDIO`, `WAKE_LOCK`, `READ_CLIPBOARD`, `WRITE_CLIPBOARD`, `MANAGE_EXTERNAL_STORAGE`, `REQUEST_INSTALL_PACKAGES`), `am set-standby-bucket active`, OxygenOS `/data/oplus/os/battery/*.xml` whitelist + cgroup unfreeze, and `pm grant` for runtime permissions.

### 4.4 Two-Way Clipboard Sync
- **Windows Side (`WindowsClipboardBridge.cs`, `ClipboardSyncEngine.cs`):**
  - Hidden message-only window calls Win32 `AddClipboardFormatListener`.
  - Reads PNG format (`"PNG"` stream for alpha preservation) before BMP/DIB fallback, checks sensitive markers (`ExcludeClipboardContentFromMonitorProcessing`, `CanIncludeInClipboardHistory`, `Clipboard Viewer Ignore`, password manager formats), enforces `ClipMaxImageMb` (`1–50 MB`), and chunks images (`48 KB` TCP / `16 KB` BT).
- **Android Side (`ClipboardSyncManager.kt`):**
  - Listens via `ClipboardManager.OnPrimaryClipChangedListener`; checks `ClipDescription.EXTRA_IS_SENSITIVE`.
  - Images from PC are written into private `context.cacheDir/clip_cache/` (rolling max 8 files) and placed on Android's clipboard via `FileProvider` URI (`com.likhon.brokenphone.fileprovider`) — zero `Pictures/` or `Downloads/` pollution.
  - Compresses images over Bluetooth when `clipCompressOnBluetooth` is enabled.
  - Echo-loop suppression uses BOTH a `1200 ms` local listener suppression window and dual-window SHA-256 hash tracking (`3.0 s` remote / `1.2 s` local).
  - Emits debounced confirmation toasts via `ToastHelper.showSyncToast()` (`"Clipboard synced to/from PC ✓"`, `"Link synced..."`, `"Image synced..."`).

### 4.5 Bidirectional Hybrid File Transfer
- **Phone → PC Flow:**
  1. Android `ShareDispatchActivity` receives `ACTION_SEND` / `ACTION_SEND_MULTIPLE` (or internal picker URIs), applies Android 12+ `FLAG_BLUR_BEHIND` (`blurBehindRadius = 40`), previews filename/size/thumbnail, and displays the Variant B `1 + 2×2` Frosted Pastel Bento sheet (or executes instantly if `defaultPhoneToPcMode != "ASK"`).
  2. `FileTransferManager.sendUrisToPc()` copies URI to temp stream, computes SHA-256, sends `FILE_OFFER` (carrying `action` + `persistence`), streams `64 KB` (`16 KB` on BT) `FILE_CHUNK` packets over TCP `:48823`, sends `FILE_COMPLETE`, and shows a completion toast.
  3. Windows `FileTransferEngine` writes into `%LOCALAPPDATA%\BrokenPhone\Staging\<batchId>\` (or straight to `DefaultPcSaveFolder` for `SAVE_DEFAULT`), verifies SHA-256, replies `FILE_ACK(DELIVERED|SAVED)`, groups multi-file batches, and invokes `App.HandleIncomingPhoneBatch()`.
  4. `FloatingDropCardWindow` pops up with `WS_EX_NOACTIVATE` + Win32 `EnsureTopmostNoActivate()` (`SW_SHOWNOACTIVATE` + `SetWindowPos(HWND_TOPMOST, SWP_NOACTIVATE | SWP_SHOWWINDOW | SWP_FRAMECHANGED)`), shows non-locking `MemoryStream` thumbnail, enables `DragDrop.DoDragDrop(CF_HDROP)` on drag, and arms `SmartPasteHelper` (`Ctrl+Alt+V`).
  5. `SmartPasteHelper` backs up current clipboard (`Text` / `Image` / `FileDropList`), pauses `WindowsClipboardBridge` sync, checks foreground HWND class (`#32770` = Windows File Open dialog → pastes quoted path(s) + `Enter`; otherwise sets `CF_HDROP` + sends `Ctrl+V`), waits `420 ms`, restores original clipboard, and re-enables bridge after `250 ms`.
- **PC → Phone Flow:**
  1. Triggered via:
     - **Win11 Top-Level Right-Click:** `BrokenPhone.ShellExt.dll` (`IExplorerCommand` via Sparse MSIX `<com:SurrogateServer>`) collects selected shell items and writes UTF-8 paths to `\\.\pipe\BrokenPhone_SendIpc_Pipe_v1` (or launches `BrokenPhone.exe --send ...` if not running).
     - **`SendTo` / Classic Menu / CLI:** `App.ParseSendArgs()` accepts both `--send <paths>` and bare file/folder arguments, forwarding to the running instance via `ShellIntegrationService.TryForwardToRunningInstance()`. `ShellIntegrationService` batches rapid multi-file invocations over a `240 ms` debounce window.
     - **Hotkeys:** `Ctrl+Alt+S` queries `ExplorerSelectionHelper.GetSelectedExplorerPaths()` (supports both File Explorer windows AND Desktop `Progman`/`WorkerW` via `IShellWindows.FindWindowSW(SWC_DESKTOP=8)`); `Ctrl+Alt+Shift+S` extracts copied files or renders a copied screenshot bitmap to PNG via `WindowsClipboardBridge.ExtractSendableFilesFromClipboard()`.
     - **Quick-Drop Edge Dock (`EdgeDropPortalWindow`)** & **Window Drag-and-Drop (`MainWindow`)**.
  2. `FileTransferEngine.SendFilesToPhoneAsync()` expands folders to files, computes SHA-256, and streams over TCP `:48823` with `action = "PHONE_ASK"`.
  3. Android `FileTransferManager` writes to `cacheDir/staged_incoming/<transferId>/<safeName>`, verifies SHA-256, persists `inbox.json`, replies `FILE_ACK(DELIVERED)`, fires completion toast, posts high-priority notification (`Save Default`, `Choose Folder`, `Share`, `Discard`), and if screen is unlocked + `autoShowIncomingSaveSheet`:
     - If `Settings.canDrawOverlays(context)` is true → shows **`IncomingFileOverlay`** directly via `WindowManager.TYPE_APPLICATION_OVERLAY` (renders over ANY foreground app with zero app-switching, queues multi-file batches with `+N MORE`, supports Back/scrim dismiss, inset-aware margins).
     - Tapping **Choose Folder…** launches isolated-affinity `IncomingFileActivity` (`EXTRA_AUTO_PICK_FOLDER=true`) using Android 14+ BAL-aware `PendingIntent` (`MODE_BACKGROUND_ACTIVITY_START_ALLOWED`) to open Android SAF `OpenDocumentTree`.
     - Saving uses direct `/sdcard/<rel>/` copy + `MediaScannerConnection` when `MANAGE_EXTERNAL_STORAGE` is granted, or `MediaStore.RELATIVE_PATH` fallback on non-root Android 10–16.
     - `.apk` files expose a 1-tap **Install APK & Auto-Delete Installer** button (runs silent `su -c pm install -r` when rooted, falling back to Android installer, then deletes the staged `.apk`).

### 4.6 Apple-HIG Appearance System
- **Two-Layer Material Architecture:**
  - *Content Layer:* Calm, solid, high-contrast semantic surfaces (`WCAG ≥ 4.5:1` verified in both Light & Dark).
  - *Functional Layer:* Translucent frosted Liquid Glass reserved exclusively for floating chrome (Android 5-tab dock, `ShareDispatchActivity` blur sheet, `IncomingFileOverlay`, `LiveOverlayPill`; Windows `FloatingDropCardWindow`, `EdgeDropPortalWindow`, `LiveHudWindow`).
- **Synced Presets (identical IDs on both platforms):**
  - `ThemeId`: `"system"` (Adaptive default), `"daylight_paper"` (Porcelain Light), `"obsidian_lime"` (OLED Dark), `"nordic_slate"` (Nordic Slate), `"graphite_mono"` (Studio Mono).
  - `FontId`: `"clean_sans"` (Inter — default), `"system"` (Segoe UI Variable / SansSerif), `"jakarta"` (Plus Jakarta Sans), `"mono"` (JetBrains Mono).
  - `AccentHex`: `""` (Cobalt default), `"#22A847"` (Emerald), `"#5856D6"` (Indigo), `"#008E9B"` (Teal), `"#F9572A"` (Coral), `"#D97706"` (Amber), `"#636366"` (Graphite).

### 4.7 Packaging, Installers, CI/CD & Test Suite
- **Local Build (`build-all.ps1`):**
  1. Builds `BrokenPhone.ShellExt.dll` + signed `BrokenPhone.ShellExt.msix` + public `.cer` via `windows/BrokenPhone.ShellExt/build-shellext.ps1` (MSVC x64 `/MT` + `makeappx` + `signtool`).
  2. Builds `windows/BrokenPhone.sln` (`Release`) and executes all **34 xUnit tests** in `BrokenPhone.Tests`.
  3. Packages **3 Windows deliverables** into `release/`:
     - `BrokenPhone-Windows-x64-Setup.exe` (Inno Setup 6 `BrokenPhone.iss`, LZMA2/max, All-Users/Per-User, `SendTo`, HKCU shell keys, quiet Sparse MSIX registration & clean uninstall)
     - `BrokenPhone-Windows-x64.msi` (WiX v5 `BrokenPhone.wxs`, per-machine `Program Files`, Repair/Modify/Remove)
     - `BrokenPhone-Windows-x64-Portable.zip` (single-file self-contained with `portable.mode` + `ExcludeShellExt=true`)
  4. Builds Android APK via Gradle 8.13 (`assembleRelease`) and copies `release/BrokenPhone-Android-v<versionName>.apk`.
- **GitHub Actions (`.github/workflows/build-and-release.yml`):** Automated multi-job pipeline (`build-windows` on `windows-latest`, `build-android` on `ubuntu-latest`, `publish-release` generating `SHA256SUMS.txt` and updating GitHub Releases on `main` pushes, `v*` tags, and `workflow_dispatch`).
- **Automated Test Coverage (`34 / 34` passing):**
  - `ProtocolTests` (4): Frame round-trip, fragmented TCP stream read, corrupt/oversized rejection, BLE beacon encoding.
  - `AudioPipelineTests` (3): Opus out-of-order reorder + FEC/PLC drop recovery, jitter buffer backlog cap, muted/yielded silence.
  - `DspProcessorTests` (5): Bit-transparent raw default, 80 Hz HPF attenuation, smooth noise gate, soft-knee limiter, gain scaling.
  - `OrchestratorTests` (7): Multi-phone arbitration & manual switch non-hijack, real WASAPI session detection, self-healing heartbeat & LAN→Tailscale switch, expired peer `REHELLO_REQUIRED` (no zombie `PONG`), WoWLAN TCP wake poke, `AppConfig` start-with-Windows default.
  - `EcosystemTests` (7): `BinaryChunkCodec` round-trip/malformed checks, two-way `FeatureSync` + `AppearanceSync`, two-way `ClipboardSyncEngine` text + chunked image + echo guard, parallel TCP `:48823` bidirectional `FileTransferEngine`, `AppConfig` NaN round-trip persistence, two-way `SettingsSync` LWW reconciliation, non-locking thumbnail reads.
  - `HardwareIntegrationTests` (5) + `LiveDeviceTests` (1) + `LiveFullScenarioTests` (2): Real Windows BLE, RFCOMM, UDP discovery, WASAPI playback, VB-CABLE health, and optional live hardware benchmarks.

---

## 5. AI Modification Cookbooks ("How to Safely Change X")

### A. Adding a New Two-Way Synced Setting
1. **Windows Config:** Add property + load/save clamp in `windows/BrokenPhone.Core/Config/AppConfig.cs`.
2. **Windows DTO:** Add `[JsonPropertyName("...")]` property to `SettingsSyncPayload` in `windows/BrokenPhone.Core/Protocol/Models.cs`.
3. **Windows Sync:** Wire optional parameter into `TransportOrchestrator.UpdateSyncedSettings()`, `GetCurrentSettings()`, and `ReconcileRemoteSettings()` (`windows/BrokenPhone.Core/Transports/TransportOrchestrator.cs`).
4. **Android Prefs:** Add preference property + include it in `buildSettingsJson()` in `android/app/src/main/java/com/likhon/brokenphone/data/PrefsManager.kt`.
5. **Android Service:** Add field to `PhoneUiState`, parameter to `updateSyncedSettings()`, update `syncUiStateFromSettingsPrefs()` and `reconcileSettingsFromJson()` in `android/app/src/main/java/com/likhon/brokenphone/service/BrokenPhoneService.kt`.
6. **UI & Tests:** Bind controls in `MainWindow.xaml/.cs` (calling `UpdateSyncedSettings(...)` & `LoadConfigToUi()`) and `MainActivity.kt`, then add a round-trip assertion in `EcosystemTests.cs` (`SettingsSync_TwoWayClipboardMicAndTailscaleSettings_LatestRevisionWins`).

### B. Adding a New Wire Protocol Packet Type
1. Assign next unused byte (`>= 20`) in BOTH `windows/BrokenPhone.Core/Protocol/Models.cs` (`PacketType`) AND `android/app/src/main/java/com/likhon/brokenphone/protocol/Packet.kt` (`ProtocolConstants.TYPE_*`).
2. Document it in `protocol/PROTOCOL.md` and `FEATURES_LIST.md`.
3. Route incoming packets in `TransportOrchestrator.HandleIncomingPacket()` (Windows) and `BrokenPhoneService.handlePacketFromPc()` (Android).
4. Decide plane carefully: real-time audio → UDP `:48820`; small reliable state/clipboard → Data TCP `:48821` (`SendReliableToPeerAsync` / `sendReliablePacket`); bulk >256 KB data → File TCP `:48823` (`SendFilePacketAsync` / `sendFilePacket`).

### C. Adding or Editing a Theme / Font / Accent Preset
1. Keep identical string IDs across `windows/BrokenPhone.App/Services/ThemeManager.cs` and `android/app/src/main/java/com/likhon/brokenphone/ui/BrokenPhoneTheme.kt`.
2. Verify WCAG `≥ 4.5:1` contrast for all text/background pairs in both Light and Dark variants.
3. Update `IncomingFileOverlay.kt` font/theme resolution if adding a new `fontId`.

### D. Modifying PC → Phone Overlay or File Actions
- When changing Android incoming file actions, update **all three** entry points consistently so behavior never diverges:
  1. `android/app/src/main/java/com/likhon/brokenphone/service/IncomingFileOverlay.kt` (primary system-wide overlay over other apps)
  2. `android/app/src/main/java/com/likhon/brokenphone/ui/IncomingFileActivity.kt` (fallback activity & SAF direct picker)
  3. `android/app/src/main/java/com/likhon/brokenphone/service/IncomingFileActionReceiver.kt` + `FileTransferManager.postIncomingNotification()` (notification quick actions)

### E. Bumping Versions for Release
Update version consistently across:
1. `windows/BrokenPhone.App/BrokenPhone.App.csproj` (`<Version>`, `<AssemblyVersion>`, `<FileVersion>`)
2. `android/app/build.gradle.kts` (`versionCode`, `versionName`)
3. `windows/BrokenPhone.App/MainWindow.xaml` (sidebar version badge if major/minor changes)
4. Run `.\build-all.ps1 -Release -PublishWindows` and verify `34/34` Windows tests + Android `assembleRelease` pass before pushing.

---

## 6. Known Boundaries & Non-Goals (For AI Agents)

- **No Cloud Backend:** Never introduce cloud relays, Firebase, Google Play Services dependencies (note: QR scanner intentionally uses offline CameraX + ZXing `core`, NOT ML Kit!), or telemetry calls.
- **No `BrokenMic` Edits:** `d:\Antigravity\Broken-Apps\BrokenMic` is a separate standalone product — never edit files outside `d:\Antigravity\Broken-Apps\BrokenPhone`.
- **No Unsanctioned Security Bypasses:** Never bypass Windows UAC or OS permissions; use documented APIs (`certutil`/UAC prompt for Win11 Sparse MSIX when Developer Mode is off; explicit user-granted KernelSU/LSPosed on Android).
- **Platform Scope:** Windows 10 (19041+) / Windows 11 x64 and Android 10–16 (API 29–36). No macOS/Linux/iOS targets currently.
- **Transport Security Note:** Raw LAN/USB/BT frames are unencrypted binary `BPHN v1`; remote internet use relies on Tailscale's WireGuard tunnel. Adding optional PSK/AEAD encryption on LAN/BT would be a future `BPHN v2` protocol evolution.
