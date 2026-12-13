# SmartVision Hardware Communication Protocol (Wi-Fi Alignment)

> **Source of Truth**: Aligned to the XIAO ESP32-S3 Sense firmware specification (Section 9) over Wi-Fi HTTP/MJPEG. Physical bench verification against live ESP32-S3 hardware remains pending physical hardware access.

## 1. Wi-Fi Endpoints (Configurable Host, Default `192.168.55.21`)
| Endpoint | Purpose | Format |
|---|---|---|
| `GET http://<host>/` | Firmware dashboard / reachability check | HTTP `200 OK` |
| `GET http://<host>:81/stream` | Continuous OV3660 camera video | Multipart `multipart/x-mixed-replace` JPEG frames |
| `GET http://<host>/sensors` | VL53L5CX + LSM6DSO telemetry | HTTP `200 OK` `application/json` (~10 Hz polled) |

*Note: `/capture` is not assumed on the firmware; single-frame tests capture 1 JPEG frame directly from `:81/stream` when needed.*

## 2. Firmware JSON Telemetry Schema (`GET http://<host>/sensors`)
```json
{
  "distance": [64 integers in millimetres],
  "ax": 0.01,
  "ay": 0.02,
  "az": 1.00,
  "gx": 0.5,
  "gy": -0.2,
  "gz": 12.0
}
```
### Validation & Failure Handling in Android (`WifiSensorProvider`)
- Requires `distance` array length == `64`. Values outside `TofFrame.MIN_VALID_MM..MAX_VALID_MM` (`10..4000 mm`) are marked invalid rather than treated as `0 m`.
- Completely zero-filled `distance` arrays or `(ax, ay, az, gx, gy, gz)` all equal to `0.0` are rejected as `Unavailable / Invalid` rather than healthy sensors.
- Non-finite (`NaN`/`Infinity`) IMU values are dropped safely.
- Identical consecutive JSON payloads repeating `>= 25` samples trigger `ConnectionState.STALE` instead of masquerading as live readings.
- Nearest valid obstacle distance is computed cleanly across valid ToF zones (independent of optional extended fields).
- Physical hardware does **not** report LiPo battery telemetry in this schema, so battery telemetry remains `null` / unavailable in production rather than fabricated.
