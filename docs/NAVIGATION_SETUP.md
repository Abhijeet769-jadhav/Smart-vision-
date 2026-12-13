# GPS Navigation & Google Maps Intent Architecture

## Overview
SmartVision delegates pedestrian turn-by-turn routing and map UI to the installed **Google Maps Android application** via supported zero-cost Android Intents, eliminating paid routing APIs and third-party tile servers while keeping walking assistance active via `WalkingAssistanceService`.

## Architecture
- **GPS Positioning**: `LocationManager` uses **Google Fused Location Provider** (`com.google.android.gms:play-services-location:21.3.0`) with native `android.location.LocationManager` fallback, queried on demand when Navigation or Hardware Test is opened (no passive background GPS loops at startup).
- **Turn-by-Turn Walking Navigation**: `GoogleMapsNavigationLauncher` fires:
  - `google.navigation:q=<encoded_destination>&mode=w` (`Intent.ACTION_VIEW`, package `com.google.android.apps.maps`)
  - Fallback HTTPS Google Maps walking directions URI if Google Maps is not installed
- **Manifest Visibility**: `AndroidManifest.xml` declares `<queries>` for `com.google.android.apps.maps` and the `google.navigation` URI scheme.

## Safety & Offline Behavior
- Launching destination searches requires internet connectivity and location/navigation support on the phone; clear errors are surfaced when offline or missing destination text.
- P0/P1 obstacle warnings always preempt navigation or status prompts when walking assistance is active.
