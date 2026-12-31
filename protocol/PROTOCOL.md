# BrokenPhone Binary Protocol Specification (`BPHN` v1)

Dual-Plane framed binary protocol shared across **UDP** (low-latency Opus audio on LAN Wi-Fi / Tailscale) and **Reliable Stream Sockets** (USB ADB TCP, Companion LAN/Tailscale TCP, Dedicated Bulk File TCP, and Bluetooth Classic RFCOMM).

## 1. Frame Header (16 bytes, Little-Endian)

| Offset | Size | Field | Description |
| :---: | :---: | :--- | :--- |
| 0 | 2 | `magic` | ASCII `"BP"` (`0x42`, `0x50`) |
| 2 | 1 | `version` | Protocol version (`1`) |
| 3 | 1 | `type` | Message type enum |
| 4 | 2 | `flags` | Bitmask (`uint16`) |
| 6 | 2 | `seq` | Wrapping sequence number (`uint16`) |
| 8 | 4 | `timestampMs` | Sender monotonic millisecond clock (`uint32`) |
| 12 | 4 | `payloadLen` | Payload length in bytes (`uint32`, max `4 MB` on TCP streams) |

### Message Types (`type`)
| Value | Name | Direction | Plane | Payload |
| :---: | :--- | :--- | :--- | :--- |
| `1` | `HELLO` | Phone → PC | Any | JSON (`deviceId`, `deviceName`, `transport`, `channel`: `PRIMARY\|DATA\|FILE`, `codec`, `features`, `appearance`, `settings`) |
| `2` | `HELLO_ACK` | PC → Phone | Any | JSON (`accepted`, `role`, `captureActive`, `pcName`, `lanIp`, `tailscaleIp`, `udpPort`, `tcpPort`, `filePort`, `btMac`, `features`, `appearance`, `settings`) |
| `3` | `AUDIO_OPUS` | Phone → PC | Media | Raw Opus 48 kHz mono 20 ms frame |
| `4` | `AUDIO_PCM` | Phone → PC | Media | Raw PCM16 little-endian mono samples |
| `5` | `CMD_CAPTURE` | PC → Phone | Control | JSON (`capture`, `role`, `reason`) |
| `6` | `STATUS` | Phone → PC | Control | JSON (`state`, `yieldedBy`, `batteryPct`, `encodeUs`, `detail`) |
| `7` | `PING` | Either | Any | 8-byte sender high-res timestamp + self-healing `RoleActive`/`PcWantCapture` flags |
| `8` | `PONG` | Either | Any | Echoes 8-byte `PING` payload for measured RTT |
| `9` | `GOODBYE` | Either | Any | JSON (`reason`) |
| `10` | `FEATURE_SYNC` | Either | Reliable | JSON (`micEnabled`, `clipboardEnabled`, `filesEnabled`, `revision`, `sender`) |
| `11` | `APPEARANCE_SYNC` | Either | Reliable | JSON (`themeId`, `fontId`, `accentHex`, `revision`, `sender`) |
| `12` | `CLIP_TEXT` | Either | Reliable | JSON (`clipId`, `sha256`, `originDeviceId`, `text`, `isSensitive`, `timestampUtcMs`) |
| `13` | `CLIP_IMAGE_META` | Either | Reliable | JSON (`clipId`, `sha256`, `originDeviceId`, `mimeType`, `byteLength`, `totalChunks`, `isSensitive`) |
| `14` | `CLIP_IMAGE_CHUNK` | Either | Reliable | Binary: `[4B clipIdLen][clipId UTF-8][4B chunkIndex][raw bytes]` |
| `15` | `FILE_OFFER` | Either | File Lane | JSON (`transferId`, `batchId`, `batchIndex`, `batchTotal`, `fileName`, `mimeType`, `fileSize`, `sha256`, `action`, `persistence`) |
| `16` | `FILE_CHUNK` | Either | File Lane | Binary: `[4B transferIdLen][transferId UTF-8][8B offset][raw bytes]` |
| `17` | `FILE_COMPLETE` | Either | File Lane | JSON (`transferId`, `batchId`, `sha256`, `ok`, `error`) |
| `18` | `FILE_ACK` | Either | File Lane | JSON (`transferId`, `status`: `ACCEPTED\|DELIVERED\|SAVED\|CANCELLED\|ERROR`, `detail`) |
| `19` | `SETTINGS_SYNC` | Either | Reliable | JSON (`tailscaleEnabled`, `clipSyncImages`, `clipIgnoreSensitive`, `clipCompressOnBluetooth`, `clipMaxImageMb`, `micCaptureMode`, `micCodec`, `micInputGain`, `micHighPass`, `micNoiseGate`, `micNoiseSuppression`, `defaultPhoneToPcMode`, `stagingAutoCleanHours`, `autoCopyTempDropsToClipboard`, `revision`, `sender`) |
| `20` | `PEER_CAPS` | Either | Reliable | JSON per-device directional capabilities (`deviceId`, `deviceName`, `deviceType`, `sendMic`, `recvMic`, `sendClipboard`, `recvClipboard`, `sendFiles`, `recvFiles`, `shareHotspot`, `recvHotspot`, `hotspotActive`, `btMac`, `meshPort`, `revision`) — advertised read-only, never overwrites another device's toggles |
| `21` | `HOTSPOT_STATUS` | Host → Peer | Reliable / Mesh | JSON (`ok`, `active`, `ssid`, `passphrase`, `security`, `band`, `batteryPct`, `networkType`, `hostDeviceId`, `hostDeviceName`, `detail`) |
| `22` | `HOTSPOT_CMD` | Peer → Host | Reliable / Mesh | JSON (`action`: `STATUS\|START\|STOP`, `requesterDeviceId`, `requesterName`, `autoOffMinutes`) |
| `23` | `MESH_DIRECTORY` | Hub → Peer | Reliable | JSON (`hubDeviceId`, `hubDeviceName`, `peers[]`) advertising connected peers and capabilities |

## 2. Default Ports & UUIDs (Isolated from BrokenMic)
- **LAN Discovery UDP Broadcast Port:** `48819` (`BPHN_DISCOVER_V1`)
- **Real-Time Media UDP Port (LAN / Tailscale):** `48820`
- **Reliable Control & Clipboard TCP Port (USB ADB Reverse + LAN/Tailscale Companion):** `48821`
- **Hardware WoWLAN Wake-on-Packet Port (TCP + UDP):** `48822` (`BPHN_WAKE`)
- **Parallel Bulk File Transfer TCP Port (USB ADB Reverse + LAN/Tailscale):** `48823`
- **Android Peer-to-Peer Mesh TCP Port (LAN / Hotspot / Tailscale):** `48824`
- **Android Peer-to-Peer Mesh Discovery UDP Port:** `48825` (`BPHN_MESH_V1`)
- **Bluetooth Classic RFCOMM Service UUID (PC Server):** `7b425048-4e00-4e45-5400-42524f4b454e`
- **Bluetooth Classic RFCOMM Mesh & Instant Hotspot UUID (Android Passive Server):** `7b425048-4e00-4d45-5348-42524f4b454e`
- **BLE Proximity Beacon Magic:** `"BPHN"` (Company ID `0xFFFF`)
- **LSPosed `system_server` Hotspot IPC Loopback (UID-checked):** `127.0.0.1:48898`
- **LSPosed `system_server` Yield IPC Loopback:** `127.0.0.1:48899`
