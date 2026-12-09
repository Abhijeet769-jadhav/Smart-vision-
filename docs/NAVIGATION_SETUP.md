# GPS Navigation & Pedestrian Routing Setup

## Architecture
- **Location**: Native Android `LocationManager` (`GPS_PROVIDER` + `FUSED_PROVIDER` on API 31+)
- **Routing**: OpenRouteService Directions API (`foot-walking` profile)
- **Geocoding**: OpenRouteService Pelias / Geocode Search API (with explicit rate/quota respect; public Nominatim is not abused for bulk queries)
- **Map Visualization**: MapLibre Android SDK (`org.maplibre.gl:android-sdk`)

## Configuration (`local.properties`)
1. Copy `local.properties.example` to `local.properties` (never commit `local.properties`).
2. Obtain a free-tier API key from https://openrouteservice.org/dev/ and set:
   ```properties
   ORS_API_KEY=your_key_here
   ```
3. Optional custom MapLibre style URL (`MAPLIBRE_STYLE_URL=...`).

## Prototype Security & Offline Behavior
- **API Key Limitation**: Keys placed in `local.properties` are compiled into `BuildConfig` for prototype convenience and can be extracted from a distributed APK; production deployments should proxy requests through an authenticated backend.
- **Explicit Demo Provider**: When `ORS_API_KEY` is empty or the network is unavailable, SmartVision switches to `MockNavigationProvider` and prominently labels every screen and route state as **DEMO / SIMULATED ROUTE**. Real GPS navigation is never fabricated.
- **Safety Boundary**: GPS routing and local obstacle avoidance run concurrently, with P0/P1 obstacle alerts interrupting P2 navigation prompts. SmartVision never directs a user across streets or asserts a crossing is safe.
