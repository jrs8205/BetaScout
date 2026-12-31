# gplayapi cross-check (server-side, plain JVM)

Reports what the checking account can see in one Play details lookup per package.

## How it works

`com.auroraoss:gplayapi` is published only as an Android library, but at runtime
it touches just four `android.*` classes (`util.Base64`, `util.Log`, `os.Parcel`,
`os.Parcelable`). We consume its extracted `classes.jar` and supply tiny JVM stubs
for those (`src/main/java/android/…`), plus an explicit device profile
(`src/main/resources/device.properties`) so it doesn't need a Context for res/raw.

The helper maps unsuccessful requests to a common exception. The bridge
captures the status on each call and checks that the item and app details
match the requested package before interpreting program information.

## Setup (one-time)

The GPL jar is outside Git. From this directory use the workflow's pinned artifact.

```bash
curl -sL https://repo1.maven.org/maven2/com/auroraoss/gplayapi/3.4.2/gplayapi-3.4.2.aar -o /tmp/g.aar
echo "5653052845cee813cd909995bc5e9d9d8846604b53df88cf0ea0965dc99e79e2  /tmp/g.aar" | sha256sum -c - || exit 1
mkdir -p libs && unzip -o /tmp/g.aar classes.jar -d libs && mv libs/classes.jar libs/gplayapi-3.4.2.jar
```

Credentials live in `../.gplay.local` (EMAIL, AAS_TOKEN — a master token, gitignored).

## Run

From the repository root, `./gradlew -p harvester/gplay build` includes
offline tests with a simulated HTTP client. A real verification requires
the dedicated account and contacts Play through its unofficial API.

```bash
./gradlew -p harvester/gplay run --quiet --args="../.gplay.local com.whatsapp"
```

Each line is JSON with `packageName` and `kind`. A successful match includes
the HTTP status, name and any available version code, developer and icon URL.

| Kind | Evidence |
| --- | --- |
| `present` | Matching details include program information |
| `noProgram` | Matching details omit program information |
| `missing` | Explicit 404 on this request |
| `error` | Other HTTP failure, incomplete or mismatched details, or exception |

For matching details, `restriction` is the item's raw integer availability
restriction. The field is omitted if availability or the restriction is
absent. The harvester accepts `present` regardless of that value. It treats
`noProgram` as negative evidence only for `restriction: 1` (the pinned
library's `NOT_RESTRICTED`). Every other value and an absent field give the
inconclusive error label `restricted`. The bridge keeps the original kind
so the account's response can be inspected. A 404 has no item to inspect.

The result says nothing about free places. The Node reader accepts successful
legacy tab-separated lines for one release. Ambiguous legacy nulls and
exception strings cannot advance removal counters.
