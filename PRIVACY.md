# BetaScout Privacy Policy

*Updated 2027-01-02 · Applies to BetaScout 0.7.0 and later until revised*

BetaScout is a free, open-source Android app for finding and tracking
Google Play betas before or after installation.
Check every claim in the [source](https://github.com/jrs8205/BetaScout) (Apache 2.0).

## The short version

- BetaScout stores your list, memberships, notes and history locally.
  It never sends your whole list or memberships to the catalog server.
  No ads, analytics, telemetry or user tracking.
- BetaScout downloads a shared catalog. Google Play search and discovery
  sharing are off until you turn them on.
- If you sign in, Google sees each app BetaScout checks, normally nearly
  all your installed apps and every app you track.

## Data stored on your device

- **App list and Search.** BetaScout stores Android’s app list locally.
  Search checks it, tracked apps and the catalog on your phone. Catalog
  downloads never include your search words. Pasted and shared Play links
  are read locally. Nothing is fetched for a link before you confirm.
- **Watchlist and markings.** Accounts on this device share notes, marks,
  reminders and watches. Each watch stores a package name, optional app
  name and local ID. Watches survive installation and removal. At 50
  uninstalled apps, make room before adding another. Stopping tracking
  keeps notes and history.
- **Results and history.** BetaScout saves status, membership, check time
  and last error per app and account. From 0.7.0, the first successful check
  starts a history of up to 100 timestamped changes. The app page shows the
  newest five first.
- **Google web session.** BetaScout saves your email if available and
  encrypts the session cookie using Android Keystore. Results are grouped
  by email or a key derived from the cookie if the email is missing.
  The cookie is sent only to Google, and only to read testing pages.

When your session expires, BetaScout deletes the saved sign-in. Your
results stay, and Google’s cookies stay in the app’s sign-in page until
you sign out or clear local account data. Either action removes the
session, those cookies, scan summary, results and history for all accounts.
If the cleanup fails, you can retry it in Settings. Watches, notes,
preferences and records of shared package names remain. Android cloud
backup and device transfer exclude settings, the database and WebView data.

## Network use

1. **Catalog download.** This is the only connection BetaScout makes until
   you sign in, turn on a feature or open a link. It goes to the catalog
   server, by default the project’s `betascout-catalog.jarsi.workers.dev`.
   Change it in Advanced settings. A saved or bundled copy works offline.
   Requests give the app version and sometimes the cached catalog version,
   without cookies, account or device IDs.
2. **Optional Google sign-in and testing pages.** Sign in on Google’s
   in-app page. Each request tells Google which app is being checked.
   Checks cover installed apps (some system apps are left out) and all apps
   tracked on this device, even those added signed out or under another account.
   While you’re signed in, BetaScout checks apps in the background
   automatically on its own schedule. Signing in from Settings starts a scan.
   If you skip the first full scan, checks run gradually. Adding an app,
   requesting a check or returning from a beta page can trigger a check.
   Scans space out requests and stop on rate limits. Automatic reading of
   testing pages is a gray area under Google’s terms. A small risk to your
   account cannot be ruled out.
3. **Optional Google Play search** is off by default. With “Also search
   Google Play” on, Google gets words and language without your account,
   even when signed in. With at least three characters, words go after a
   one-second pause in typing or immediately on the keyboard Search key.
   Play links are never sent as search terms.
4. **Discovery sharing** is off by default. After scans, if you opt in,
   only package names of installed apps whose betas aren’t in the catalog
   yet go to your chosen server, including those found before you turned
   sharing on. No account, email, memberships, device or installation IDs
   are shared. BetaScout remembers reported names locally per server.
   You can turn sharing off in Settings when you’re signed in. Signing out
   keeps your choice. Changing servers turns sharing off.

Links you open in Play, a browser or another app, including support and
Instagram links, use that app’s account and privacy settings. If Play and
the browser can’t open a listing or search, BetaScout may copy its link
with the package name or search words to the clipboard.

## What the server stores

The project’s server stores the catalog, suggested package names, dates
first seen, counts and which checks remain. It uses your IP address
only to limit submissions and never logs it. It stores no sender details
and checks suggestions against Google Play before publication.
Published counts show how often a program was suggested before it was
listed, never who sent it. Other servers have their own policies.

## Permissions

| Permission | Used for |
|---|---|
| `QUERY_ALL_PACKAGES` | Listing, searching and checking installed apps |
| `POST_NOTIFICATIONS` | Reminders, beta openings, sign-in notices and scan progress |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Catalog download, Google sign-in and testing pages, Play search and discovery sharing |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | Letting a manual scan finish if you leave the app |

## Children

BetaScout is a developer/enthusiast utility and is not directed at children.

## Changes and contact

The public repository shows every revision. Send questions and reports to
<https://github.com/jrs8205/BetaScout/issues>.
