import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { gzipSync } from 'node:zlib';
import { buildCatalog, buildCatalogEntry } from '../src/catalog.js';
import { restore, serialize, harvest, documents, planRechecks } from '../src/state.js';

const day = 86400000;
const pkg = 'org.test';
const entry = (packageName) => buildCatalogEntry({ packageName, appName: 'Name' });
const catalog = (names = [pkg]) => buildCatalog(names.map(entry), { generatedAt: 123 });
const boot = (names) => restore({ legacy: catalog(names), now: day });
const present = { kind: 'present', name: 'Updated', versionCode: 8, developer: 'Dev', icon: 'icon-url' };
const missing = { kind: 'missing', status: 404 };
const none = { kind: 'noProgram', name: 'App', restriction: 1 };
const run = (state, n, result, options = {}) => harvest(state, {
  now: n * day, seeds: [pkg], verify: names => result === null ? null :
    names.map(packageName => ({ packageName, ...result })), ...options,
});

test('one bootstrap only, corrupt or missing state aborts, legacy rollback additions survive', () => {
  const saved = serialize(boot());
  const load = (text, legacy = catalog()) => restore({ legacy, saved: text, initialized: true, now: day });
  assert.deepEqual(load(saved), boot());
  for (const bad of [undefined, '{', '{}', saved.replace('Name', 'Lost')]) {
    assert.throws(() => load(bad));
  }
  assert.throws(() => restore({ legacy: catalog([]), now: day }));
  assert.ok(load(saved, catalog([pkg, 'com.rollback'])).programs['com.rollback']);
});

test('real v2 preserves membership and timestamps, slim rows are smaller and free stays unknown', () => {
  const legacy = JSON.parse(readFileSync(new URL('../../catalog/catalog.json', import.meta.url)));
  const state = restore({ legacy, now: day });
  const first = documents(state, { legacy, now: day });
  assert.deepEqual(first.legacy, legacy);
  assert.deepEqual(first.slim.columns, ['packageName','name','free','addedDay','reports','developer','verifiedDay']);
  assert.deepEqual(first.slim.programs.map(row => row[0]), legacy.programs.map(p => p.packageName));
  assert.ok(first.slim.programs.every(row => row[2] === null && row.length === 7 && row[6] === null));
  assert.ok(gzipSync(JSON.stringify(first.slim)).length < gzipSync(JSON.stringify(legacy, null, 2)).length);
  assert.deepEqual(documents(state, { ...first, now: 3 * day }), first);
});

test('27 first cohorts, cap, exclusions, retry rotation and oldest first', () => {
  const names = Array.from({ length: 3973 }, (_, i) => 'org.app' + i);
  const state = boot(names);
  const seen = new Set();
  for (let n = 1; n <= 27; n++) {
    const plan = planRechecks(state, n, new Set(), 150);
    assert.ok(plan.length >= 147 && plan.length <= 150);
    assert.deepEqual(planRechecks(state, n, new Set([plan[0]]), 2), plan.slice(1, 3));
    for (const p of plan) {
      assert.ok(!seen.has(p));
      seen.add(p);
      state.programs[p].checkedAt = n * day;
    }
  }
  assert.equal(seen.size, names.length);
  const [a,b] = planRechecks(state, 28, new Set(), 2);
  assert.equal(state.programs[a].checkedAt, day);
  run(state, 28, { kind: 'error', error: 'slow' }, { seeds: [], recheckCap: 1 });
  assert.deepEqual(planRechecks(state, 29, new Set(), 1), [b]);
  assert.equal(state.programs[a].checkedAt, day);
});

test('bootstrap, v1 transition, rollback import and feed admission start at entry with no verification', () => {
  const prior = boot();
  assert.equal(prior.programs[pkg].confirmedDay, 1);
  assert.equal(prior.programs[pkg].verifiedDay, null);
  prior.version = 1;
  const old = prior.programs[pkg];
  delete old.confirmedDay;
  delete old.verifiedDay;
  delete old.misses;
  Object.assign(old, { missKind: 'missing', missCount: 2, checkedAt: day, reports: 5 });
  const state = restore({ legacy: catalog([pkg, 'org.import']), saved: serialize(prior), now: day * 105 });
  assert.equal(state.version, 2);
  assert.equal(state.programs[pkg].reports, 5);
  assert.equal(state.programs[pkg].missKind, null);
  run(state, 105, null, { discovered: [entry('org.fresh')] });
  for (const p of [pkg, 'org.import', 'org.fresh']) {
    assert.equal(state.programs[p].confirmedDay, 105);
    assert.equal(state.programs[p].verifiedDay, null);
    assert.equal(state.programs[p].misses, 0);
  }
  const reloaded = restore({ legacy: catalog(), saved: serialize(state), now: day * 200 });
  assert.equal(reloaded.programs[pkg].confirmedDay, 105);
});

test('verifiedDay alone refreshes slim content and leaves the exact v2 bytes unchanged', () => {
  const state = controlledBoot();
  const legacy = catalog([pkg, ...controls]);
  const bootDocs = documents(state, { legacy, now: day });
  assert.ok(bootDocs.slim.programs.every(row => row[6] === null));
  controlledRun(state, 2, present);
  const first = documents(state, { ...bootDocs, now: 2 * day });
  assert.ok(first.slim.programs.every(row => row[6] === 2));
  controlledRun(state, 3, present);
  const second = documents(state, { ...first, now: 3 * day });
  assert.equal(JSON.stringify(second.legacy, null, 2), JSON.stringify(first.legacy, null, 2));
  assert.equal(second.slim.generatedAt, 3 * day);
  assert.deepEqual(second.slim.programs, first.slim.programs.map(row => [...row.slice(0, 6), 3]));
  controlledRun(state, 4, none);
  const third = documents(state, { ...second, now: 4 * day });
  assert.equal(third.slim.programs.find(row => row[0] === pkg)[6], 3);
  assert.deepEqual(documents(state, { ...third, now: 10 * day }), third);
});

test('mixed misses count distinct UTC days across gaps, duplicate lines and a same-day reload', () => {
  const state = controlledBoot();
  controlledRun(state, 1, none);
  const saved = structuredClone(state.programs[pkg]);
  controlledRun(state, 2, null);
  controlledRun(state, 3, { kind: 'error', error: 'slow' });
  controlledRun(state, 4, none, { verify: () => [none, none].map(r => ({ ...r, packageName: pkg })) });
  assert.deepEqual(state.programs[pkg], saved);
  controlledRun(state, 65, missing, { discovered: [entry(pkg)] });
  const reloaded = restore({ legacy: catalog(), saved: serialize(state), now: day * 65 });
  controlledRun(reloaded, 65, none, { now: day * 66 - 1 });
  assert.equal(reloaded.programs[pkg].misses, 2);
  assert.equal(reloaded.programs[pkg].missKind, 'missing');
  const result = controlledRun(reloaded, 91, none);
  assert.deepEqual(result.removed, [{ packageName: pkg, reason: 'noProgram', count: 3 }]);
});

test('two negative days at the age boundary do not suffice, the third removes', () => {
  const state = controlledBoot();
  controlledRun(state, 90, none);
  assert.equal(controlledRun(state, 91, missing).removed.length, 0);
  assert.equal(state.programs[pkg].misses, 2);
  assert.equal(controlledRun(state, 92, missing).removed.length, 1);
});

test('a positive resets age and count, even three more negatives need another 90 days', () => {
  const state = controlledBoot();
  for (const n of [1, 8, 24]) controlledRun(state, n, missing);
  controlledRun(state, 50, present);
  assert.equal(state.programs[pkg].misses, 0);
  assert.equal(state.programs[pkg].confirmedDay, 50);
  for (const n of [51, 91, 139]) assert.equal(controlledRun(state, n, none).removed.length, 0);
  assert.equal(state.programs[pkg].misses, 3);
  assert.equal(controlledRun(state, 140, missing).removed.length, 1);
});

test('neither elapsed time nor errors, restrictions or failed controls remove an old open entry', () => {
  const state = controlledBoot();
  for (const n of [1, 8, 15]) controlledRun(state, n, none);
  const quiet = controlledBoot();
  for (let n = 91; n <= 280; n++) {
    const inconclusive = n % 2 ? { ...none, restriction: 2 } : { kind: 'error', status: 429 };
    assert.deepEqual(controlledRun(quiet, n, inconclusive).removed, []);
    const result = n % 3 ? controlledRun(state, n, inconclusive) : night(state, n, () => missing,
      { discovered: [entry(pkg)] });
    assert.deepEqual(result.removed, []);
  }
  assert.equal(quiet.programs[pkg].misses, 0);
  assert.equal(state.programs[pkg].misses, 3);
  assert.equal(state.programs[pkg].confirmedDay, 1);
  assert.equal(controlledRun(state, 281, missing).removed.length, 1);
});

test('hints and rotation have separate slots, no second check or admission on replay', () => {
  const state = boot();
  const calls = [];
  const hints = ['org.new','org.wait'].map(packageName => ({ packageName, count: 4, firstSeen: 1 }));
  const options = { seeds: [], hints, hintCap: 1, recheckCap: 1,
    verify: names => names.map(packageName => {
      calls.push(packageName);
      return { packageName, ...present };
    }) };
  const result = run(state, 1, present, options);
  assert.deepEqual(calls.sort(), ['org.new', pkg]);
  assert.deepEqual(result.consumed, ['org.new']);
  assert.equal(state.programs['org.new'].icon, present.icon);
  run(state, 2, present, { ...options, seeds: ['org.new'], discovered: [entry('org.new')] });
  assert.equal(calls.filter(p => p === 'org.new').length, 2);
  const docs = documents(state, { legacy: catalog(), now: 2 * day });
  assert.deepEqual(docs.slim.programs[0], ['org.new', 'Updated', null, 1, 4, 'Dev', 2]);
  assert.equal(docs.legacy.programs[0].source, 'CROWD');
  assert.ok(!JSON.stringify(docs).includes('icon-url'));
  assert.ok(!JSON.stringify(docs.slim).includes('versionCode'));
});

test('failed batch leaves hints pending and cooldown untouched, no program rejects only new hints', () => {
  const options = { hints: [{ packageName: 'org.new', count: 5, firstSeen: 1 }] };
  const state = controlledBoot();
  const failed = controlledRun(state, 1, null, options);
  assert.deepEqual([failed.consumed, failed.rejected, failed.errored], [[], [], []]);
  const later = controlledRun(state, 2, none, options);
  assert.deepEqual(later.rejected, [{ packageName: 'org.new', rejectedAt: 2 * day }]);
  assert.deepEqual(later.consumed, ['org.new']);
  assert.ok(state.programs[pkg]);
});

test('a same-day rerun after Git push shares both daily caps and keeps admissions settled', () => {
  const hints = ['org.first', 'org.second'].map(packageName => ({ packageName, count: 1 }));
  const state = boot([pkg, 'com.other']);
  const options = { seeds: [], hints, hintCap: 1, recheckCap: 1 };
  const initial = run(state, 30, present, options);
  assert.equal(initial.summary.attempted, 2);
  const loaded = restore({ legacy: documents(state, { legacy: catalog(), now: 30 * day }).legacy,
    saved: serialize(state), now: 30 * day });
  const rerun = run(loaded, 30, present, options);
  assert.equal(rerun.summary.attempted, 0);
  assert.deepEqual(rerun.consumed, ['org.first']);
  assert.ok(!loaded.programs['org.second']);
  assert.equal(run(loaded, 31, present, options).summary.attempted, 2);
});

test('a negative on a seed shared with a hint and a feed is observed once', () => {
  const state = controlledBoot();
  const calls = [];
  const result = controlledRun(state, 1, none, { seeds: ['com.new'], discovered: [entry('com.new')],
    hints: [{ packageName: 'com.new', count: 2 }],
    verify: names => names.map(packageName => {
      calls.push(packageName);
      return { packageName, ...none };
    }) });
  assert.equal(calls.filter(p => p === 'com.new').length, 1);
  assert.equal(state.programs['com.new'], undefined);
  assert.deepEqual(result.consumed, ['com.new']);
  assert.deepEqual(result.rejected, [{ packageName: 'com.new', rejectedAt: day }]);
});

test('invalid caps cannot accidentally request the entire catalog', () => {
  for (const recheckCap of [-1, 0.1, NaN, Infinity]) {
    assert.throws(() => run(boot(), 1, present, { recheckCap }));
    assert.throws(() => run(boot(), 1, present, { removalCap: recheckCap }));
  }
});

const controls = Array.from({ length: 10 }, (_, i) => 'org.control' + i);
function controlledBoot(names = [pkg]) {
  const state = boot([...names, ...controls]);
  for (const key of controls) state.programs[key].legacy.source = 'GPLAYAPI';
  if (state.programs[pkg]) state.programs[pkg].eligibleDay = 1;
  return state;
}

// Check one target alongside a healthy control group.
function controlledRun(state, n, result, options = {}) {
  const verify = options.verify ?? (names => names.map(packageName => ({ packageName, ...result })));
  return run(state, n, result, {
    ...options, seeds: [...controls, ...(options.seeds ?? [pkg])],
    verify(names) {
      if (result === null) return null;
      const positive = names.filter(p => controls.includes(p)).map(packageName => ({ packageName, ...present }));
      return positive.concat(verify(names.filter(p => !controls.includes(p))));
    },
  });
}

function night(state, n, answer, options = {}) {
  return harvest(state, {
    now: n * day, seeds: controls,
    verify: names => names.map(packageName => ({ packageName, ...answer(packageName) })),
    ...options,
  });
}

const cohort = Array.from({ length: 405 }, (_, i) => 'org.app' + i);
for (const miss of [none, missing]) {
  for (const pattern of ['intermittent', 'continuous']) {
    test(pattern + ' systematic ' + miss.kind + ' never erodes 415 rows over 70 nights', () => {
      const state = controlledBoot(cohort);
      const failures = [];
      for (let n = 1; n <= 70; n++) {
        const bad = pattern === 'continuous' || n === 1 || n === 28 || n === 55;
        const { summary, removed } = night(state, n, () => bad ? miss : present, { recheckCap: 15 });
        assert.deepEqual(removed, []);
        if (bad) failures.push(summary);
      }
      assert.equal(Object.keys(state.programs).length, 415);
      assert.ok(failures.every(s => s.controls.passed === false && s.suppressedNegatives >= 10));
    });
  }
}

test('controls run first, require coverage and suppress hint and feed negatives too', () => {
  for (const confirmed of [0, 7, 8]) {
    const state = controlledBoot();
    const groups = [];
    const result = night(state, 1, () => none, {
      discovered: [entry('org.feed')], hints: [{ packageName: 'org.hint', count: 1 }],
      verify(names) {
        groups.push(names);
        return names.map(packageName => ({ packageName, ...(controls.includes(packageName)
          ? controls.indexOf(packageName) < confirmed ? present : { kind: 'error', error: 'HTTP 401' }
          : none) }));
      },
    });
    assert.deepEqual(groups[0], controls);
    assert.equal(result.summary.controls.passed, confirmed === 8);
    assert.equal(state.programs[pkg].misses, confirmed === 8 ? 1 : 0);
    assert.equal(result.rejected.length, confirmed === 8 ? 1 : 0);
    if (confirmed < 8) {
      assert.equal(result.summary.suppressedNegatives, 3);
      assert.deepEqual(result.errored, []);
      assert.deepEqual(result.consumed, []);
    }
  }
  const sparse = night(controlledBoot(), 1, () => present, { seeds: controls.slice(0, 4) });
  assert.equal(sparse.summary.controls.passed, false);
});

test('an ended control can age out while candidate seeds do not dilute controls', () => {
  const state = controlledBoot();
  for (const n of [1, 2, 90, 91, 92]) {
    const r = night(state, n, p => controls.slice(1).includes(p) ? present : none,
      { seeds: controls.concat(['org.x','org.y','org.z']), recheckCap: 0 });
    assert.equal(r.summary.controls.passed, true);
    assert.equal(r.summary.controls.expected, n === 92 ? 9 : 10);
    assert.equal(r.removed.length, n === 91 ? 1 : 0);
  }
  assert.ok(!state.programs[controls[0]]);
});

test('the real catalog survives 89 all-negative nights with healthy controls', () => {
  const legacy = JSON.parse(readFileSync(new URL('../../catalog/catalog.json', import.meta.url)));
  const seeds = JSON.parse(readFileSync(new URL('../seed-packages.json', import.meta.url))).packages;
  const state = restore({ legacy, now: day });
  for (let n = 1; n <= 89; n++) {
    const result = night(state, n, p => seeds.includes(p) && state.programs[p] ? present : none, { seeds });
    assert.ok(result.summary.controls.passed);
    assert.equal(result.summary.rotation.negativeShare, 1);
    assert.deepEqual(result.removed, []);
    assert.equal(result.summary.programs, legacy.programs.length);
  }
  // Also exercise the age boundary without relying on the share guard.
  const small = controlledBoot();
  for (let n = 1; n <= 90; n++) assert.deepEqual(controlledRun(small, n, none).removed, []);
  assert.equal(small.programs[pkg].misses, 90);
  assert.equal(controlledRun(small, 91, none).removed.length, 1);
});

test('weekly checks wait seven UTC days after attempts, including errors, then lead rotation', () => {
  const state = controlledBoot(cohort);
  const target = planRechecks(state, 1, new Set(controls), 1)[0];
  const options = { recheckCap: 2 };
  night(state, 1, p => p === target ? none : present, options);
  for (const n of [2, 7, 9, 14]) {
    assert.ok(!planRechecks(state, n, new Set(controls), 2).includes(target));
    if (n === 7) {
      assert.equal(planRechecks(state, 8, new Set(controls), 2)[0], target);
      night(state, 8, p => p === target ? { kind: 'error', status: 429 } : present, options);
    }
  }
  assert.equal(planRechecks(state, 15, new Set(controls), 2)[0], target);
  assert.equal(planRechecks(state, 15, new Set(controls), 1).includes(target), false);
  night(state, 15, () => present, options);
  assert.equal(state.programs[target].misses, 0);
});

test('odd daily caps round weekly slots down across retries and failed batches spend nothing', () => {
  const names = cohort.slice(0, 8);
  const state = controlledBoot(names);
  night(state, 1, p => controls.includes(p) ? present : missing,
    { discovered: names.map(entry), recheckCap: 0 });
  const opts = { recheckCap: 5 };
  assert.equal(night(state, 8, () => present, { ...opts, verify: () => null }).summary.rolling, 0);
  const check = () => night(state, 8, () => present, opts).summary;
  assert.equal(check().weekly, 2);
  assert.equal(check().rolling, 0);
  assert.equal(state.rollingUsed, 2);
  assert.equal(night(state, 9, () => present, opts).summary.weekly, 2);
});

for (const [percent, nights] of [[5, 31], [20, 43]]) {
  test('a 3973-row rotation completes in ' + nights + ' nights with ' + percent + '% open', () => {
    const seeds = Array.from({ length: 24 }, (_, i) => 'org.seed' + i);
    const names = Array.from({ length: 3973 - seeds.length }, (_, i) => 'org.row' + i);
    const state = boot([...seeds, ...names]);
    for (const p of seeds) state.programs[p].legacy.source = 'GPLAYAPI';
    const open = new Set(names.slice(0, Math.round(3973 * percent / 100)));
    // A steady-state population, with last checks spread over seven days.
    let i = 0;
    for (const p of open) {
      const last = 21 + i++ % 7;
      Object.assign(state.programs[p], {
        missKind: 'noProgram', misses: 1, checkedAt: last * day, firstMissDay: last,
      });
    }
    const visited = new Set();
    for (let n = 28; n < 28 + nights; n++) {
      let weekly = 0;
      const { summary } = night(state, n, p => {
        visited.add(p);
        if (!open.has(p)) return present;
        weekly++;
        return none;
      }, { seeds });
      assert.equal(summary.weekly, weekly);
      assert.ok(weekly <= 75);
      assert.equal(summary.rolling, 150);
      assert.equal(visited.size === 3973, n === 27 + nights);
    }
  });
}

test('the default daily cap defers confirmed misses across retries and a positive saves one', () => {
  const targets = cohort.slice(0, 12);
  const state = controlledBoot(targets);
  const negative = p => controls.includes(p) ? present : none;
  const check = (n, names) => night(state, n, negative, { discovered: names.map(entry), recheckCap: 0 });
  check(1, targets);
  check(50, targets);
  const first = check(91, targets.slice(0, 11));
  assert.equal(first.removed.length, 10);
  assert.equal(first.summary.deferred, 1);
  const retry = check(91, targets.slice(11));
  assert.equal(retry.summary.removedToday, 10);
  assert.equal(retry.summary.deferred, 1);
  const pending = targets.filter(p => state.programs[p]);
  assert.equal(pending.length, 2);
  for (const p of pending) assert.equal(state.programs[p].misses, 3);
  const next = night(state, 92, p => p === pending[0] ? none : present, { recheckCap: 2 });
  assert.deepEqual(next.removed, [{ packageName: pending[0], reason: 'noProgram', count: 4 }]);
  assert.equal(state.programs[pending[1]].missKind, null);
  assert.equal(next.summary.deferred, 0);
});

test('deferred removals lead newer misses and zero pauses removal without losing evidence', () => {
  const state = controlledBoot(['org.a', 'org.z']);
  const negative = p => controls.includes(p) ? present : none;
  const both = ['org.a','org.z'].map(entry);
  for (const n of [1, 50]) night(state, n, negative, { discovered: both });
  const held = night(state, 91, negative, { discovered: [entry('org.z')], recheckCap: 0, removalCap: 0 });
  assert.equal(held.summary.deferred, 1);
  assert.equal(held.removed.length, 0);
  assert.deepEqual(planRechecks(state, 92, new Set(controls), 1), ['org.z']);
  const next = night(state, 92, negative, { removalCap: 1, discovered: [entry('org.a')] });
  assert.equal(next.removed[0].packageName, 'org.z');
  assert.equal(next.summary.deferred, 1);
});

test('400 rows with 10% ended drain across successful nights under the default cap', () => {
  const names = Array.from({ length: 390 }, (_, i) => 'org.app' + String(i).padStart(3, '0'));
  const ended = new Set(names.filter((_, i) => i % 10 === 0 || i === 389));
  assert.equal(ended.size, 40);
  for (const start of [1, 28]) {
    let state = controlledBoot(names);
    let legacy = catalog([...names, ...controls]);
    const removed = [];
    for (let n = start; n < start + 120; n++) {
      const result = night(state, n, p => ended.has(p) ? none : present);
      assert.ok(result.removed.length <= 10);
      removed.push(...result.removed.map(r => r.packageName));
      if (n < 91) assert.equal(result.removed.length, 0);
      const docs = documents(state, { legacy, now: n * day });
      legacy = docs.legacy;
      assert.equal(docs.slim.programs.length, legacy.programs.length);
      state = restore({ legacy, saved: serialize(state), initialized: true, now: (n + 1) * day });
    }
    assert.deepEqual(removed.sort(), [...ended].sort());
    assert.equal(legacy.programs.length, 360);
  }
});

test('rotation guard uses conclusive checks only, suppresses all sources and sticks for the day', () => {
  const targets = cohort.slice(0, 20);
  for (const negatives of [8, 9]) {
    const state = controlledBoot(targets);
    const rotation = planRechecks(state, 30, new Set(controls), 20);
    const affected = new Set([...rotation.slice(0, negatives), 'org.hint', 'org.feed', controls[0]]);
    const result = night(state, 30, p => affected.has(p) ? (p === rotation[0] ? missing : none) :
      rotation.slice(12).includes(p) ? { kind: 'error', status: 429 } : present, {
      discovered: [entry('org.feed')], hints: [{ packageName: 'org.hint', count: 1 }],
    });
    const blocked = negatives > 8;
    assert.equal(result.summary.controls.passed, true);
    assert.deepEqual(result.summary.rotation, { negatives, conclusive: 12, negativeShare: negatives / 12, suppressed: blocked });
    assert.equal(result.summary.suppressedNegatives, blocked ? 12 : 0);
    assert.equal(state.programs[rotation[0]].misses, blocked ? 0 : 1);
    assert.equal(state.programs[controls[0]].misses, blocked ? 0 : 1);
    assert.equal(state.programs[rotation[9]].checkedAt, 30 * day);
    assert.equal(result.rejected.length, blocked ? 0 : 1);
    if (blocked) {
      assert.deepEqual(state.deniedAt, {});
      assert.ok(!state.programs['org.feed']);
      assert.deepEqual(result.errored, []);
      assert.deepEqual(result.consumed, []);
      const retry = night(state, 30, () => none, { hints: [{ packageName: 'org.retry', count: 2 }] });
      assert.equal(retry.summary.suppressedNegatives, 1);
      assert.deepEqual(retry.consumed, []);
      assert.equal(night(state, 31, () => present).summary.rotation.suppressed, false);
    }
  }
});

test('null and empty batches spend no checks or caps and can run again that day', () => {
  for (const failed of [null, []]) {
    const state = controlledBoot();
    const options = { hintCap: 1, recheckCap: 1, hints: [{ packageName: 'org.hint', count: 3 }] };
    const result = night(state, 1, () => present, { ...options, verify: () => failed });
    assert.deepEqual([state.hintsUsed, state.rollingUsed, state.attempted, state.retryDay], [0, 0, [], {}]);
    assert.deepEqual(result.errored, []);
    assert.equal(result.summary.packagesInFailedBatches, 12);
    const retry = night(state, 1, () => present, options);
    assert.equal(retry.summary.attempted, 12);
    assert.equal(state.programs[pkg].checkedAt, day);
    assert.deepEqual(retry.consumed, ['org.hint']);
  }
});

test('same-day hint retry skips earlier errors before the cap and reuses the control verdict', () => {
  const state = controlledBoot();
  const hints = ['org.first', 'org.next'].map(packageName => ({ packageName, count: 1 }));
  const r = night(state, 1, p => p === 'org.first' ? { kind: 'error', error: 'HTTP 429' } : present,
    { hints: hints.slice(0, 1), hintCap: 2 });
  const result = night(state, 1, () => none, { hints, hintCap: 2, errored: r.errored });
  assert.deepEqual(result.consumed, ['org.next']);
  assert.equal(result.summary.attempted, 1);
  assert.equal(result.summary.controls.passed, true);
  assert.equal(state.hintsUsed, 2);
});

test('a recent Play denial blocks a feed-only fallback until expiry or a positive', () => {
  for (const miss of [none, missing]) {
    const state = controlledBoot();
    const options = { discovered: [entry('org.denied')] };
    night(state, 1, p => p === 'org.denied' ? miss : present, options);
    night(state, 2, () => ({ kind: 'error', error: 'timeout' }), options);
    assert.equal(state.programs['org.denied'], undefined);
    const later = structuredClone(state);
    night(later, 31, () => ({ kind: 'error', error: 'timeout' }), options);
    assert.equal(later.programs['org.denied'].legacy.source, 'APKMIRROR');
    night(state, 3, () => present, options);
    assert.equal(state.programs['org.denied'].legacy.source, 'GPLAYAPI');
  }
});

test('a rollback sighting cannot overwrite a recent negative or hide a later Play confirmation', () => {
  const state = controlledBoot();
  const options = { discovered: [entry('org.denied')] };
  night(state, 1, p => p === 'org.denied' ? none : present, options);
  const legacy = catalog(['org.denied']);
  const reload = () => restore({ legacy, saved: serialize(state), now: day * 2 });
  assert.equal(reload().programs['org.denied'], undefined);
  legacy.programs[0].source = 'GPLAYAPI';
  assert.equal(reload().programs['org.denied'].legacy.source, 'GPLAYAPI');
});

test('positive share is tested separately from conclusive coverage and persists across reruns', () => {
  for (const positives of [7, 8]) {
    const state = controlledBoot();
    const r = night(state, 1, p => controls.slice(0, positives).includes(p) ? present : none);
    assert.equal(r.summary.controls.passed, positives === 8);
    const next = night(state, 1, () => missing, { hints: [{ packageName: 'org.new', count: 1 }] });
    assert.equal(next.summary.suppressedNegatives, positives === 8 ? 0 : 1);
    assert.equal(next.errored.length, positives === 8 ? 1 : 0);
  }
});

test('70 nights of restricted rechecks cannot erode the catalog even below the share guard', () => {
  const names = cohort.slice(0, 125);
  const state = controlledBoot(names);
  const checked = new Set();
  for (let n = 1; n <= 70; n++) {
    const { removed, summary } = night(state, n, p => {
      if (controls.includes(p)) return present;
      checked.add(p);
      return { ...none, restriction: 2 };
    }, { recheckCap: 5 });
    assert.ok(summary.controls.passed);
    assert.ok(summary.rolling > 0 && summary.rolling <= 5);
    assert.deepEqual(summary.rotation, { negatives: 0, conclusive: 0, negativeShare: null, suppressed: false });
    assert.equal(summary.recheckResults.restricted, summary.rolling);
    assert.deepEqual(removed, []);
  }
  assert.equal(checked.size, names.length);
  assert.deepEqual(state.deniedAt, {});
  for (const p of names) {
    assert.equal(state.programs[p].misses, 0);
    assert.equal(state.programs[p].checkedAt, null);
  }
});

test('missing, unknown and nonnumeric restrictions cannot corroborate or renew a real miss', () => {
  for (const restriction of [undefined, null, true, '1', 0, -1, 2, 7, 12345]) {
    const state = controlledBoot();
    controlledRun(state, 1, none);
    const before = structuredClone(state.programs[pkg]);
    const result = controlledRun(state, 2, { ...none, restriction });
    assert.equal(result.summary.seedResults.restricted, 1);
    assert.deepEqual(result.removed, []);
    assert.deepEqual(state.programs[pkg], { ...before, restricted: true });
    assert.equal(state.deniedAt[pkg], day);
    controlledRun(state, 3, none);
    assert.equal(state.programs[pkg].misses, 2);
    assert.equal(state.programs[pkg].restricted, false);
    controlledRun(state, 4, { ...present, restriction });
    assert.equal(state.programs[pkg].missKind, null);
    assert.equal(state.deniedAt[pkg], undefined);
  }
});

test('a restricted hint follows ordinary error retries and cooldown without rejection or admission', () => {
  const state = controlledBoot();
  const hints = [{ packageName: 'org.hint', count: 3 }];
  let errored = [];
  for (const n of [1, 2, 3, 4]) {
    const result = night(state, n, p => p === 'org.hint' ? { ...none, restriction: 7 } : present,
      { hints, errored });
    assert.equal(result.summary.hintResults.restricted, n === 4 ? 0 : 1);
    assert.deepEqual(result.rejected, []);
    assert.deepEqual(result.consumed, []);
    assert.equal(state.programs['org.hint'], undefined);
    assert.equal(state.deniedAt['org.hint'], undefined);
    errored = result.errored;
    assert.deepEqual(errored, [{ packageName: 'org.hint', attempts: Math.min(n, 3),
      lastError: 'restricted', lastErrorAt: Math.min(n, 3) * day }]);
  }
  const recovered = night(state, 33, () => ({ ...present, restriction: 7 }), { hints, errored });
  assert.deepEqual(recovered.consumed, ['org.hint']);
  assert.deepEqual(recovered.errored, []);
  assert.equal(state.programs['org.hint'].reports, 3);
});
