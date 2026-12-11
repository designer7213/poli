# MINO POOL LINER 1.0.0 — Live Overlay

## Implemented in this build
- Android MediaProjection consent flow started from the app.
- Foreground service declared as `mediaProjection`, with persistent notification and Stop action.
- ImageReader screen frames sampled at a limited rate and processed locally on device.
- Transparent, full-screen, non-touchable WindowManager overlay (`TYPE_APPLICATION_OVERLAY`).
- Overlay candidate rings from the color-proposal detector.
- If the user manually selected cue ball, object ball and pocket on a screenshot of the same screen geometry, the ideal direct-shot Ghost Ball construction is drawn over the captured screen.
- Settings for opacity and line thickness are passed to the overlay.
- The service releases VirtualDisplay, ImageReader, MediaProjection and overlay window when stopped.

## First-run instructions
1. Install the APK.
2. Enable `Display over other apps` for MINO in Android settings.
3. Return to MINO and select a screenshot captured from the same device orientation/resolution as the live game.
4. Manually select cue-ball center, object-ball center and target pocket, then calculate/confirm the direct path.
5. Press Start live overlay & analysis.
6. In Android's screen-capture dialog, choose the entire screen (not a single app if that option is presented) and approve.
7. Open 8 Ball Pool. MINO draws a transparent overlay above the screen. Stop it from the ongoing notification or return to MINO and press Stop overlay.

## Important limitations — not a finished competitive assistant
- The color detector is a heuristic candidate generator, not a trained 8 Ball Pool model. It may mark UI highlights or miss balls. Candidate circles are visual hints only.
- It does not yet automatically identify cue ball, numbered balls, pockets or table boundaries with production accuracy.
- Direct-shot path is only drawn when points were manually selected before capture. The points must align with the same screen geometry; changes in orientation, aspect ratio, system bars or scaling can offset the guide.
- The ball radius is currently a normalized approximation, not calibrated per table/skin/resolution.
- No bank-shot route solver is wired into the live UI yet; no collision/obstacle avoidance, spin, throw, cloth friction or power model.
- Android vendors may restrict background screen capture/overlay behavior. Test on the target phone and Android version.
- Build and tests must pass in GitHub Actions before installation. This environment did not execute an Android SDK build.

## Privacy and platform behavior
- Screen content is captured only after Android's explicit MediaProjection consent.
- Frames are processed locally and not uploaded by this app.
- The foreground notification remains while capture is active and includes a Stop action.
- The overlay does not inject taps or control the game.
