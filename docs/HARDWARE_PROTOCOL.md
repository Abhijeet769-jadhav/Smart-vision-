# SmartVision Hardware Communication Protocol Specification (V1.0 Draft)

> **Status**: Proposed firmware-to-application contract for parallel development between Android and hardware (XIAO ESP32-S3 Sense) teams.  
> **Important**: UUIDs, endpoints, and binary packet layouts below are configurable development specifications and must be aligned with the ESP32 firmware before physical hardware integration.

---

## 1. Hardware Target Inventory
- **MCU**: Seeed Studio XIAO ESP32-S3 Sense (integrated Wi-Fi, BLE 5.0, OV2640/OV3660 camera)
- **Distance Sensor**: ST VL53L5CX 8×8 Multizone Time-of-Flight (ToF)
- **IMU**: ST LSM6DS0 6-Axis Accelerometer + Gyroscope (no magnetometer)
- **Power**: 2× 480mAh 3.7V LiPo + ON/OFF switch + USB Type-C charger (battery telemetry is optional and only reported if hardware/firmware implements sensing; otherwise sentinel `unavailable` must be sent)

---

## 2. BLE GATT Configuration

- **Proposed Advertised BLE Device Name**: `SmartVision` (prefix/exact match configurable in app)
- **Protocol Version**: `1`
- **Target Sensor Notification Rate**: ~10 Hz (100 ms period)
- **Preferred Negotiated ATT MTU**: `247` bytes (app requests `512` via `requestMtu(512)` after connection; falls back to fragmentation if negotiated MTU < packet length)

### Proposed Development UUIDs (Configurable in `BleProtocolConfig.kt`)
| Role | UUID | Properties | Purpose |
|---|---|---|---|
| **SmartVision Primary Service** | `6e400001-b5a3-f393-e0a9-e50e24dcca9e` | Primary Service | SmartVision Telemetry & Control |
| **ToF Distance Characteristic** | `6e400002-b5a3-f393-e0a9-e50e24dcca9e` | `NOTIFY` | VL53L5CX 8×8 distance & validity frames |
| **IMU Characteristic** | `6e400003-b5a3-f393-e0a9-e50e24dcca9e` | `NOTIFY` | LSM6DS0 6-axis accel + gyro packets |
| **Device Status Characteristic** | `6e400004-b5a3-f393-e0a9-e50e24dcca9e` | `READ`, `NOTIFY` | Health, uptime, camera state, optional battery |
| **Diagnostic Log Characteristic** | `6e400005-b5a3-f393-e0a9-e50e24dcca9e` | `NOTIFY` | Wireless Serial Monitor log stream |
| **Command Write Characteristic** | `6e400006-b5a3-f393-e0a9-e50e24dcca9e` | `WRITE`, `WRITE_NO_RESPONSE` | Allowlisted diagnostic commands |
| **Command Response Characteristic** | `6e400007-b5a3-f393-e0a9-e50e24dcca9e` | `NOTIFY`, `INDICATE` | Command ACK / response / error payload |

*(Client Characteristic Configuration Descriptor `00002902-0000-1000-8000-00805f9b34fb` is written for all `NOTIFY` characteristics.)*

---

## 3. Binary Wire Format & Fragmentation

All multi-byte integers and IEEE-754 floats are **Little-Endian**.

### 3.1 Common Transport Header (4 bytes) & Fragmentation Rules
Every BLE notification on ToF, IMU, Status, or Command channels starts with a 4-byte framing header (or is sent unfragmented when payload + header ≤ `MTU - 3`):

| Offset | Size | Type | Field | Description |
|---|---|---|---|---|
| `0` | 1 | `uint8` | `magic_ver` | High nibble `0xA` (magic), Low nibble `0x1` (protocol version = 1) -> `0xA1` |
| `1` | 1 | `uint8` | `packet_type` | `0x01`=ToF, `0x02`=IMU, `0x03`=Status, `0x04`=Log, `0x10`=CmdReq, `0x11`=CmdResp |
| `2` | 1 | `uint8` | `frag_info` | High nibble `frag_index` (0..15), Low nibble `frag_total` (1..16). Single packet = `0x01` (index 0 of 1) |
| `3` | 1 | `uint8` | `frame_id` | Rolling 8-bit frame/reassembly ID (`0..255`) matching across chunks of the same logical packet |

**Reassembly & Timeout Rules:**
- Reassembly buffer is keyed by `(packet_type, frame_id)`.
- Chunks must have `frag_total >= 1` and `frag_index < frag_total`.
- If all chunks `0..(frag_total - 1)` are not received within **250 ms**, the partial frame is discarded and counted as a dropped/incomplete packet.
- Once reassembled, the **CRC-8/MAXIM** (or `XOR` checksum when CRC disabled in dev) at the last byte of the reassembled payload is validated before decoding.

### 3.2 Packet Type `0x01`: VL53L5CX Distance Frame
Payload (after 4-byte transport header, total reassembled payload = **203 bytes**):

| Offset | Size | Type | Units / Range | Field |
|---|---|---|---|---|
| `0` | 4 | `uint32` | count | `sequence` — monotonic ToF frame counter |
| `4` | 4 | `uint32` | ms | `timestamp_ms` — ESP32 monotonic uptime in ms |
| `8` | 1 | `uint8` | `8` or `4` | `grid_dim` — `8` for 8×8 (64 zones) |
| `9` | 1 | `uint8` | enum | `sensor_status` (`0`=OK, `1`=INIT, `2`=ERROR, `3`=STALE) |
| `10` | 128 | `uint16[64]` | mm | `distance_mm[0..63]` — row-major top-left to bottom-right (`0xFFFF` = invalid/no target) |
| `138` | 64 | `uint8[64]` | VL53L5CX status | `validity[0..63]` — `5` or `9` = valid target, `0` = not updated, `255` = invalid |
| `202` | 1 | `uint8` | checksum | `crc8` over bytes `0..201` |

*(At MTU 247, 4 + 203 = 207 bytes fits in **1 BLE notification** at 10 Hz.)*

### 3.3 Packet Type `0x02`: LSM6DS0 6-Axis IMU Frame
Payload (after 4-byte transport header, total = **34 bytes**):

| Offset | Size | Type | Units | Field |
|---|---|---|---|---|
| `0` | 4 | `uint32` | count | `sequence` |
| `4` | 4 | `uint32` | ms | `timestamp_ms` |
| `8` | 1 | `uint8` | enum | `sensor_status` (`0`=OK, `1`=CALIBRATING, `2`=ERROR) |
| `9` | 4 | `float32` | m/s² | `accel_x` |
| `13` | 4 | `float32` | m/s² | `accel_y` |
| `17` | 4 | `float32` | m/s² | `accel_z` |
| `21` | 4 | `float32` | deg/s | `gyro_x` |
| `25` | 4 | `float32` | deg/s | `gyro_y` |
| `29` | 4 | `float32` | deg/s | `gyro_z` |
| `33` | 1 | `uint8` | checksum | `crc8` over bytes `0..32` |

### 3.4 Packet Type `0x03`: Device Status & Telemetry
Payload (after 4-byte transport header, total = **17 bytes**):

| Offset | Size | Type | Field | Description |
|---|---|---|---|---|
| `0` | 4 | `uint32` | `sequence` | Status sequence counter |
| `4` | 4 | `uint32` | `uptime_ms` | ESP32 uptime in ms |
| `8` | 1 | `uint8` | `flags` | Bit 0: `camera_active`, Bit 1: `tof_ready`, Bit 2: `imu_ready`, Bit 3: `wifi_connected`, Bit 4: `charging` |
| `9` | 1 | `uint8` | `battery_percent` | `0..100`, or `0xFF` (`255`) = **Battery telemetry unavailable** |
| `10` | 2 | `uint16` | `battery_mv` | Battery voltage in mV, or `0xFFFF` = **unavailable** |
| `12` | 1 | `uint8` | `error_code` | `0`=NONE, `1`=CAM_INIT_FAIL, `2`=TOF_INIT_FAIL, `3`=IMU_INIT_FAIL, `4`=WIFI_ERR, `5`=OVERHEAT |
| `13` | 3 | `uint8[3]` | `fw_semver` | `[major, minor, patch]` e.g. `[1, 0, 0]` |
| `16` | 1 | `uint8` | `crc8` | `crc8` over bytes `0..15` |

### 3.5 Packet Type `0x04`: Diagnostic Log Frame
Payload: UTF-8 string prefixed by 1-byte severity (`0=DEBUG, 1=INFO, 2=WARN, 3=ERROR, 4=DATA`) + 4-byte `timestamp_ms` + UTF-8 message (truncated to chunk limit, max 220 chars per line).

---

## 4. Diagnostic Command Protocol (Allowlisted)

Commands are written to the Command Write Characteristic (`0x0006`) as compact UTF-8 JSON or `<REQ_ID>:<COMMAND>` line-delimited frames (max 180 bytes). **No arbitrary shell or memory commands are allowed.**

### 4.1 Allowlisted Commands
| Command | Arguments | Description |
|---|---|---|
| `PING` | none | Measure BLE RTT and verify responsive firmware loop |
| `GET_STATUS` | none | Return JSON status (uptime, sensor init flags, stream state) |
| `GET_VERSION` | none | Return firmware version, board model, protocol version, and supported command list |
| `GET_SENSOR_STATUS` | none | Return VL53L5CX and LSM6DS0 initialization/health codes |
| `TEST_CAMERA` | none | Trigger single camera self-check on ESP32 |
| `TEST_TOF` | none | Trigger VL53L5CX single-frame check & valid-zone count |
| `TEST_IMU` | none | Trigger LSM6DS0 WHO_AM_I & sample check |
| `START_SENSOR_STREAM` | none | Enable 10 Hz BLE ToF + IMU notifications |
| `STOP_SENSOR_STREAM` | none | Pause BLE ToF + IMU notifications |
| `START_CAMERA` | none | Start Wi-Fi HTTP MJPEG/JPEG server |
| `STOP_CAMERA` | none | Stop Wi-Fi HTTP camera server |
| `GET_BATTERY` | none | Return voltage/percent if circuit supports it, else `NOT_SUPPORTED` |

### 4.2 Request & Response Format
**Request (UTF-8 JSON over Command Write Characteristic)**:
```json
{"id": 42, "cmd": "PING"}
```
**Response (UTF-8 JSON over Command Response Characteristic, optionally framed with `0x11` header)**:
```json
{"id": 42, "cmd": "PING", "status": "OK", "code": 0, "data": {"uptime_ms": 182450}}
```
**Error Codes**:
- `0`: `OK`
- `1`: `UNSUPPORTED_COMMAND`
- `2`: `INVALID_FORMAT`
- `3`: `BUSY_ASSISTANCE_ACTIVE`
- `4`: `HARDWARE_INIT_FAILED`
- `5`: `NOT_SUPPORTED` (e.g., battery telemetry absent)
- `6`: `TIMEOUT` (Android-side timeout after `3000 ms` without matching `id`)

---

## 5. Wi-Fi Camera Streaming Contract

- **Default Placeholder Stream URL**: `http://192.168.4.1/stream` (MJPEG `multipart/x-mixed-replace; boundary=...`)
- **Single-Frame Snapshot URL**: `http://192.168.4.1/capture` (`image/jpeg`)
- **Initial Targets**: `320×240` (QVGA), JPEG quality ~12–15, `5–10 FPS`
- **Supported Topologies**:
  1. **ESP32 SoftAP (`192.168.4.1`)**: Android connects to ESP32 Wi-Fi AP; app binds camera OkHttp socket factory to the local Wi-Fi `Network` while requesting/preserving cellular/default network for GPS routing if available.
  2. **Smartphone Hotspot**: ESP32 joins phone's hotspot; user enters ESP32's assigned IP in Device Settings.
  3. **Shared Local Wi-Fi**: Both ESP32 and phone join the same router; internet routing works natively alongside LAN camera traffic.

---

## 6. Coordinate & Orientation Conventions (Pending Physical Verification)
- **VL53L5CX**: Row `0` = top, Row `7` = bottom; Col `0..2` = Left, Col `3..4` = Centre, Col `5..7` = Right (configurable flip/rotation in `SensorCalibrationConfig`).
- **LSM6DS0**: Right-handed frame; stationary gravity vector ≈ `9.81 m/s²`. Pitch/Roll estimated via complementary filter (`alpha = 0.98`); **yaw is relative only and drifts without a magnetometer**.
