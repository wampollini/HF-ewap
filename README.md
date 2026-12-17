# HF-ewap (electromagnetic wave propagation)

Starter Android app (Kotlin + Jetpack Compose + OpenStreetMap) to visualize 26–28 MHz propagation data on a map.

## Current status

- Android app scaffold ready
- OSM map with sample markers
- Heatmap-style colored propagation zones (FT8 / SSB mode)
- Mock propagation dataset (initial placeholder)
- User-position detection with local conditions summary
- Live data adapter module prepared for `hf.dxview.org` (network + HTML parser with explicit errors)
- UI connected to live adapter with automatic fallback to mock data
- Periodic live refresh every 3 minutes + manual refresh button
- Live adapter now uses `https://hf.dxview.org/map/refresh` with band `28` and user-location bucket (`id`) when GPS is available
- Live adapter merges DXView map zones with PSKReporter 26–28 MHz activity and NOAA SWPC planetary K-index
- PSKReporter filtering constrained to CB-focused 26/27/28 MHz range
- In-app band selector (26/27/28 MHz) with per-band live fetch
- In-app quick guide and glossary for interpreting radio/ionospheric metrics
- Zone cards now include suggested transmission mode (DIGITALE/CW/FONIA/AM when available)
- Landscape orientation enables an expanded near full-screen map view for readability
- Settings modal includes permission controls and manual language selection (IT/EN/ES/system)
- Localization strings in Italian, English, Spanish
- Credits section that mentions public data sources, including `hf.dxview.org`
- Firebase project linked (`hf-ewap-app`) with Android app `com.hfewap.app`
- `google-services.json` must stay local in `app/` (not committed)
- Release signing configured via local `keystore.properties` + upload keystore
- Gradle Wrapper generated (`gradlew`, `gradlew.bat`)

## Next suggested steps

1. Enable Firebase Analytics dashboard checks from first real sessions
2. Optionally add Crashlytics for beta/internal testing diagnostics
3. Tune live parser selectors against latest `hf.dxview.org` page structure
4. Add beginner-friendly “why conditions are good/bad” rules

## Open in Android Studio

1. Open folder `HF-ewap`
2. Let Gradle sync
3. Run app on emulator/device

## CLI build (Windows)

From the project folder:

```powershell
.\gradlew.bat assembleDebug
```

## Generate Play Internal Test AAB

```powershell
.\gradlew.bat bundleRelease
```

Output:

`app\build\outputs\bundle\release\app-release.aab`

## Firebase local setup (required)

1. Login with Firebase CLI:

```powershell
firebase login
```

2. Download config for Android app `com.hfewap.app`:

```powershell
firebase apps:sdkconfig ANDROID <APP_ID> --project hf-ewap-app | Out-File -Encoding utf8 app\google-services.json
```

`app\google-services.json` is intentionally ignored by git.
