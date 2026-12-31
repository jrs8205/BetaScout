# Beta catalog formats

Both documents list the same packages, sorted and unique. `generatedAt` is the
UTC epoch time in milliseconds of the last content change in that document.
The documents can change independently. Both hosts serve the same paths
and headers. Released clients keep using `https://betascout-catalog.jarsi.workers.dev/`.

## Version 2

`GET /` serves `catalog/catalog.json` from the KV key `catalog`. Released clients
use the existing object layout. A confirmed example follows.

```json
{
  "version": 2,
  "generatedAt": 1783253888947,
  "programs": [{
    "packageName": "org.example.app",
    "appName": "Example",
    "hasBeta": true,
    "productionVersionCode": 17,
    "liveStatus": "UNKNOWN",
    "source": "CROWD",
    "notes": "Reported by users, confirmed via Google Play"
  }]
}
```

`packageName` is the match key. The app can derive the testing URL. Optional
`testingUrl`, `knownStatus`, `statusCheckedAt` and `notes` keep their v2 meanings.
`GPLAYAPI` and `CROWD` denote Play confirmation. An `APKMIRROR` entry can also
be a beta build sighting alone. The production version code can be absent.

## Version 3

Clients from 0.7.0 onward fetch the slim `catalog/catalog-v3.json` with
`GET https://betascout-catalog.jrs8205.com/v3/catalog.json`.
**Check `version === 3` and the column order before applying rows.** Older
Workers return v2 with HTTP 200 on unknown paths. During rollout a missing
v3 target returns 404. Retain the last valid copy or use the v2 parser on
the root response.

```json
{
  "version": 3,
  "generatedAt": 1783253888947,
  "columns": ["packageName", "name", "free", "addedDay", "reports", "developer", "verifiedDay"],
  "programs": [["org.example.app", "Example", null, 20639, 3, "Example Studio", 20639]]
}
```

- `name` is the v2 display name.
- **`free` is always null.** Play details can confirm program existence.
  Full and closed programs can already be listed. The verifier cannot tell
  those states apart or assert a free place. The column is reserved for
  device observations in 0.8.0.
- `addedDay` counts UTC days since 1970-01-01 at first catalog admission.
- `reports` counts submissions naming the package in the listing used for
  admission. Each new listing includes reports accumulated while waiting.
  The count stays fixed after admission because intake filters known names.
  It cannot measure popularity or unique users. Independent discoveries
  can have zero reports. Both historical fields are null when unknown.
- `developer` is the optional developer name from the same details response.
  Icons stay in the repository state only.
- `verifiedDay` is the UTC epoch day of the last Play `present` under this
  rule. It is null until the first such answer, even for an imported program.
  A later negative or error preserves the date. A date change alone updates
  v3 and its `generatedAt` while the v2 bytes stay identical.

## Nightly state

`catalog/state.json` contains a checksummed, versioned state object. Internal
state version 2 starts the clock once, at bootstrap or upgrade from version 1.
Each `programs[packageName]` holds the v2 record, first eligible day, admission
day and report count, developer, icon URL and verification evidence.

- `confirmedDay` starts at that first run for existing rows or at entry for
  later imports and admissions. This fallback never fills `verifiedDay`.
  A Play `present` sets both dates and resets `misses`, even if restricted.
- `misses` counts distinct UTC days with an accepted negative since that
  date. `firstMissDay` and `missKind` record the first outstanding day and
  latest kind. Explicit HTTP 404 and matching `noProgram` with integer
  `restriction` 1 count together. Controls must pass and the rotation guard
  must allow negatives. Errors, suppressed answers and any other or absent
  restriction on `noProgram` leave the evidence unchanged.
- Only a fresh accepted negative can remove a program, after at least three
  negative days and at least `GPLAY_REMOVAL_DAYS` elapsed UTC days (default
  90) since `confirmedDay`. Open misses are due weekly within half the
  recheck budget. The daily removal ceiling defers excess candidates for
  another check next night. Both formats keep them until removal.

State also keeps check times, the latest restriction classification, retry
order, daily guards and budgets, and recent Play denials against feed-only
re-admission. Neither document exposes restriction codes or miss history.
The Worker serves only the derived documents. Repository history is public.
