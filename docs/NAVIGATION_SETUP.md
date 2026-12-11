# GPS Navigation & Google Maps Intent Architecture

## Overview
SmartVision delegates pedestrian turn-by-turn routing and map UI to the installed **Google Maps Android application** via supported zero-cost Android Intents, eliminating paid routing APIs, custom tile servers, and API key management while preserving continuous background walking hazard assistance.

## Architecture
- **GPS Positioning**: `LocationManager` uses **Google Fused Location Provider** (`com.google.android.gms:play-services-location:21.3.0`) with automatic fallback to native `android.location.LocationManager` (`GPS_PROVIDER` / `NETWORK_PROVIDER`).
- **Turn-by-Turn Walking Navigation**: `GoogleMapsNavigationLauncher` constructs and fires standard pedestrian walking intents:
  - `google.navigation:q=<encoded_destination>&mode=w` (`Intent.ACTION_VIEW`, package `com.google.android.apps.maps`)
  - Fallback web directions URI (`https://www.google.com/maps/dir/?api=1&travelmode=walking&destination=...`) if Google Maps app is not installed on the device.
- **Manifest Query Visibility**: `AndroidManifest.xml` declares `<queries>` entries for `com.google.android.apps.maps` and the `google.navigation` scheme (required on Android 11+ / API 30+).
- **Concurrent Hazard Assistance**: `WalkingAssistanceService` and `NavigationForegroundService` continue running local YOLO26n + ToF + IMU hazard monitoring and P0/P1 spoken audio interruption even while Google Maps is foregrounded.

## No Paid API Keys Required
- All `ORS_API_KEY` and `MAPLIBRE_STYLE_URL` build fields and `local.properties` secrets have been removed.
- Google Maps voice announcements and map rendering run inside the official Google Maps app without per-request API billing.

## Offline Behavior & Safety Boundary
- GPS coordinates, local AI object detection, ByteTrack tracking, ToF obstacle proximity, and `"Hey Smart Glasses"` voice commands continue operating offline.
- Launching a new Google Maps destination search requires Google Maps on the smartphone and network connectivity for map/route lookup.
- P0/P1 obstacle alerts always preempt P2 navigation guidance; SmartVision supplements traditional mobility aids (white cane / guide dog) and never asserts a crossing or path is safe.
