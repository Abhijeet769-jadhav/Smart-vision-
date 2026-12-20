# Ownership and data flow
HardwareConnectionManager selects WifiSensorProvider and WifiCameraManager. PhoneCameraProvider is a diagnostic alternative. Test ESP32 frames explicitly. TofProcessor and ImuFilter provide motion and range signals. SensorFusionEngine schedules ObjectDetector and ByteTracker on SmartVision-AI. ObstacleAnalyzer supplies risk decisions to GuidanceEngine, AlertManager, AudioPriorityManager and TTS.

Trace session ID, frame ID, depth ID and hazard ID through every transition. A dropped image should not stop fresh range processing. Check whether the current scheduling actually allows this. Use bounded latest-frame handling and release obsolete buffers. Serialize interpreter release with in-flight work.

Proposed session states are stopped, starting, active, degraded and stopping. One session owner should coordinate UI, voice and notification Stop. Cancel session work, invalidate callbacks, clear its queued speech, close owned resources and remove the notification. Preserve independent diagnostics. Test repeated stops and immediate restart for ghost alerts.
