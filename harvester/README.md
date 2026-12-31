# BetaScout harvester

The nightly job builds the [two catalog formats](SCHEMA.md). This separate
GPL-3.0-or-later program shares catalog data with the Apache-2.0 app.
It uses Node.js 22 and the [JVM bridge](gplay/README.md). Run `node --test`
from this directory for the offline suite.

## Inputs and checks

The job reads APKMirror feed metadata and resolves package names from app
pages, spacing requests by three seconds and capping pages with `MAX_APPS`.
It downloads no APKs. A 403 can leave the feed incomplete. Review source
terms before running at scale.

With `GPLAY_ENABLED=1`, the bridge checks seeds, discoveries, pending hints
and a rotation of existing entries. An existing Play record survives feed-only
evidence. The job merges one result per package per UTC day. The workflow
sets `GPLAY_HINTS_CAP=100` (local default 25) and `GPLAY_RECHECK_CAP=150`
(default 150). Rotation excludes already scheduled packages. The separate
`GPLAY_REMOVAL_CAP` defaults to 10 removals per UTC day across all inputs.

## Protecting the catalog

Check seeds first. Only previously Play-confirmed seeds still in the catalog
are positive controls. At least five controls and at least 80% of that group
must give conclusive answers. At least 80% of those answers must confirm a
program. A warning names every unconfirmed control even when the group
passes. An ended control can pass through normal removal and leave the group.

The first run starts a new clock for every existing program. A new entry
starts at admission. A Play `present` answer resets both the clock and the
miss count, whatever the restriction. Removal requires **all three** of the
following on the same check.

- Today's answer is an accepted negative.
- At least three distinct UTC days since the clock started have an accepted
  negative, including today. The two kinds can mix and gaps are harmless.
- At least `GPLAY_REMOVAL_DAYS` UTC days have elapsed. The workflow and
  local default are 90. Use a positive safe integer. Day 0 is the start.

An accepted negative is an explicit 404 (`missing`) or matching details
without a program (`noProgram`) and integer `restriction` 1. Both safeguards
must pass. Other or absent restrictions on `noProgram` can reflect account
or device visibility. They count as `restricted` errors. Errors and suppressed
answers leave the clock and misses unchanged. Time alone never removes a row.

The second safeguard suppresses negatives when more than two thirds of at
least ten conclusive rotation checks are negative. Targeted rechecks count.
Seeds, feed checks, new hints and errors stay out of the ratio. If either
safeguard trips, the job warns and ignores negatives from every source,
keeps positives and applies no new denial, hint rejection or cooldown.

## Recheck schedule

The first run spreads undated entries over 27 nights in sorted order.
A program with an open miss is due seven UTC days after its last attempt,
including an individual error. A batch that returns nothing spends no slots.
Seeds and feed checks still run independently and exclude duplicate checks.
Within the daily recheck cap, check in this order.

1. Retry candidates deferred at the removal ceiling, oldest deferral first.
   Check again next night. A new qualifying negative can remove the program,
   a positive saves it and an inconclusive retry returns it to weekly checks.
2. Take due weekly checks, oldest attempt first, up to half the daily cap
   rounded down (75 of 150), less slots used by deferrals and earlier
   follow-ups today. Use a cap of at least two to enable weekly checks.
3. Give every remaining slot to the ordinary rotation, oldest attempt first.

The split protects the rotation as the backlog grows. With 3,973 entries,
24 daily controls, 150 slots and staggered open misses, one full pass in
the steady-state tests took 31 nights at 5% open and 43 at 20%. At 20%,
795 weekly targets compete for 75 slots a night, so expect about 11 days
between checks. These figures assume healthy checks and no deferrals.

## Reading the nightly log

- In `Harvest`, compare `rotation.negatives` with `rotation.conclusive`.
  `negativeShare` is their ratio before suppression, or null without results.
  It includes targeted retries and cannot estimate the fraction of programs
  that ended. Check `controls`, `rotation.suppressed` and `suppressedNegatives`.
- `openMisses` counts surviving programs by latest accepted kind. Compare
  `total` to `programs`. `oldestAgeDays` measures the longest time since
  confirmation or entry among them. `oldestMissAgeDays` measures the longest
  time since a first outstanding miss. Both are null when none are open.
  Above 10% open, one warning per UTC day calls for a visibility check.
  Review the named controls, country and device profile before trusting
  removals. Check the bridge exit status and redacted tail if a batch failed.
- Top-level `restricted` counts listed programs last seen as restricted until
  a conclusive answer. It can overlap open misses. For today's counts and
  error classes, read `seedResults`, `hintResults` and `recheckResults`.
  Each group's `restricted` is included in its errors.
- Check `weekly` within `rolling`, `removalDays`, each `Removed` line and
  the totals `removed`, `removedToday`, `removalCap` and `deferred`. At the
  ceiling the job warns, retains excess entries and publishes everything else.

An accepted negative blocks feed-only admission for 30 days or until a
positive. For new hints the existing policy still applies. An unrestricted
`noProgram` rejects for 30 days. Explicit 404s and restricted answers follow
error retry and retirement rules. Failed batches leave hints pending.
Admission takes the listed count once. Known names settle on replay even
if the previous publication failed after the Git push.

## Publication

Clients from 0.7.0 onward use the slim catalog at
`https://betascout-catalog.jrs8205.com/v3/catalog.json`. The same Worker
serves released apps at `https://betascout-catalog.jarsi.workers.dev/`.
The nightly job keeps listing and consuming hints on that original host.

Only the nightly workflow should generate state. Missing state after bootstrap,
a checksum mismatch or an empty catalog stops publication. Restore damaged
files from a consistent Git revision before retrying. A temporarily older
workflow can add v2 entries. The upgraded job imports those additions and
retains its own evidence for missing rows.

The job pushes state, both documents and both cooldown files together. The
publisher writes both digest targets and the `legacy-names` fallback before
switching the v2 key and metadata. It retains prior targets and those written within
48 hours. Only a successful push and successful publication permit the final
hint consumption step. See the [Worker rollout](../cloudflare/catalog-worker/README.md)
before changing either side.

## Recovery

- For a verified backlog, choose **Harvest beta catalog → Run workflow**
  on `main` and set `removal_cap` to a higher or lower nonnegative integer
  for that run. Zero pauses removals. Scheduled runs use ten. The new
  limit includes removals already made today. A higher limit cannot bypass
  the age, evidence or suppression rules or repeat a completed check. For
  deferred packages, dispatch on the next UTC day before its regular harvest.
- If controls fail, check the named packages, account and error classes.
  When programs really ended, update `harvester/seed-packages.json` on
  `main` with verified positives. Keep at least five Play-confirmed controls.
  For a rotation spike, check the account and recent results before trusting
  further misses. The verdict from a completed seed batch and any rotation
  suppression persist through the UTC day.
- Start a fresh run on `main` after fixing a failure. This workflow checks
  out the branch tip even on a rerun or queued dispatch. A batch with no
  package results can retry the same day. Individual errors rotate back
  on the ordinary or weekly schedule. After a successful push and failed KV
  publish, a fresh run can republish and settle hints without repeating checks.
  Keep the single harvest lock and never manually consume the queue.
