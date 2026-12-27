# SARFE LIVE ANALYSER

Android app for manual, on-demand cricket-game screen analysis using Gemini Vision and Hindi text-to-speech.

## Current first milestone
- User enters their Gemini API key locally on the phone.
- Android asks for screen-capture consent and overlay permission.
- A foreground service shows an **ANALYZE** floating button.
- Tapping it captures one screen frame, sends it to Gemini 2.5 Flash, and speaks the short Hindi advice.
- The app advises only; it does not control or tap the game.

## Build APK
GitHub Actions runs on every push to `main` and can also be started manually from Actions. Download the `SARFE-LIVE-ANALYSER-debug-apk` artifact from a successful run.

## Important
This is an initial implementation and must be built and tested on the target Android phone. Screen capture requires explicit Android consent. Overlay permission is required. Automatic event detection and continuous monitoring are not included in this first milestone. Keep the repository private if you later add secrets. Never commit a Gemini API key.
