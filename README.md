# BetaScout

[![Release](https://img.shields.io/github/v/release/jrs8205/BetaScout?label=Release)](https://github.com/jrs8205/BetaScout/releases/latest)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/jrs8205/BetaScout/total?label=Downloads)](https://github.com/jrs8205/BetaScout/releases)

**Find and watch Google Play betas, even before you install an app.**

Use the catalog without signing in or connect your Google account to check
your memberships and see which betas had room at the last check.

The app is available in seven languages: **English**, **Finnish** (suomi), **Spanish**
(español), **German** (Deutsch), **French** (français), **Italian** (italiano) and
**Brazilian Portuguese** (português do Brasil). It follows your device language
automatically; on Android 13+
you can also pick the language per app in system settings. Native speakers: corrections
are very welcome — please [open an issue](https://github.com/jrs8205/BetaScout/issues).

## In the media

- 📰 [Saudi Android's look at BetaScout](https://www.saudiandroid.net/2026/08/%d8%aa%d8%b7%d8%a8%d9%8a%d9%82-betascout-%d8%b9%d9%84%d9%89-%d8%a7%d9%86%d8%af%d8%b1%d9%88%d9%8a%d8%af.html) (in Arabic)
- ▶️ [Video walkthrough by @odorizzioficial](https://youtu.be/pvlpOOCeWUQ) (in Brazilian Portuguese)

## What it does

- Use the bottom bar to move between Apps, Watchlist, Search and Settings.
- Search installed apps, tracked apps and the catalog even offline. Paste a Google Play
  app or testing link or share one to BetaScout. Review it before you track it.
- Track an app you haven’t installed and check it right away if signed in.
  At 50 uninstalled apps, make room before adding another. Your watchlist
  survives installation and removal. Optional reminders every 7, 14 or 30
  days apply to installed apps.
- Mark your own status and save notes. See the latest five events in app
  details or expand the local history (up to 100 per app and account).
  Stopping tracking keeps history. Signing out clears it for all accounts.
- Follow a manual scan, leave it running and see a summary with program
  changes. Open a result, then press Back to return to the summary.
  While you’re signed in, BetaScout checks apps automatically in the
  background on its own schedule. Signing in from Settings starts a scan.
- Get an alert when a signed-in scan detects a new opening for a watched
  app you haven’t joined, even if it isn’t installed. Checks aren’t continuous.

## Joining a beta

BetaScout opens the official testing page. **Only you can join on Google Play.**
The catalog identifies known programs. Personal membership and open, full
or closed status come from signed-in checks and can change between scans.
There is no accessibility-service automation, APK sideloading or Play Store bypass.

## Screenshots

| Front page | Joined betas | No beta | App details |
|:---:|:---:|:---:|:---:|
| ![Front page](docs/screenshots/frontpage.png) | ![Joined betas](docs/screenshots/joined-page.png) | ![No beta](docs/screenshots/no-beta-page.png) | ![App details](docs/screenshots/app-page.png) |

| App details — no beta | Watchlist | Settings |
|:---:|:---:|:---:|
| ![App details with no known beta](docs/screenshots/app-page-no-beta.png) | ![Watchlist](docs/screenshots/watchlist.png) | ![Settings](docs/screenshots/settings.png) |

## Installation

BetaScout is distributed as an APK via [GitHub Releases](https://github.com/jrs8205/BetaScout/releases)
and is also available on Aptoide and
[SourceForge](https://sourceforge.net/projects/betascout/) — it is **not** on the Play Store.

1. Download the latest APK from the Releases page.
2. Allow installs from unknown sources when Android asks.
3. Open the APK and confirm installation.

New users get a four-step introduction. If you skip the first full scan
after signing in, BetaScout checks your apps gradually in the background.
Anyone who finished setup in an earlier version goes straight to the app.

**Registered with Google.** The package name and signing key are registered in Google's
Android Developer Console, so the app keeps installing as usual under Google's new
[sideloading rules](https://developer.android.com/developer-verification).

> **Why not the Play Store?** BetaScout uses the `QUERY_ALL_PACKAGES` permission to list
> everything installed on your device. That permission is heavily restricted on the Play
> Store, but it is exactly what makes the app useful — so it lives here instead.

## Permissions

| Permission | Why |
|---|---|
| `QUERY_ALL_PACKAGES` | Listing, searching and checking installed apps |
| `POST_NOTIFICATIONS` | Reminders, beta openings, sign-in notices and scan progress |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Catalog download, Google sign-in and testing pages, Play search and discovery sharing |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | Letting a manual scan finish if you leave the app |

## Network use

1. **Catalog download.** The app refreshes the catalog from the project’s
   server. Change the address in Advanced settings to use another operator.
2. **Optional Google sign-in and testing pages.** Google sees each app
   checked with your account, normally nearly all installed apps and every
   app tracked on this device, including those added while signed out or
   under another account. Automatic reading of testing pages is a gray area
   under Google’s terms. A small risk to your account cannot be ruled out.
3. **Optional Google Play search** is off by default. When it’s on, Google
   gets search words without your account after a one-second pause in typing
   or when you press the keyboard Search key (at least three characters).
   Play links are never sent as search terms.
4. **Discovery sharing** is off by default. If you opt in, only package
   names of installed apps whose betas aren’t in the catalog yet go to the
   chosen catalog server, including those found before you turned sharing
   on. Changing servers turns sharing off. The project’s server independently verifies
   candidates against Google Play, logs no IP addresses and stores no
   submitter information. Check other operators’ policies before sharing.

Links you open in Play, the browser or other apps, including support and
Instagram links, use their own privacy settings. There are no ads,
analytics or telemetry. BetaScout never sends your whole app list or
memberships to the catalog server.

The full privacy policy lives in [PRIVACY.md](PRIVACY.md).

## Run your own catalog server

The default is the project’s server `https://betascout-catalog.jarsi.workers.dev`.
Follow the [self-hosting guide](docs/self-hosting.md) to publish
your own catalog and connect the app to it.

## Building from source

Requirements: JDK 17+ and the Android SDK (or just Android Studio).

```bash
git clone https://github.com/jrs8205/BetaScout.git
cd BetaScout
./gradlew assembleDebug   # APK at app/build/outputs/apk/debug/
./gradlew test            # unit tests
```

## Tech stack

Kotlin · Jetpack Compose (Material 3) · MVVM + Repository · Room · DataStore ·
WorkManager · Hilt · Navigation-Compose · kotlinx-serialization

- minSdk 26 (Android 8.0) · targetSdk 36
- Core logic is unit-tested (TDD): link building, package scanning, seed parsing,
  repository behavior, list filtering and reminder scheduling policy

## Roadmap

- [x] Opt-in, signed-in check of your own testing pages (membership + open/full status)
- [x] Community-sourced beta-program catalog (opt-in discovery sharing + daily
  server-side verification against Google Play)

Suggestions and bug reports are welcome in [Issues](https://github.com/jrs8205/BetaScout/issues).

## Support development

You can support development or follow news of new versions.

- [GitHub Sponsors](https://github.com/sponsors/jrs8205) — monthly or one-time
- [Buy Me a Coffee](https://buymeacoffee.com/jrs8205) — no sign-up needed
- [Instagram](https://www.instagram.com/jrs8205_developer/) — @jrs8205_developer

## License

The app is under the [Apache License 2.0](LICENSE). Beta membership and open/full/closed
status are read by signing into your own Google account and parsing your own testing pages
with [Jsoup](https://jsoup.org/) (MIT); no Google Play private API is used. The backend
harvester (`harvester/`) is GPL-3.0 and runs server-side only.
