import { createHash } from 'node:crypto';
import { buildCatalog } from './catalog.js';
import { checkBatches } from './checks.js';
import { SAFE_PACKAGE_RE } from './gplay.js';
import { mergeCatalogEntries } from './merge.js';
import {
  selectHintsToVerify, partitionVerifyResults, crowdEntry, settledForConsume,
  updateRejected, pruneRejected, updateErrored, clearErrored, REJECTED_TTL_MS,
} from './hints.js';

const DAY = 86_400_000;
const dayOf = time => Math.floor(time / DAY);
const COLUMNS = ['packageName', 'name', 'free', 'addedDay', 'reports', 'developer', 'verifiedDay'];
const WEEK = 7;

export function validateRemovalDays(days = 90) {
  if (!Number.isSafeInteger(days) || days < 1) {
    throw Error('GPLAY_REMOVAL_DAYS must be a positive safe integer');
  }
  return days;
}

// The age clock starts even for an unverified import. Only a real positive
// supplies the public date.
function evidence(day, verifiedDay = null) {
  return {
    confirmedDay: day, verifiedDay, misses: 0, missKind: null, firstMissDay: null,
    deferredSince: null, restricted: false,
  };
}

function record(legacy, day, { eligibleDay = day, addedDay = null, reports = null }) {
  return {
    legacy, eligibleDay, addedDay, reports, checkedAt: null, developer: null, icon: null,
    ...evidence(day),
  };
}

// A truncated but still valid JSON object must not silently drop programs.
const checksum = state => createHash('sha256').update(JSON.stringify(state)).digest('hex');

export function serialize(state) {
  return JSON.stringify({ checksum: checksum(state), state }, null, 2) + '\n';
}

export function restore({ legacy, saved, initialized = false, now }) {
  if (legacy.version !== 2 || !Array.isArray(legacy.programs) || !legacy.programs.length) {
    throw Error('Invalid v2 catalog');
  }
  const day = dayOf(now);
  let state;
  if (saved === undefined) {
    if (initialized) throw Error('Catalog state disappeared after bootstrap');
    state = { version: 2, firstRotationEnd: day + 27, programs: {}, retryDay: {}, runDay: null, attempted: [] };
  } else {
    const file = JSON.parse(saved);
    state = file.state;
    if (![1, 2].includes(state?.version) || checksum(state) !== file.checksum ||
        !Object.keys(state.programs).length) throw Error('Invalid catalog state');
    if (state.version === 1) {
      // Older streaks provide neither a starting age nor a verified date.
      for (const row of Object.values(state.programs)) {
        delete row.missCount;
        Object.assign(row, evidence(day));
      }
      state.version = 2;
      state.followupsUsed = 0;
    }
  }
  // Also recover new admissions from a temporarily rolled-back v2 publisher.
  // Never interpret its omissions as evidence of a program ending.
  const seen = new Set();
  for (const [i, row] of legacy.programs.entries()) {
    const pkg = row.packageName;
    if (!SAFE_PACKAGE_RE.test(pkg) || seen.has(pkg) || row.hasBeta !== true || !row.appName) {
      throw Error('Invalid or duplicate catalog entry');
    }
    seen.add(pkg);
    const denial = state.deniedAt?.[pkg];
    if (row.source === 'APKMIRROR' && denial !== undefined && now - denial < REJECTED_TTL_MS) continue;
    state.programs[pkg] ??= record(row, day, { eligibleDay: day + i % 27 });
  }
  return state;
}

export function documents(state, { legacy, slim, now }) {
  const rows = Object.values(state.programs);
  if (!rows.length) throw Error('Refusing to publish an empty catalog');
  const v2 = buildCatalog(rows.map(row => row.legacy), { generatedAt: now });
  if (JSON.stringify(v2.programs) === JSON.stringify(legacy.programs)) v2.generatedAt = legacy.generatedAt;
  const programs = v2.programs.map(({ packageName, appName }) => {
    const { addedDay, reports, developer, verifiedDay } = state.programs[packageName];
    return [packageName, appName, null, addedDay, reports, developer, verifiedDay];
  });
  const v3 = { version: 3, generatedAt: now, columns: COLUMNS, programs };
  if (slim?.version === 3 && JSON.stringify(slim.columns) === JSON.stringify(COLUMNS) &&
      JSON.stringify(programs) === JSON.stringify(slim.programs)) v3.generatedAt = slim.generatedAt;
  return { legacy: v2, slim: v3 };
}

export function planRechecks(state, day, excluded, cap) {
  const today = state.runDay === day;
  const slots = cap - (today ? state.rollingUsed : 0);
  if (slots <= 0) return [];
  const lastAttempt = pkg => state.retryDay[pkg] ?? dayOf(state.programs[pkg].checkedAt ?? -DAY);
  const deferred = [];
  const weekly = [];
  const rotation = [];
  for (const [pkg, row] of Object.entries(state.programs)) {
    if (excluded.has(pkg)) continue;
    const last = lastAttempt(pkg);
    if (last >= day) continue;
    if (row.deferredSince !== null) deferred.push(pkg);
    else if (row.misses > 0) {
      if (day - last >= WEEK) weekly.push(pkg);
    } else if (row.eligibleDay <= day && (day >= state.firstRotationEnd || last === -1)) {
      rotation.push(pkg);
    }
  }
  const oldest = (a, b) => lastAttempt(a) - lastAttempt(b) || a.localeCompare(b);
  deferred.sort((a, b) => state.programs[a].deferredSince - state.programs[b].deferredSince || oldest(a, b));
  weekly.sort(oldest);
  rotation.sort(oldest);
  // A ceiling deferral is due tomorrow. Charge it against the weekly pool
  // first, then let ordinary checks use all remaining slots, including on reruns.
  const used = today ? state.followupsUsed : 0;
  const weeklySlots = Math.max(0, Math.floor(cap / 2) - used - deferred.length);
  return deferred.concat(weekly.slice(0, weeklySlots), rotation).slice(0, slots);
}

function observe(state, pkg, result, fresh, now, reports, candidates, { failed, suppressed, removalDays }) {
  const day = dayOf(now);
  const row = state.programs[pkg];
  if (result.kind === 'error') {
    if (row && !failed.has(pkg)) {
      state.retryDay[pkg] = day;
      // The next-night retry ran without a decision. Resume weekly checks.
      row.deferredSince = null;
    }
    // A feed can discover a new program, but cannot undo recent Play evidence.
    if (!row && fresh?.source === 'APKMIRROR' && state.deniedAt[pkg] === undefined &&
        !suppressed.has(pkg)) {
      state.programs[pkg] = record(fresh, day, { eligibleDay: day + 1, addedDay: day, reports: 0 });
    }
    if (result.error === 'restricted' && state.programs[pkg]) state.programs[pkg].restricted = true;
    return;
  }
  delete state.retryDay[pkg];
  if (result.kind === 'present') {
    delete state.deniedAt[pkg];
    const next = row ?? record(fresh, day, { addedDay: day, reports });
    next.legacy = row?.legacy.source === 'CROWD' || fresh.source === 'CROWD'
      ? crowdEntry(result) : fresh;
    next.checkedAt = now;
    next.developer = result.developer || next.developer;
    next.icon = result.icon || next.icon;
    Object.assign(next, evidence(day, day));
    state.programs[pkg] = next;
    return;
  }

  state.deniedAt[pkg] = now;
  if (!row || (row.checkedAt !== null && dayOf(row.checkedAt) >= day)) return;
  row.checkedAt = now;
  row.restricted = false;
  row.firstMissDay ??= day;
  row.misses++;
  row.missKind = result.kind;
  // Only a new, accepted negative can make an entry eligible for removal.
  if (row.misses >= 3 && day - row.confirmedDay >= removalDays) {
    row.deferredSince ??= day;
    candidates.push({ packageName: pkg, reason: result.kind, count: row.misses });
  } else {
    row.deferredSince = null;
  }
}

function applyRemovals(state, candidates, cap) {
  // Feed and seed checks run earlier, but deferred candidates get first claim.
  const waitingSince = row => state.programs[row.packageName].deferredSince;
  candidates.sort((a, b) => waitingSince(a) - waitingSince(b));
  const removed = candidates.slice(0, Math.max(0, cap - state.removedToday));
  for (const { packageName } of removed) delete state.programs[packageName];
  state.removedToday += removed.length;
  return removed;
}

function catalogStats(state, day) {
  const rows = Object.values(state.programs);
  const openMisses = { total: 0, noProgram: 0, missing: 0, oldestAgeDays: null, oldestMissAgeDays: null };
  let restricted = 0;
  for (const row of rows) {
    if (row.restricted) restricted++;
    if (!row.misses) continue;
    openMisses.total++;
    openMisses[row.missKind]++;
    openMisses.oldestAgeDays = Math.max(openMisses.oldestAgeDays ?? 0, day - row.confirmedDay);
    openMisses.oldestMissAgeDays = Math.max(openMisses.oldestMissAgeDays ?? 0, day - row.firstMissDay);
  }
  return { programs: rows.length, openMisses, restricted };
}

export function harvest(current, {
  now, verify, seeds = [], discovered = [], hints = [], rejected = [], errored = [],
  hintCap = 25, recheckCap = 150, removalCap = 10, removalDays,
}) {
  removalDays = validateRemovalDays(removalDays);
  for (const cap of [hintCap, recheckCap, removalCap]) {
    if (!Number.isSafeInteger(cap) || cap < 0) throw Error('Invalid check cap');
  }
  // Keep the caller's state intact until all batches and decisions are complete.
  const state = structuredClone(current);
  const day = dayOf(now);
  if (state.runDay !== day) {
    Object.assign(state, {
      runDay: day, attempted: [], hintsUsed: 0, rollingUsed: 0, followupsUsed: 0,
      removedToday: 0, controls: null, rotation: null, warnedOpenMisses: false,
    });
  }
  state.deniedAt ??= {};
  for (const { packageName, rejectedAt } of rejected) {
    state.deniedAt[packageName] = Math.max(state.deniedAt[packageName] ?? 0, rejectedAt);
  }
  for (const [pkg, time] of Object.entries(state.deniedAt)) {
    if (now - time >= REJECTED_TTL_MS) delete state.deniedAt[pkg];
  }

  const attempted = new Set(state.attempted);
  const feed = discovered.map(d => d.packageName);
  const primary = new Set([...seeds, ...feed]);
  const selection = selectHintsToVerify(hints, {
    catalogPackages: new Set(Object.keys(state.programs)), rejected, errored, now, attempted,
    cap: Math.max(0, hintCap - state.hintsUsed),
  });
  const counts = new Map(hints.map(h => [h.packageName, h.count]));
  const checks = planRechecks(state, day, new Set([...attempted, ...primary]), recheckCap);
  const { results, failed, suppressed, controls, summary } = checkBatches({
    verify, programs: state.programs, seeds: [...new Set(seeds)], feed, hints: selection.verify,
    checks, attempted, priorControls: state.controls, priorRotation: state.rotation,
  });
  state.rotation = summary.rotation;
  // Reuse the verdict after a push, unless the seed batch never returned.
  if (seeds.some(pkg => results.has(pkg) && !failed.has(pkg))) state.controls = controls;
  for (const pkg of results.keys()) if (!failed.has(pkg)) attempted.add(pkg);
  state.attempted = [...attempted];
  const evaluated = selection.verify.filter(pkg => !failed.has(pkg));
  const completed = checks.filter(pkg => !failed.has(pkg));
  const followups = completed.filter(pkg => state.programs[pkg].misses > 0);
  const weekly = followups.filter(pkg => state.programs[pkg].deferredSince === null).length;
  state.followupsUsed += followups.length;
  state.rollingUsed += completed.length;
  state.hintsUsed += evaluated.length;

  const split = partitionVerifyResults(evaluated, evaluated.map(pkg => results.get(pkg)));
  const fresh = new Map(mergeCatalogEntries(discovered, [...results.values()]).map(e => [e.packageName, e]));
  const crowd = split.confirmed.filter(r => !primary.has(r.packageName));
  for (const r of crowd) fresh.set(r.packageName, crowdEntry(r));
  const candidates = [];
  const policy = { failed, suppressed, removalDays };
  for (const [pkg, result] of results) {
    observe(state, pkg, result, fresh.get(pkg), now, counts.get(pkg) ?? 0, candidates, policy);
  }

  const removed = applyRemovals(state, candidates, removalCap);

  const confirmedPackages = hints.filter(h => results.get(h.packageName)?.kind === 'present')
    .map(h => h.packageName);
  const settled = [...confirmedPackages, ...split.rejected];
  // Suppressed negatives count as errors in the log only, never toward retirement.
  const actionableErrors = split.errored.filter(e => !suppressed.has(e.packageName));
  const stats = catalogStats(state, day);
  const warnOpenMisses = !state.warnedOpenMisses && stats.openMisses.total * 10 > stats.programs;
  if (warnOpenMisses) state.warnedOpenMisses = true;
  Object.assign(current, state);
  return {
    warnOpenMisses,
    consumed: settledForConsume({ ...selection, confirmedPackages, rejectedNow: split.rejected }),
    rejected: pruneRejected(updateRejected(rejected, split.rejected, now), now),
    errored: updateErrored(clearErrored(errored, settled), actionableErrors, now),
    queue: {
      pending: hints.length, selection, added: crowd.length, rejected: split.rejected.length,
      errors: split.errored, failed: selection.verify.length - evaluated.length,
    },
    removed, summary: {
      ...summary, ...stats, rolling: completed.length, weekly, removalDays,
      hints: evaluated.length, hintsAlreadyAttempted: selection.attemptedToday.length,
      removalCap, deferred: candidates.length - removed.length,
      removed: removed.length, removedToday: state.removedToday,
    },
  };
}
