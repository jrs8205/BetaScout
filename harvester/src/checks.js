// Only compact classifications enter Git and the workflow log. Older bridge
// failures can include arbitrary exception messages and account information.
function errorLabel(result) {
  if (Number.isInteger(result.status) && result.status >= 400 && result.status <= 599) {
    return 'HTTP ' + result.status;
  }
  const text = String(result.error ?? '');
  if (/^HTTP [1-5]\d\d$/.test(text) || text === 'invalid details') return text;
  return /^([A-Za-z][A-Za-z0-9_$]*(?:Error|Exception))(?=:|$)/.exec(text)?.[1] ?? 'invalid result';
}

// gplayapi 3.4.2 Constants.Restriction.NOT_RESTRICTED.restriction.
// Missing availability cannot establish absence, even on a valid HTTP 200.
const NOT_RESTRICTED = 1;

export function restrictedNoProgram(result) {
  return result?.kind === 'noProgram' && result.restriction !== NOT_RESTRICTED;
}

function checked(packageName, result) {
  if (restrictedNoProgram(result)) return { packageName, kind: 'error', error: 'restricted' };
  if (result?.kind === 'error') return { packageName, kind: 'error', error: errorLabel(result) };
  if (result?.kind === 'present' || result?.kind === 'noProgram' ||
      (result?.kind === 'missing' && result.status === 404)) return result;
  return { packageName, kind: 'error', error: 'invalid or missing result' };
}

// The historical seed file includes candidates too. Only seeds previously
// confirmed by Play are positive controls. An ended seed drops out on removal.
function scoreControls(programs, seeds, results) {
  const known = seeds.filter(pkg => ['CROWD', 'GPLAYAPI'].includes(programs[pkg]?.legacy.source));
  const conclusive = known.filter(pkg => results.get(pkg)?.kind !== 'error' && results.has(pkg));
  const present = conclusive.filter(pkg => results.get(pkg).kind === 'present').length;
  return {
    expected: known.length, conclusive: conclusive.length, present,
    unconfirmed: known.filter(pkg => results.get(pkg)?.kind !== 'present'),
    passed: conclusive.length >= 5 && conclusive.length >= 0.8 * known.length &&
      present >= 0.8 * conclusive.length,
  };
}

// Count raw conclusive rechecks before converting any negatives to errors.
// Follow-ups are intentionally biased toward misses. Require at least ten
// results with more than two negatives per positive to flag a widespread failure.
function scoreRotation(checks, results, prior) {
  let { negatives = 0, conclusive = 0, suppressed = false } = prior ?? {};
  for (const pkg of checks) {
    const { kind } = results.get(pkg);
    if (kind === 'error') continue;
    conclusive++;
    if (kind !== 'present') negatives++;
  }
  suppressed ||= conclusive >= 10 && negatives * 3 > conclusive * 2;
  const negativeShare = conclusive ? negatives / conclusive : null;
  return { negatives, conclusive, negativeShare, suppressed };
}

export function checkBatches({
  verify, programs, seeds, feed, hints, checks, attempted, priorControls, priorRotation,
}) {
  const results = new Map();
  const failed = new Set();
  function check(group) {
    const names = [...new Set(group)].filter(pkg => !attempted.has(pkg) && !results.has(pkg));
    if (!names.length) return;
    const batch = verify(names);
    const byName = new Map();
    for (const row of batch ?? []) {
      byName.set(row.packageName, byName.has(row.packageName) ? null : row);
    }
    const ran = names.some(pkg => byName.has(pkg));
    for (const pkg of names) {
      if (ran) results.set(pkg, checked(pkg, byName.get(pkg)));
      else {
        failed.add(pkg);
        results.set(pkg, { packageName: pkg, kind: 'error', error: 'batch failed' });
      }
    }
  }

  check(seeds);
  const controls = priorControls ?? scoreControls(programs, seeds, results);
  check(feed);
  check(hints);
  check(checks);

  const rotation = scoreRotation(checks, results, priorRotation);
  const suppressed = new Set();
  if (!controls.passed || rotation.suppressed) {
    const error = controls.passed ? 'rotation spike' : 'controls failed';
    for (const [pkg, result] of results) {
      if (result.kind === 'missing' || result.kind === 'noProgram') {
        suppressed.add(pkg);
        results.set(pkg, { packageName: pkg, kind: 'error', error });
      }
    }
  }

  function tally(names) {
    const stats = { present: 0, noProgram: 0, missing: 0, error: 0, errors: {} };
    for (const pkg of names) {
      const row = results.get(pkg);
      if (!row) continue;
      stats[row.kind]++;
      if (row.kind === 'error') stats.errors[row.error] = (stats.errors[row.error] ?? 0) + 1;
    }
    // A subset of errors. Keep the existing totals and per-label breakdown.
    stats.restricted = stats.errors.restricted ?? 0;
    return stats;
  }

  return {
    results, failed, suppressed, controls,
    summary: {
      controls, rotation, suppressedNegatives: suppressed.size, packagesInFailedBatches: failed.size,
      attempted: results.size - failed.size, errors: tally(results.keys()).error,
      seedResults: tally(seeds), hintResults: tally(hints), recheckResults: tally(checks),
    },
  };
}
