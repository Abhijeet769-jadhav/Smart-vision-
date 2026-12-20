# Glasses and wire contract
Reported mounted XIAO ESP32-S3 Sense with OV3660, VL53L5CX and six-axis IMU. Latest user report specifies one rechargeable 500 mAh supply, superseding earlier battery plans. Phone described as vivo 40, exact variant, OS, RAM and hotspot host pending.

| Channel | Reported default | Payload |
|---|---|---|
| Sensors | http://192.168.55.21/sensors | distance[64] mm, ax/ay/az, gx/gy/gz |
| Camera | http://192.168.55.21:81/stream | multipart MJPEG |

Confirm actual assigned address each run. Bluetooth serves earbuds only. No BLE sensor fallback.

## Inspected earlier Integration_code(1).ino
Lines 112–121 request VGA with QVGA fallback and JPEG quality setting 12. Lines 156–162 set 64 zones and 5 Hz. Lines 197–232 update depth only on successful data-ready reads and schedule IMU reads every 100 ms or slower. Lines 400–420 serialize cached distances and six rounded axes without sample IDs, timestamps or per-zone quality. The sketch references LSM6DSO while project notes say LSM6DS0. Verify part ID, library, units and axes. No firmware secrets or sketch are included.

Match the flashed build before adopting these assumptions. Proposed backward-compatible metadata includes boot ID, separate acquisition counters and capture times for each sensor, actual zone statuses, sensor readiness and camera frame ID/time. Increment counters at acquisition, never on HTTP requests. Validate coherent snapshots during simultaneous reads. Record lens-to-ToF x/y/z offsets in mm, tilt and orientation.
