# BetaScout

[![Release](https://img.shields.io/github/v/release/jrs8205/BetaScout?label=Release)](https://github.com/jrs8205/BetaScout/releases/latest)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Downloads](https://img.shields.io/github/downloads/jrs8205/BetaScout/total?label=Downloads)](https://github.com/jrs8205/BetaScout/releases)

**Find and track Google Play beta programs for the apps on your device.**

BetaScout scans your installed apps, shows which ones are known to have a Google Play
open-testing (beta) program, opens the opt-in page for you, and reminds you to re-check
the ones you are watching — so you catch a free slot when one opens up.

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

- 📋 **Scans installed apps** — name, icon, version and install source, entirely on-device
- 🔍 **Knows about beta programs** — a shared catalog of apps with known open-testing
  programs, updated daily and grown by opt-in community discoveries that a server-side
  job verifies against Google Play before they are published
- 🔗 **One-tap deep links** — open an app's `play.google.com/apps/testing/…` opt-in page
  or its Play Store page directly
- ✍️ **Track your own status** — mark each app as joined / not joined / full / no program,
  and keep private notes
- ⏰ **Watchlist with reminders** — watch apps you care about and get a notification at
  your chosen interval (7/14/30 days) reminding you to re-check; tapping it opens the
  beta page

## What it does *not* do

Honesty first:

- It **never joins a beta program on your behalf.** Joining requires pressing the *Join*
  button on Google Play yourself.
- **Without signing in it cannot detect whether a program is open or full.** That
  information is only visible to a signed-in Google account on the testing page. If you
  sign in inside the app, BetaScout reads *your own* testing pages to detect your
  memberships and each program's open/full status; otherwise it just takes you there.
- The shared catalog only says a testing program *exists* — your live open/full status
  still comes from the signed-in scan of your own testing pages.
- No accessibility-service automation, no APK sideloading, no Play Store bypassing.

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
3. Done. Listing and tracking work offline; the beta-catalog refresh and the
   signed-in status scan need a network connection.

**Registered with Google.** The package name and signing key are registered in Google's
Android Developer Console, so the app keeps installing as usual under Google's new
[sideloading rules](https://developer.android.com/developer-verification).

> **Why not the Play Store?** BetaScout uses the `QUERY_ALL_PACKAGES` permission to list
> everything installed on your device. That permission is heavily restricted on the Play
> Store, but it is exactly what makes the app useful — so it lives here instead.

## Permissions

| Permission | Why |
|---|---|
| `QUERY_ALL_PACKAGES` | List your installed apps — the whole point of the app |
| `POST_NOTIFICATIONS` | Watchlist reminders and beta-opening alerts (asked on first launch, Android 13+) |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Fetch the beta catalog, and read your own Play testing pages once you sign in |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | Let a manual "Scan now" finish even if you leave the app |

The network is used for exactly two things by default, downloading the beta-program
catalog and — only after you sign in — fetching `play.google.com/apps/testing/…` pages
with your own session to read your memberships. There is no telemetry and no analytics.
Your app list and markings never leave the device.

**Optional discovery sharing (off by default)**

If you enable "Share discoveries" in settings, BetaScout uploads the package names of
apps whose scans found a testing program to the catalog server in use, so the shared
catalog can grow with real-world finds. Only bare package names are ever sent — never
your account, memberships, device identifiers or anything else. The project's server
stores no submitter information. It treats uploaded hints as candidates. They enter
the catalog after the daily harvester independently verifies them against Google Play.
If you choose another server, check its operator's policies before enabling sharing.

The full privacy policy lives in [PRIVACY.md](PRIVACY.md).

## Run your own catalog server

The [server notes](cloudflare/catalog-worker/README.md) describe the project's deployment.
Before enabling the nightly [harvest](harvester/README.md) in your own copy, replace
the project-specific settings.

1. Create your own catalog KV namespace and hints D1 database. In
   `cloudflare/catalog-worker/wrangler.jsonc`, set the service name, the `CATALOG`
   binding's `id`, the `HINTS` binding's `database_name` and `database_id`, and an
   unused rate limiter `namespace_id`. Apply `migrations/0001_hints.sql` to that database.
2. Use the same KV identifier for `--namespace-id` in `harvester/src/publish.js`.
   Set a new secret `HINTS_TOKEN` on your server and in the repository. Deploy the server.
3. In `.github/workflows/harvest.yml`, set **both** `HINTS_URL` entries to your server's
   HTTPS `/hints` URL for fetching and consuming hints. Create the repository secrets
   `CLOUDFLARE_API_TOKEN` (KV list, write and delete), `GPLAY_EMAIL` and
   `GPLAY_AAS_TOKEN` (a dedicated throwaway account). Run the harvest and check that
   the published [v3 catalog](harvester/SCHEMA.md) is available on your server.

Serve `GET /v3/catalog.json` and `POST /hints` over HTTPS. Return 204 for
accepted hints. A v2-only server cannot update this app. If v3 is missing, the
app keeps the last available copy and tries v3 again later.

In **Settings → Catalog server**, enter the final HTTPS base address and save.
Neither request follows redirects. A port and a path prefix are allowed if both
routes are served under that prefix. The default is the project’s server
`https://betascout-catalog.jarsi.workers.dev`. Changing servers, including
**Restore default** followed by **Save**, turns sharing off. The bundled copy
is used until the new server supplies its catalog. Sharing can resume once
that happens and you have opted in for that server.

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

If BetaScout is useful to you, you can support its development:

- [GitHub Sponsors](https://github.com/sponsors/jrs8205) — monthly or one-time
- [Buy Me a Coffee](https://buymeacoffee.com/jrs8205) — no sign-up needed

## License

The app is under the [Apache License 2.0](LICENSE). Beta membership and open/full/closed
status are read by signing into your own Google account and parsing your own testing pages
with [Jsoup](https://jsoup.org/) (MIT); no Google Play private API is used. The backend
harvester (`harvester/`) is GPL-3.0 and runs server-side only.
