// Crowd-hint verification support: pure selection/merge logic plus thin,
// injectable transports. The daily run (src/run.js) orchestrates them. Hints
// are only candidates — nothing reaches the catalog without gplayapi saying
// the package really has a testing program.

import { restrictedNoProgram } from './checks.js';

export const REJECTED_TTL_MS = 30 * 24 * 3600 * 1000;
// A hint that keeps erroring in gplayapi stops occupying verify slots after
// this many attempts and gets one retry per TTL window.
export const ERROR_COOLDOWN_ATTEMPTS = 3;
export const ERRORED_TTL_MS = 30 * 24 * 3600 * 1000;
// After this many attempts a hint in error cooldown is consumed instead of
// left pending: packages gplayapi never resolves (system apps, other regions)
// would otherwise sit in the Worker queue forever. The error history is kept,
// so a later report of the same package still gets one retry per window.
export const ERROR_RETIRE_ATTEMPTS = 5;

/**
 * Splits pending hints into what this run verifies and what it skips.
 * @param hints [{packageName, firstSeen, count}]
 * @param options {catalogPackages: Set, rejected: [{packageName, rejectedAt}],
 *   errored: [{packageName, attempts, lastError, lastErrorAt}], now, cap, attempted: Set}
 * @returns {verify, alreadyInCatalog, cooling, retired, erroring, attemptedToday, overflow} —
 *   package name arrays; verify is oldest-first so long-waiting hints go before
 *   fresh ones.
 */
export function selectHintsToVerify(hints, { catalogPackages, rejected, errored = [], now, cap, attempted = new Set() }) {
  const coolingSet = new Set(
    rejected
      .filter((entry) => now - entry.rejectedAt < REJECTED_TTL_MS)
      .map((entry) => entry.packageName),
  );
  const inErrorCooldown = errored.filter(
    (entry) =>
      entry.attempts >= ERROR_COOLDOWN_ATTEMPTS && now - entry.lastErrorAt < ERRORED_TTL_MS,
  );
  const retiredSet = new Set(
    inErrorCooldown
      .filter((entry) => entry.attempts >= ERROR_RETIRE_ATTEMPTS)
      .map((entry) => entry.packageName),
  );
  const erroringSet = new Set(inErrorCooldown.map((entry) => entry.packageName));
  const verify = [];
  const alreadyInCatalog = [];
  const cooling = [];
  const retired = [];
  const erroring = [];
  const overflow = [];
  const attemptedToday = [];
  const oldestFirst = [...hints].sort((a, b) => (a.firstSeen ?? 0) - (b.firstSeen ?? 0));
  for (const hint of oldestFirst) {
    const packageName = hint.packageName;
    if (catalogPackages.has(packageName)) {
      alreadyInCatalog.push(packageName);
    } else if (coolingSet.has(packageName)) {
      cooling.push(packageName);
    } else if (retiredSet.has(packageName)) {
      retired.push(packageName);
    } else if (erroringSet.has(packageName)) {
      erroring.push(packageName);
    } else if (attempted.has(packageName)) {
      attemptedToday.push(packageName);
    } else if (verify.length < cap) {
      verify.push(packageName);
    } else {
      overflow.push(packageName);
    }
  }
  return { verify, alreadyInCatalog, cooling, retired, erroring, attemptedToday, overflow };
}

/**
 * Splits a verify batch by its gplayapi results. results === null means the
 * whole batch failed (tool crash, expired credentials): that says nothing about
 * the individual hints, so none of them gets a per-package error — recording
 * one would push every hint into the 30-day error cooldown after three bad
 * nights.
 * @returns {confirmed: [gplayResult], rejected: [packageName],
 *   errored: [{packageName, error}], batchFailed} — errored hints stay pending
 *   on the Worker.
 */
export function partitionVerifyResults(verify, results) {
  if (results === null) {
    return { confirmed: [], rejected: [], errored: [], batchFailed: true };
  }
  const byPackage = new Map(results.map((r) => [r.packageName, r]));
  const confirmed = [];
  const rejected = [];
  const errored = [];
  for (const packageName of verify) {
    const result = byPackage.get(packageName);
    if (!result) {
      errored.push({ packageName, error: 'no result from gplayapi' });
    } else if (result.error !== undefined) {
      errored.push({ packageName, error: result.error });
    } else if (result.kind === 'present') {
      confirmed.push(result);
    } else if (restrictedNoProgram(result)) {
      errored.push({ packageName, error: 'restricted' });
    } else if (result.kind === 'noProgram') {
      rejected.push(packageName);
    } else {
      // Unlisted or region-limited apps keep the existing retry and retirement policy.
      errored.push({ packageName, error: result.kind === 'missing' ? 'HTTP 404' : 'invalid result' });
    }
  }
  return { confirmed, rejected, errored, batchFailed: false };
}

/**
 * Packages settled from the Worker's viewpoint after a verify run: confirmed,
 * rejected now, already in the catalog, retired after repeated errors — plus
 * "cooling" hints, i.e. ones rejected on an earlier run whose consume step
 * failed. Re-listing those every run is the recovery path: without it they
 * stay pending for the full rejected TTL and then burn a verify slot just to be
 * re-rejected.
 */
export function settledForConsume({
  confirmedPackages,
  rejectedNow,
  alreadyInCatalog,
  cooling,
  retired = [],
}) {
  return [
    ...new Set([...confirmedPackages, ...rejectedNow, ...alreadyInCatalog, ...cooling, ...retired]),
  ];
}

/** Adds this run's verification failures to the rejected list; a re-rejection
 *  refreshes the timestamp so the 30-day cooldown restarts. */
export function updateRejected(rejected, failures, now) {
  const byPackage = new Map(rejected.map((entry) => [entry.packageName, entry]));
  for (const packageName of failures) {
    byPackage.set(packageName, { packageName, rejectedAt: now });
  }
  return [...byPackage.values()];
}

/** Drops rejections whose cooldown has expired: selection ignores them, so
 *  keeping them would only grow the committed file without bound. */
export function pruneRejected(rejected, now) {
  return rejected.filter((entry) => now - entry.rejectedAt < REJECTED_TTL_MS);
}

/** Adds this run's gplayapi errors to the errored list: first failure starts
 *  at one attempt, repeats increment and refresh the message/timestamp. */
export function updateErrored(errored, failures, now) {
  const byPackage = new Map(errored.map((entry) => [entry.packageName, entry]));
  for (const { packageName, error } of failures) {
    const attempts = (byPackage.get(packageName)?.attempts ?? 0) + 1;
    byPackage.set(packageName, { packageName, attempts, lastError: error, lastErrorAt: now });
  }
  return [...byPackage.values()];
}

/** Removes packages that settled (confirmed or rejected) from the errored list
 *  so an eventual success wipes the failure history. */
export function clearErrored(errored, settledPackages) {
  const settled = new Set(settledPackages);
  return errored.filter((entry) => !settled.has(entry.packageName));
}

/** Catalog entry for a gplayapi-verified crowd hint. */
export function crowdEntry(gplayResult) {
  return {
    packageName: gplayResult.packageName,
    appName: gplayResult.name || gplayResult.packageName,
    hasBeta: true,
    productionVersionCode: gplayResult.versionCode,
    liveStatus: 'UNKNOWN',
    source: 'CROWD',
    notes: 'Reported by users, confirmed via Google Play',
  };
}

export async function fetchHints(url, token, fetchImpl) {
  const response = await fetchImpl(url, {
    headers: { authorization: `Bearer ${token}` },
  });
  if (!response.ok) throw new Error(`GET ${url} -> HTTP ${response.status}`);
  return (await response.json()).hints ?? [];
}

export async function consumeHints(url, token, packages, fetchImpl) {
  const response = await fetchImpl(`${url}/consume`, {
    method: 'POST',
    headers: {
      authorization: `Bearer ${token}`,
      'content-type': 'application/json',
    },
    body: JSON.stringify({ packages }),
  });
  if (!response.ok) throw new Error(`POST ${url}/consume -> HTTP ${response.status}`);
}

/**
 * Consumes the settled hints the harvest recorded into its pending file. Runs
 * only after the catalog has been durably published (KV + git commit): if the
 * publish fails, the hints stay pending and the next run settles them again —
 * a verified candidate can never be lost with the runner.
 * @returns the number of packages consumed (0 when there is nothing to do).
 */
export async function consumePendingHints({ readPending, url, token, fetchImpl }) {
  let packages;
  try {
    packages = JSON.parse(readPending()).packages ?? [];
  } catch {
    return 0;
  }
  if (packages.length === 0) return 0;
  await consumeHints(url, token, packages, fetchImpl);
  return packages.length;
}
