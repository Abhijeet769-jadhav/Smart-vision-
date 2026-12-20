# Engineering references | 19 December 2026
Use these primary sources and research as design inputs. Recheck versions against the checkout. None validates this assembled prototype.

1. [Meta glasses Q&A](https://about.fb.com/news/2026/07/metas-ai-glasses-your-questions-answered/) — interaction and capture awareness reference.
2. [ST VL53L5CX](https://www.st.com/en/imaging-and-photonics-solutions/vl53l5cx) — check ranging modes, geometry and target quality in linked manuals.
3. [Ultralytics LiteRT export](https://docs.ultralytics.com/integrations/litert) — compare export settings with actual model tensors.
4. [ByteTrack paper](https://arxiv.org/abs/2110.06864) — compare association strategy with local simplified implementation.
5. [OpenCV calibration](https://docs.opencv.org/4.5.2/da/d13/tutorial_aruco_calibration.html) — estimate camera intrinsics before cross-sensor alignment.
6. [Google Maps Android intents](https://developers.google.com/maps/documentation/android-sdk/intents) — walking handoff and fallback.
7. [Android ServiceInfo](https://developer.android.com/reference/kotlin/android/content/pm/ServiceInfo) — check connected-device service requirements for target SDK.
8. [Urban navigation systems review](https://pmc.ncbi.nlm.nih.gov/articles/PMC8125253/) — examine mobility evaluation and operating limitations.

Further reading for implementation reviews: [Espressif camera driver](https://github.com/espressif/esp32-camera), [Android foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types), [Madgwick filter equations](https://ahrs.readthedocs.io/en/latest/filters/madgwick.html). Confirm the fitted IMU and driver before adopting units.
