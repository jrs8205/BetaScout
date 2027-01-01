# Run your own BetaScout catalog server

You can publish a catalog for your own installation or a group of users.
The Android app accepts a final HTTPS base address. A compatible server
needs to serve the [v3 catalog](../harvester/SCHEMA.md#version-3) and accept
optional discovery hints. The steps below use the included server and
nightly job. You can use the app without building it yourself.

## What crosses the network

- The app downloads `GET /v3/catalog.json`. It can send the previous ETag
  in `If-None-Match` to avoid downloading an unchanged file. Both downloads
  and reports identify the app and version in `User-Agent`.
- If the user enables **Share discoveries**, the app sends `POST /hints`
  with a JSON `packages` array of up to 50 package names per request. A
  successful submission returns 204. The server receives no Play session,
  membership status, search words or device identifier. Like any HTTPS
  endpoint, it can see the source IP. The supplied server uses it for rate
  limiting without saving it. Keep request logging disabled and tell users
  how your deployment handles data.
- The server keeps published catalogs and indexes in KV. D1 holds pending
  names, UTC first-seen days and counts, including the snapshot used to
  consume reports. A shared budget stores a day and a count. A hint is a
  candidate. The [harvester](../harvester/README.md) checks candidates with
  its own Play account before publishing confirmed programs. Published
  entries and aggregate counts can be public in your repository.

The project uses `https://betascout-catalog.jarsi.workers.dev` for every
app version. It has no custom domain. Using a domain in your own zone is
your choice as the operator. Even with Worker logging disabled,
[zone security analytics](https://developers.cloudflare.com/waf/analytics/security-events/)
can show you source IP addresses and sampled requests. Explain that
visibility to your users if you choose such a domain.

## Prepare a separate deployment

Make your own copy of this repository, including `catalog/state.json` and
the matching catalog files. Keep the nightly workflow disabled until the
destinations and credentials belong to you. You need Node.js and access
to your own Cloudflare account. Run these commands from your copy.

### Create storage

In [the server configuration](../cloudflare/catalog-worker/wrangler.jsonc),
change the service `name` to a name of your own. Keep `workers_dev` enabled,
with no routes, for the same hosting arrangement as the project. Keep
observability and Logpush off. Check the account shown by `whoami` before
creating the [KV namespace](https://developers.cloudflare.com/kv/get-started/)
and [D1 database](https://developers.cloudflare.com/workers/wrangler/commands/d1/).

```sh
cd cloudflare/catalog-worker
npm ci
npx wrangler@4 login
npx wrangler@4 whoami
npx wrangler@4 kv namespace create CATALOG
npx wrangler@4 d1 create my-catalog-hints
```

Replace the existing `CATALOG` binding’s `id` with the returned KV ID.
For `HINTS`, set `database_name` to `my-catalog-hints` and `database_id`
to the returned database ID. Use one binding of each name. Give
`HINT_LIMITER` an unused numeric `namespace_id`. Keep `HINT_BUDGET` and
its Durable Object migration. The tests in `test/hosts.test.js` pin the
project’s deployment. Update those expectations in your own copy.

### Apply the hints migration

Check all identifiers again before running these commands. Apply
[0001_hints.sql](../cloudflare/catalog-worker/migrations/0001_hints.sql)
to your new database, then check for five columns and no pending migrations.

```sh
npx wrangler@4 d1 migrations apply my-catalog-hints --remote
npx wrangler@4 d1 migrations list my-catalog-hints --remote
npx wrangler@4 d1 execute my-catalog-hints --remote --command "PRAGMA table_info(hints)"
```

### Deploy and set the secret

Deploy the Worker under your service name. Save the HTTPS address it
prints. At the [secret prompt](https://developers.cloudflare.com/workers/configuration/secrets/),
enter a fresh, random token from a password manager. Setting it publishes
a new version. The authenticated hint endpoints are unavailable until
the token is set.

```sh
npx wrangler@4 deploy
npx wrangler@4 secret put HINTS_TOKEN
```

Use the same token in the nightly job. The app never needs it.

## Connect the publisher and the nightly job

1. In [publish.js](../harvester/src/publish.js), replace the value after
   `--namespace-id` with the **same KV ID** you used for `CATALOG`.
2. In [harvest.yml](../.github/workflows/harvest.yml), change **both**
   `HINTS_URL` entries to your server’s HTTPS `/hints` URL. For example, use
   `https://catalog.example.org/hints` for both. The first step lists the
   pending names. The final step appends `/consume` after a successful
   repository push and publication. Keep the job serialized so another
   listing cannot replace the snapshot between those steps.
3. Add repository secrets for `HINTS_TOKEN`, `CLOUDFLARE_API_TOKEN` with KV
   list, write and delete access, and `GPLAY_EMAIL` and `GPLAY_AAS_TOKEN`
   for a dedicated throwaway account. See the [Play check setup](../harvester/gplay/README.md#setup-one-time).
   Keep credentials out of configuration files, logs and commits.
4. Allow the workflow to write its results to `main`. Enable **Harvest beta
   catalog** and run it manually once. Verify the push and the publication
   step before relying on the schedule. The publisher writes both catalog
   formats and the package index. Without that index, hint intake can return
   503. See the [server notes](../cloudflare/catalog-worker/README.md) for
   caching and recovery.

## Check the service

Use the final hostname and any path prefix in place of the example below.
These checks send no package names.

```sh
base=https://catalog.example.org
curl -i "$base/v3/catalog.json"
curl -i -H 'Content-Type: application/json' --data '{"packages":[]}' "$base/hints"
curl -i "$base/hints"
```

Expect a 200 response with `version` equal to 3, the expected columns and
a nonempty `programs` array. Compare it with `catalog/catalog-v3.json` from
the same publication. Repeat the GET with the returned ETag as
`If-None-Match` and expect 304. The empty POST should return 204. An
unauthenticated GET of hints should return 401. A redirect, an HTML page
or a v2 document at the v3 URL will not work.

## Point the app at your server

Open **Settings → Advanced → Catalog server**. Enter the HTTPS base address,
for example `https://catalog.example.org`, and choose **Save**. Leave off
`/v3/catalog.json` and `/hints`. A port and a path prefix are allowed when
both endpoints use that prefix. The app does not follow redirects.

Changing servers switches sharing off and starts with the bundled catalog.
Check the server row for errors and use **Try again** if needed. Confirm that
Search finds a program from your published catalog. The sharing switch appears
only when you are signed in. Reports can resume after a successful update
and a fresh opt-in for the selected server.

**Restore default** fills the editor with the project address. **Cancel**
leaves the current choice alone. **Save** applies the change, with the
same sharing rule.
