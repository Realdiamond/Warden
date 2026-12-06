# Andsv — monitored Android app

This is the app installed **on the monitored phone** (for example, a child's phone). It is open
about what it does: a consent screen at setup and a permanent "Monitoring is on" notice while it
runs.

## What it does today (Stage 1)

- A pairing screen that explains the app, takes the 8-digit pairing code, and requires an explicit
  consent tick before it will pair.
- A foreground service that keeps a permanent notice in the status bar and reports the phone's
  **location** to the API roughly once a minute.
- Restarts monitoring after a reboot (once paired).

Later stages add app usage, messages, calls, limits, live screen and remote control.

## Build it

**Easiest — download the built APK:** every push to the `andsv` branch builds a debug APK in
GitHub Actions (see `.github/workflows/android-child.yml`). Open the workflow run and download the
`andsv-child-debug-apk` artifact.

**In Android Studio:** open the `android/child` folder, let it sync, then Run.

**Command line** (needs the Android SDK and JDK 17+):

```bash
cd android/child
gradle assembleDebug          # or ./gradlew assembleDebug once the wrapper is generated
# output: app/build/outputs/apk/debug/app-debug.apk
```

## Install on a phone

1. On the phone, allow installing from unknown sources (the app is distributed outside the Play
   Store on purpose).
2. Copy `app-debug.apk` to the phone and open it to install.
3. Open **Andsv**, enter the pairing code from the dashboard, tick consent, and pair. The main
   server address is shown read-only: destinations come only from the owner-signed server list
   (bundled v1: Cloudflare main + AWS mirror) and cannot be edited on the phone.
4. Grant location and notification permissions when asked.

## Server pipeline

- Destinations are derived only from the owner-signed server list (`ServerList.kt` pins the
  owner's Ed25519 public key and the bundled v1 list). The app periodically fetches
  `/v1/server-list` from known servers, verifies the signature and version, and auto-enrolls
  new destinations with a code from a paired server. Neither the dashboard nor the phone can
  add, remove, or redirect a server; only a newer owner-signed list can.

## Notes / follow-ups

- Location uses `PRIORITY_BALANCED_POWER_ACCURACY` at ~60s intervals; tune later.
- The device token is stored in SharedPreferences for now; moving it to EncryptedSharedPreferences
  is a planned hardening step.
- Background location is requested as a second step after foreground permission, so location keeps
  reporting when the app is not open.
