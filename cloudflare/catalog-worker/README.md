# BetaScout catalog Worker

All app versions and the nightly hint calls use
`https://betascout-catalog.jarsi.workers.dev`. The path selects the
[catalog format](../../harvester/SCHEMA.md). Clients before 0.7.0 use `/`
for v2. Clients from 0.7.0 onward use `/v3/catalog.json` for v3. Keep
`workers_dev: true` explicit and leave routes and custom domains unset.

## Public documents

GET and HEAD on `/` use KV key `catalog`. Its metadata supplies SHA-256
digests `v2`, `v3` and `names`. The latter two identify `slim:<digest>` for
`/v3/catalog.json` and the internal `names:<digest>` package array. A matching
`If-None-Match` returns 304 using key metadata only. A 200 gets a strong
quoted tag computed from the actual response bytes. An old publisher without
metadata gets full hashed responses until the next upgraded publication.

Workers Cache can serve the previous public document for one hour after
publication, plus KV propagation time. The app has its own freshness window.
Errors and hint routes use `no-store`. Keep observability and Logpush off
to honour the [privacy promise](../../PRIVACY.md).

## Hints

- `POST /hints` accepts a JSON `packages` array of up to 50 package names,
  each at most 150 characters. The request limit is 32 KiB. Known names
  and duplicates consume no daily budget. The source limiter remains
  10 posts/minute and the global budget 5,000 packages per UTC day.
  A database statement stores the whole batch atomically. Failed writes
  trigger a refund. Status codes remain 204, 400, 413, 429, 503 and 500.
- `GET /hints` and `POST /hints/consume` require the existing bearer token.
  Keep a single serialized harvester. Each authenticated listing replaces
  the D1 snapshot with the current counts, including reports that accumulated
  while candidates waited. It merges remaining KV hints by package, adding
  counts and retaining the earlier first sighting. Avoid manual listings
  between harvest and consumption. Consume takes a `packages` array, subtracts
  the latest listed SQL counts and deletes matching legacy keys. Later
  arrivals stay pending, including across a retry of partial KV deletion.
- Only D1 receives new hints. It stores both first-seen fields at UTC
  midnight in epoch milliseconds, with no insertion row ID. Keep reading
  both stores while legacy hints drain. No pause or import is required.

## Rollout

The reviewer created `betascout-hints` in EEUR. The `HINTS` binding pins
`33259f79-fe27-47fd-9a43-82cc2f6a373b`. Check the intended account, existing
KV namespace, limiter, budget, token and publishing permissions (KV list,
write and delete) before rollout.

1. If `migrations/0001_hints.sql` is pending, apply it to the existing empty
   D1 database first. Check that `hints` has the five expected columns,
   uses `WITHOUT ROWID` and has no pending migrations.
2. Either side may go first. Only Worker-first needs a manual `legacy-names`
   seed from published v2. Authenticated listing and consumption refresh it
   during v2-only publication. The upgraded publisher writes the fallback
   alongside its digest index. A missing index gives 503 before budget debit.
3. Record the current Worker version and keep it ready for rollback. Deploy
   `betascout-catalog` and check its `workers.dev` address immediately.
4. Check both paths through Workers Cache after deployment and again after
   publication. Expect v2 on `/` and v3 on `/v3/catalog.json`. Until v3 exists
   the new Worker returns 404 with `no-store` on the slim path. Check the
   version in the body because the old Worker returns v2 on unknown paths.
   For each published document, compare the decoded bytes and strong ETag
   with the published file, including with compression enabled. HEAD should
   return the same tag and no body. With digest metadata in place, send
   `If-None-Match` with that tag for a bodyless 304, then immediately GET
   the same URL without the condition for a 200 with the full document.
5. POST `{"packages":[]}` to `/hints` for 204, `{}` for 400
   and more than 32 KiB of spaces for 413. Without a token, GET `/hints`
   and POST an empty batch to `/hints/consume` for 401. All use `no-store`.
   These checks submit no package names. Check Git and KV membership,
   remaining hints and logging settings.

## Rollback

Restore the recorded Worker version and recheck the root catalog and hint
endpoints. D1 rows wait until the upgrade returns.
A workflow rollback uses the published fallback index. Keep state and
derived files in Git for forward recovery.
