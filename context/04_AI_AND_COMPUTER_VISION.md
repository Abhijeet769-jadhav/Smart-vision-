# Vision and tracking
Reported assets are YOLO26n at 320, 416 and 640 with 80 COCO labels. Later agent inspection reports mixed tensors with INT8 weights and FLOAT32 boundaries [1,S,S,3] → [1,300,6]. Filename and tensor counts alone cannot establish every operator's arithmetic. Verify runtime metadata and export provenance before changing preprocessing.

Check RGB normalization, letterbox padding 114, inverse padding/scale, rotation, mirror and box clipping against marked corners. Verify x1,y1,x2,y2,score,class and coordinate units. Distinguish end-to-end outputs from raw fallback NMS.

ByteTracker.kt is a simplified two-stage greedy IoU tracker. Baseline high/low 0.45/0.20, detector floor 0.22, IoU 0.25, retention 10 misses. Test crossings, temporary occlusion and irregular frame spacing. Frame-based prediction may shift IDs. Log ID switches per crossing and recovery delay.

Compare models on the same consented ESP32 scenes. Separate near hazards, side clutter, shadows and partial occlusions. Count misses by scenario, label errors and alert outcomes alongside inference cost. Use CPU baseline before GPU trials. No model swap from emulator timings alone.
