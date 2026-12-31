// The nightly harvest updates one durable state and derives both public catalogs.
// Only metadata is read (no APK downloads). APKMirror requests are spaced by the
// robots.txt crawl delay and capped per run; anything skipped is logged.
//
// Set GPLAY_ENABLED=1 (with a JDK and harvester/.gplay.local) to add the
// authoritative Google Play data; otherwise the APKMirror signal stands alone.

import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import {
  parseFeed,
  isBetaItem,
  appPageUrl,
  extractPackageName,
  appNameFromTitle,
} from './apkmirror.js';
import { readPublishedCatalog } from './catalog.js';
import { restore, harvest, documents, serialize, validateRemovalDays } from './state.js';
import { runGplay, SAFE_PACKAGE_RE, bridgeDiagnostic } from './gplay.js';
import { fetchText, sleep } from './fetch.js';
import { fetchHints } from './hints.js';

const FEEDS = ['https://www.apkmirror.com/feed/'];
const CRAWL_DELAY_MS = 3000; // robots.txt: Crawl-delay: 3
const MAX_APPS = Number(process.env.MAX_APPS ?? 8);

const REPO_ROOT = fileURLToPath(new URL('../../', import.meta.url)).replace(/[/\\]$/, '');
const SEED_URL = new URL('../seed-packages.json', import.meta.url);
const PUBLISHED_URL = new URL('../../catalog/catalog.json', import.meta.url);

const STATE_URL = new URL('../../catalog/state.json', import.meta.url);
const SLIM_URL = new URL('../../catalog/catalog-v3.json', import.meta.url);

const REJECTED_URL = new URL('../hints-rejected.json', import.meta.url);
const ERRORED_URL = new URL('../hints-errored.json', import.meta.url);
const CONSUME_PENDING_URL = new URL('../hints-consume-pending.json', import.meta.url);
const GRADLEW = `${REPO_ROOT}${process.platform === 'win32' ? '/gradlew.bat' : '/gradlew'}`;

function optionalText(read, url) {
  try {
    return read(url, 'utf8');
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
    return undefined;
  }
}

async function collectBetaAppPages() {
  const betaByAppPage = new Map(); // app page URL -> feed title
  for (const feedUrl of FEEDS) {
    const { status, text } = await fetchText(feedUrl);
    if (status !== 200) {
      console.error(`feed ${feedUrl} -> HTTP ${status}`);
      continue;
    }
    for (const item of parseFeed(text).filter(isBetaItem)) {
      const page = appPageUrl(item.link);
      if (!betaByAppPage.has(page)) betaByAppPage.set(page, item.title);
    }
  }
  return betaByAppPage;
}

async function discoverPackages(betaByAppPage) {
  const discovered = [];
  let processed = 0;
  let dropped = 0;
  for (const [page, title] of betaByAppPage) {
    if (processed >= MAX_APPS) {
      dropped++;
      continue;
    }
    await sleep(CRAWL_DELAY_MS);
    const { status, text } = await fetchText(page);
    processed++;
    if (status !== 200) {
      console.error(`  page ${page} -> HTTP ${status} (skipped)`);
      continue;
    }
    const packageName = extractPackageName(text);
    if (!packageName || !SAFE_PACKAGE_RE.test(packageName)) {
      console.error(`  no package on ${page} (skipped)`);
      continue;
    }
    discovered.push({ packageName, appName: appNameFromTitle(title) });
    console.log(`  discovered ${packageName}`);
  }
  if (dropped > 0) {
    console.error(`NOTE: capped at MAX_APPS=${MAX_APPS}; ${dropped} beta app(s) not processed this run.`);
  }
  return discovered;
}

/** Returns per-package results, or null when the whole batch could not run
 *  (tool disabled or crashed) — null carries "this says nothing about the
 *  individual packages" through to the callers. */
export function enrichViaGplay(packageNames, { env, log, exec }) {
  if (env.GPLAY_ENABLED !== '1') {
    log('gplay enrichment disabled (set GPLAY_ENABLED=1 to confirm via Google Play).');
    return null;
  }
  log(`Confirming ${packageNames.length} package(s) via gplayapi...`);
  try {
    return runGplay(packageNames, {
      gradlew: env.GRADLEW || GRADLEW, projectRoot: REPO_ROOT,
      javaHome: env.GPLAY_JAVA_HOME || env.JAVA_HOME, exec,
    });
  } catch (error) {
    log(`gplay enrichment failed (${bridgeDiagnostic(error)}). Batch stays pending.`);
    return null;
  }
}

async function readHints(env, fetchImpl, log) {
  if (!env.HINTS_URL || !env.HINTS_TOKEN) {
    log('hints step skipped (HINTS_URL/HINTS_TOKEN not set).');
    return null;
  }
  try {
    return await fetchHints(env.HINTS_URL, env.HINTS_TOKEN, fetchImpl);
  } catch {
    log('hints fetch failed (skipping the step).');
    return null;
  }
}

function logResults({ queue, removed, summary, warnOpenMisses }, log, listed) {
  const { controls, rotation, deferred } = summary;
  if (controls.unconfirmed?.length) {
    log('::warning::Play controls not confirmed: ' + controls.unconfirmed.join(', '));
  }
  if (!controls.passed) {
    log(`::warning::Play controls failed (${controls.present} present, ${controls.conclusive} conclusive, ` +
      `${controls.expected} expected). Ignored ${summary.suppressedNegatives} negative results.`);
  }
  if (rotation.suppressed) {
    log(`::warning::Play rotation suppressed (${rotation.negatives}/${rotation.conclusive} negative today). ` +
      `Ignored ${summary.suppressedNegatives} negative results.`);
  }
  if (warnOpenMisses) {
    log(`::warning::Unconfirmed programs: ${summary.openMisses.total}/${summary.programs} ` +
      '(more than 10% of the catalog). Check Play visibility and recheck results.');
  }
  if (deferred) {
    log(`::warning::Deferred ${deferred} removals at the daily cap of ${summary.removalCap}. ` +
      'These packages will be checked again next night.');
  }
  const { verify, alreadyInCatalog, cooling, retired, erroring, overflow } = queue.selection;
  if (queue.pending) {
    log(`Hints: ${queue.pending} pending; verifying ${verify.length} ` +
      `(in catalog ${alreadyInCatalog.length}, cooling ${cooling.length}, ` +
      `retired ${retired.length}, error-cooldown ${erroring.length}, over cap ${overflow.length}).`);
    if (queue.failed) {
      log(`gplay batch failed: ${queue.failed} hint(s) stay pending untouched (no error cooldown).`);
    }
    for (const { packageName, error } of queue.errors) log(`  hint ${packageName}: ${error}`);
    log(`Hints verified: ${queue.added} added as CROWD, ${queue.rejected} rejected, ` +
      `${queue.errors.length} errored (stay pending).`);
  } else if (listed) {
    log('Hints: none pending.');
  }
  for (const row of removed) log('Removed ' + JSON.stringify(row));
  log('Harvest ' + JSON.stringify(summary));
}

export async function main({
  now = Date.now(), env = process.env, read = readFileSync, write = writeFileSync,
  discover = async () => discoverPackages(await collectBetaAppPages()),
  fetchImpl = fetch, log = console.log,
  verify = names => enrichViaGplay(names, { env, log }),
} = {}) {
  const removalDays = validateRemovalDays(env.GPLAY_REMOVAL_DAYS === undefined
    ? undefined : Number(env.GPLAY_REMOVAL_DAYS));
  const legacy = readPublishedCatalog(() => read(PUBLISHED_URL, 'utf8'));
  const slimText = optionalText(read, SLIM_URL);
  const slim = JSON.parse(slimText ?? 'null');
  const state = restore({
    legacy, saved: optionalText(read, STATE_URL), now,
    initialized: slimText !== undefined || env.CATALOG_INITIALIZED === '1',
  });
  const seeds = JSON.parse(read(SEED_URL, 'utf8')).packages;
  const discovered = await discover();
  const hints = await readHints(env, fetchImpl, log);
  const result = harvest(state, {
    now, discovered, seeds, hints: hints ?? [], verify,
    rejected: JSON.parse(optionalText(read, REJECTED_URL) ?? '{}').rejected,
    errored: JSON.parse(optionalText(read, ERRORED_URL) ?? '{}').errored,
    hintCap: Number(env.GPLAY_HINTS_CAP ?? 25), recheckCap: Number(env.GPLAY_RECHECK_CAP ?? 150),
    removalCap: Number(env.GPLAY_REMOVAL_CAP ?? 10), removalDays,
  });
  const outputs = documents(state, { legacy, slim, now });
  const writeJson = (url, obj, indent) => write(url, JSON.stringify(obj, null, indent) + '\n');
  write(STATE_URL, serialize(state));
  writeJson(PUBLISHED_URL, outputs.legacy, 2);
  writeJson(SLIM_URL, outputs.slim);
  writeJson(REJECTED_URL, { rejected: result.rejected }, 2);
  writeJson(ERRORED_URL, { errored: result.errored }, 2);
  writeJson(CONSUME_PENDING_URL, { packages: result.consumed }, 2);
  logResults(result, log, hints !== null);
}
