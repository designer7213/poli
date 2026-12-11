# MINO POOL LINER — Phase 1 (No Licensing)

A Kotlin Android starter for a user-controlled visual aiming companion.

## Phase 2 additions (v0.3.0)
- Persistent guide settings (enabled, opacity, thickness, language) using Android SharedPreferences
- Overlay permission state refreshes when returning from Android Settings
- Pure Kotlin geometry baseline for direct ghost-ball aiming and segment/cushion-line intersection
- Unit tests for geometry calculations and invalid input cases

## Current scope
- Android Kotlin + Jetpack Compose
- Persian / English toggle
- Premium dark gaming UI
- Initial guide settings: enabled toggle, opacity, thickness
- Android overlay-permission settings shortcut
- GitHub Actions Debug APK workflow
- No license, subscription, payment, account, or activation flow in this version

## Important implementation status
This is a UI and build foundation. It does **not yet** implement a foreground overlay service, screen capture, computer-vision ball detection, full obstacle-aware trajectory planning, bank-shot solver, or actual drawing over another app. The geometry package is a tested mathematical baseline only. Granting Android overlay permission does not itself implement those features.

## Build
GitHub Actions runs on pushes to `main` and can also be started manually.

Artifact: `mino-pool-liner-debug-apk`

APK path: `app/build/outputs/apk/debug/app-debug.apk`

## Intended use and compatibility
The app is intended as a user-operated visual guide/training companion. It must not modify game files or memory, inject code, automate shots, manipulate network traffic, or bypass anti-cheat protections. Live overlay use is subject to the target game's terms and platform policies. If not permitted, use screenshot-based training mode.

## v0.4.0 — Screenshot vision prototype

- Added local screenshot picker using Android's system document/photo picker.
- Added a lightweight color-component proposal detector for candidate ball locations.
- Added proportional candidate markers and an analysis summary.
- Kept persistent user settings and the geometry module from v0.3.0.

Important limitations:
- The detector is a heuristic prototype, not a trained model. It can miss white cue balls,
  split highlights into multiple candidates, or detect decorative colors. Candidate centers
  must be reviewed before trajectory calculations.
- Live MediaProjection capture, a foreground capture service, interactive manual correction,
  full table/pocket calibration, and live overlay drawing are not yet implemented.
- Build/test must be verified by the included GitHub Actions workflow.

## v0.5.0 — Manual aim workflow
- Tap to set cue-ball center, object-ball center and target pocket on the selected screenshot.
- Draws the ideal direct-shot ghost-ball construction and reports cut angle/distance.
- Uses aspect-correct coordinates (y scaled by image height / width) so geometry is not distorted by screenshot aspect ratio.
- Color detector candidates are shown as assist markers, not treated as verified ball positions.
- Adds direct-shot and overlap unit tests.

Limitations: ball radius is currently a rough default; no obstruction detection, spin/throw/friction model, bank-shot solver, live capture or actual overlay drawing yet.

## v1.0.0 — Live overlay integration
- Added MediaProjection permission flow and foreground capture service.
- Added transparent WindowManager overlay with candidate markers and optional manually configured direct-shot guide.
- Added persistent foreground notification with Stop action.
- Added MediaProjection/foreground-service manifest declarations and AndroidX Core dependency.
- See `docs/LIVE_OVERLAY_V1_FA.md` for setup, limitations and device testing.

This is an integrated live-overlay prototype, not yet a production-accurate automatic 8 Ball Pool solver. Automatic ball/pocket identity, table calibration, obstacle avoidance, bank shots and calibrated physics remain future work.
