# Tankbook for Android

Tankbook itself (the web app from the repository root, bundled into the APK) plus a link to a Bluetooth OBD adapter in
the car, so drives log themselves. On iPhone keep using the web app; both share data through Tankbook's GitHub sync.

- `obd/`: plain Java with no Android in it. `Elm` (the only commands that may be sent: adapter settings and mode 01 live
  data, which can only read), `CarSession` (what is asked and when), `TripLogger` and `Trip` (when a drive starts and
  ends, distance, estimated fuel). Tests drive a pretend car: `ObdTest`.
- `Links.kt`: Bluetooth LE and classic adapters.
- `ObdService.kt`: the foreground service that waits for the adapter and logs, with the screen off.
- `MainActivity.kt`: the WebView and `window.Android`. The Trips tab reads `Android.car()` and collects finished drives
  with `Android.carDrives()`; they are only let go after `Android.carTaken()`.

## Building

Pull requests, and pushes to `main` that touch the app, build the APK: Actions tab, latest **Tankbook Android APK** run, **Tankbook-apk**.

The signing key is never committed. CI reads it from the repository secrets `KEYSTORE_BASE64` (`base64 -w0 tankbook.jks`)
and `KEYSTORE_PASSWORD`. Without them each build gets a throwaway key and can't be installed over the last one.
