# BetaScout catalog Worker

One Worker serves the [catalog formats](../../harvester/SCHEMA.md) and opt-in
hints on both hosts, with the same paths, responses and headers. Clients from
0.7.0 onward use `https://betascout-catalog.jrs8205.com/v3/catalog.json` for
the slim catalog. Released apps and the nightly hint calls continue to use
`https://betascout-catalog.jarsi.workers.dev`. Keep `workers_dev: true` explicit.
[Wrangler disables it by default when routes are set](https://developers.cloudflare.com/workers/configuration/routing/workers-dev/).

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
`33259f79-fe27-47fd-9a43-82cc2f6a373b`. Prepare a Worker rollback and check
the intended account, existing KV namespace, limiter, budget, token and
publishing permissions (KV list, write and delete) before rollout.

1. Apply `migrations/0001_hints.sql` to that existing empty D1 database as
   the first remote step. Check that `hints` has the five expected columns,
   uses `WITHOUT ROWID` and has no pending migrations.
2. Either side may go first. Only Worker-first needs a manual `legacy-names`
   seed from published v2. Authenticated listing and consumption refresh it
   during v2-only publication. The upgraded publisher writes the fallback
   alongside its digest index. A missing index gives 503 before budget debit.
3. Before attaching the domain, review the zone's bot protection, firewall,
   redirects and log exports with the owner. App requests must reach the
   Worker without a challenge or redirect. Check that no zone export records
   client addresses. Worker logging settings alone cannot ensure this.
   Check that the exact hostname is free in the same account's active
   `jrs8205.com` zone. Stop on a conflicting record or binding. Deploying
   the [Custom Domain](https://developers.cloudflare.com/workers/configuration/routing/custom-domains/)
   creates the DNS record pointing to this Worker and issues the TLS
   certificate. Wait for HTTPS on the new host and check the existing
   `workers.dev` address immediately.
4. Check both hosts after deployment and again after publication. Expect
   v2 on `/` and v3 on `/v3/catalog.json`. Until v3 exists the new Worker
   returns 404 with `no-store`. The old Worker returns v2 on unknown paths.
   Check matching bodies, headers and strong tags through compression.
   On each available path follow a conditional 304 with an unconditional
   200 and full body through the same cache URL.
5. On each host POST `{"packages":[]}` to `/hints` for 204, `{}` for 400
   and more than 32 KiB of spaces for 413. Without a token, GET `/hints`
   and POST an empty batch to `/hints/consume` for 401. All use `no-store`.
   These checks submit no package names. Check Git and KV membership,
   remaining hints and logging settings.

## Rollback

To remove only the extra host, detach `betascout-catalog.jrs8205.com` under
**Workers & Pages → betascout-catalog → Settings → Domains & Routes**.
Remove its Custom Domain entry from the deployment configuration before
redeploying so it stays detached. Keep the Worker name and `workers_dev: true`.
Check that the old URL still serves both documents and the hint checks pass.
A Worker version rollback leaves D1 rows waiting until the upgrade returns.
A workflow rollback uses the published fallback index. Keep state and
derived files in Git for forward recovery.
