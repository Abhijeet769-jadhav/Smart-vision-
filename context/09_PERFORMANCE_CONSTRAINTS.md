# Measure before tuning
Phone target Android 10+, 4 GB or more, 2021+ project preference. Baseline SDK 35. Record exact vivo variant and thermal state. Earlier 320/416/640 CPU emulator observations were 92/92/197 ms. Baseline scheduling intervals 280/170/120 ms differ from inference durations. Measure actual delivered FPS and unique depth samples per second.

## Isolate the reported 2–3 s delay
Repeat the same target change with sensors alone, camera added, inference enabled, then earbuds and Maps. Record HTTP duration, last successful response age, last new sample age, JPEG SOI/EOI, decode end, inference start/end, fusion, decision, TTS enqueue and callback. Use an independent time-aligned recording of visible target onset and earbud sound for actual end-to-end delay. Avoid recording bystanders.

Report sample count, median, p95, maximum and missed events. Separate late responses from absent warnings. Proposed initial p95 ≤1 s and stretch ≤500 ms are experiment goals only. At 1.2 m/s a 2–3 s delay corresponds to 2.4–3.6 m travelled.

Log PSS, thermal state, battery change, drops and queue age throughout. Track first degradation and recovery. Mark absent packet-loss metadata unknown. A zero default is not a measurement.
