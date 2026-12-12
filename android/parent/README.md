# Andsv — parent Android app

The parent's native Android app. Sign in, pick a server (Cloudflare main or AWS mirror),
see your devices, and read their chats from a copy saved on the phone itself.

## Chats on this phone (0.5.0)

The Chats screen is native, not a web view. Messages loaded from a server are saved in a
SQLite database on the phone (`LocalDb`), keyed by server + device, so the two servers'
copies never mix. That is the point of the app: the web dashboard keeps its copy in the
browser, and a browser can refuse to store a very large copy; the phone app's limit is the
phone's own free storage, not a per-site browser quota.

- **Load all messages** keeps tapping "Load more" by itself until the server has nothing
  more, with progress and a Stop button. Each finished page is saved before the next one
  starts, and the paging cursor is saved with it, so leaving the app or stopping and
  tapping again resumes where it stopped instead of starting over.
- **Sync new** fetches the newest page, so messages that arrived since the last load appear.
- **Search** runs against the whole saved history on the phone, not only what is on
  screen. The search word is kept per app, so switching from WhatsApp to TikTok and back
  brings the WhatsApp word back. Inside a conversation, search ignores the day filter, so
  it finds older matches too.
- **Signing out never deletes the saved copy.** The copy is only read after a fresh
  sign-in, so the password still protects it. The only way to delete it is the explicit
  "Erase saved copy on this phone" button in Chats.

The web dashboard is still available from a device page ("Open web dashboard") for
everything the native screens do not cover yet (Today, calls, location history, rules,
live screen).

## What it does

- Sign in or create an account, on Cloudflare (main) or AWS (mirror). Each server keeps
  its own sign-in, so switching servers does not sign you out of the other one.
- List the devices on your account with pairing / last-seen status.
- Open a device to see its latest location and history, open that point in a maps app,
  and open its chats on this phone.

## Build it

Every push to `andsv` that touches `android/parent/**` builds and unit-tests the app in
GitHub Actions (`android-parent.yml`): `gradle testDebugUnitTest`, then
`gradle assembleDebug`, and the debug APK is uploaded as the `andsv-parent-debug-apk`
artifact. Or open `android/parent` in Android Studio, or:

```bash
cd android/parent
gradle assembleDebug          # output: app/build/outputs/apk/debug/app-debug.apk
```

On first launch, pick a server, then sign in with the same account you use on the web
dashboard.

## Follow-ups

- Embed a map (the dashboard uses Leaflet); today the app opens the system maps app for a point.
- Push notifications for new alerts once alerts exist.
- Calls, locations, and app usage saved on the phone the same way chats are.
