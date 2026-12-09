# Accessibility Specification & Guidelines

SmartVision is designed primarily for visually impaired users and treats accessibility as a core engineering requirement.

## Implemented Accessibility Standards
- **TalkBack & Semantics**: Every interactive card, button, toggle, status chip, heatmap zone, and alert banner includes explicit `contentDescription`, `stateDescription`, `heading()`, and `liveRegion` (`LiveRegionMode.Polite` / `Assertive`) Compose semantics.
- **Touch Targets**: All buttons and clickable controls enforce at least `48.dp` minimum height/width (`minHeight = 56.dp`–`72.dp` for primary assistance/navigation/voice actions).
- **Non-Color Indicators**: Every status state (`LIVE`, `SIMULATED`, `STALE`, `DEGRADED`, `DISCONNECTED`, `ERROR`) combines distinct text labels, icons, and colors so critical information never relies on color alone.
- **Typography & Contrast**: High-contrast Material 3 palette (`#102A43` primary, `#F8FAFC` light / `#0F172A` dark surfaces), optional **High Contrast Mode**, **Large Typography Mode**, and full support for Android system font scaling (`sp`).
- **Voice-First Operation**: Starting/stopping walking assistance, requesting destinations, confirming routes, repeating instructions, and checking device status are all operable via Voice Command without visual screen scanning.
- **Reduced Motion**: Respects reduced-motion accessibility preference by minimizing non-essential animations.
