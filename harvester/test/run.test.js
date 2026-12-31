import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { restore, harvest, serialize } from '../src/state.js';
import { main, enrichViaGplay } from '../src/run.js';

const workflow = readFileSync(new URL('../../.github/workflows/harvest.yml', import.meta.url), 'utf8');
test('queued runs check out current main and guard state loss even if both outputs disappeared', () => {
  assert.match(workflow, /uses: actions\/checkout@\S+\s+with:\s+(?:#[^\n]+\s+)*ref: main\s+(?:#[^\n]+\s+)*fetch-depth: 0/);
  assert.match(workflow, /previous=\$\(git log -1 --format=%H -- catalog\/state\.json\)\s+if \[ -n "\$previous" \]; then export CATALOG_INITIALIZED=1; fi\s+node harvester\/src\/harvest-cli\.js/);
  const pkg = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'));
  assert.equal(pkg.scripts.harvest, 'node src/harvest-cli.js');
  const cli = readFileSync(new URL('../src/harvest-cli.js', import.meta.url), 'utf8');
  assert.match(cli, /await main\(\)/);
});

const day = 86400000;
const seeds = Array.from({ length: 10 }, (_, i) => 'org.seed' + i);
const targets = Array.from({ length: 12 }, (_, i) => 'org.target' + i);
const legacy = { version: 2, generatedAt: 1, programs: [...seeds, ...targets].sort().map(packageName =>
  ({ packageName, appName: 'App', source: 'GPLAYAPI', hasBeta: true })) };
const present = { kind: 'present', name: 'App' };
const miss = { kind: 'noProgram', name: 'App', restriction: 1 };
const answer = fn => names => names.map(packageName => ({ packageName, ...fn(packageName) }));

function fixture() {
  const files = new Map([
    ['catalog.json', JSON.stringify(legacy)],
    ['seed-packages.json', JSON.stringify({ packages: seeds })],
    ['hints-consume-pending.json', '{"packages":["org.stale"]}'],
  ]);
  const writes = [], logs = [];
  const key = url => url.pathname.split('/').pop();
  const run = options => main({
    now: day, env: { HINTS_URL: 'https://worker.invalid/hints', HINTS_TOKEN: 'private' },
    discover: async () => [], verify: answer(() => present),
    fetchImpl: async () => Response.json({ hints: [] }),
    read(url) {
      if (!files.has(key(url))) throw Object.assign(Error('missing'), { code: 'ENOENT' });
      return files.get(key(url));
    },
    write(url, value) { writes.push(key(url)); files.set(key(url), value); },
    log: line => logs.push(line),
    ...options,
  });
  return { run, files, writes, logs };
}

test('main aborts on either initialization marker before discovery or writes', async () => {
  for (const history of [true, false]) {
    const { run, files, writes } = fixture();
    if (!history) files.set('catalog-v3.json', '{"version":3}');
    await assert.rejects(run({ env: { CATALOG_INITIALIZED: history ? '1' : '' },
      discover: () => assert.fail('discovery started') }), /disappeared/);
    assert.deepEqual(writes, []);
  }
});

test('main bootstraps all six files and clears pending consumption on listing failure', async () => {
  const { run, files, writes, logs } = fixture();
  await run({ fetchImpl: async () => { throw Error('private token'); }, verify: answer(() => miss) });
  assert.deepEqual(writes.sort(), ['catalog-v3.json','catalog.json','hints-consume-pending.json',
    'hints-errored.json','hints-rejected.json','state.json']);
  assert.deepEqual(JSON.parse(files.get('catalog.json')), legacy);
  assert.deepEqual(JSON.parse(files.get('hints-consume-pending.json')), { packages: [] });
  assert.equal(JSON.parse(files.get('catalog-v3.json')).programs.length, legacy.programs.length);
  assert.ok(restore({ saved: files.get('state.json'), legacy, initialized: true, now: day }));
  assert.ok(logs.some(s => s.startsWith('::warning::') && /controls/i.test(s)));
  assert.ok(logs.some(s => s.includes('hints fetch failed')));
  assert.ok(!logs.includes('Hints: none pending.'));
  assert.ok(!logs.join('').includes('private'));
  const summary = JSON.parse(logs.find(s => s.startsWith('Harvest ')).slice(8));
  assert.equal(summary.controls.passed, false);
  assert.ok(summary.suppressedNegatives >= seeds.length);
});

test('main reports hint queue and separate safe status and exception counts', async () => {
  const { run, logs, files } = fixture();
  files.set('state.json', serialize(restore({ legacy, now: day })));
  const hints = ['org.ok','org.none','org.auth','org.bad','org.ex','org.wait'].map(packageName =>
    ({ packageName, count: 1 }));
  await run({
    now: day * 30, env: { HINTS_URL: 'https://worker.invalid/hints', HINTS_TOKEN: 'private', GPLAY_HINTS_CAP: '5' },
    fetchImpl: async () => Response.json({ hints }),
    verify: answer(p => {
      if (p === 'org.none') return miss;
      if (p === 'org.auth') return { kind: 'error', error: 'HTTP 401' };
      if (p === 'org.bad') return { kind: 'error', error: 'invalid details' };
      if (p === 'org.ex') return { kind: 'error', error: 'IOException: private user@example.invalid' };
      if (targets.includes(p)) return { kind: 'error', error: 'HTTP 429' };
      return present;
    }),
  });
  assert.ok(logs.includes('Hints: 6 pending; verifying 5 (in catalog 0, cooling 0, retired 0, error-cooldown 0, over cap 1).'));
  assert.ok(logs.includes('  hint org.auth: HTTP 401'));
  assert.ok(logs.includes('  hint org.ex: IOException'));
  assert.ok(logs.includes('Hints verified: 1 added as CROWD, 1 rejected, 3 errored (stay pending).'));
  const summary = JSON.parse(logs.find(s => s.startsWith('Harvest ')).slice(8));
  assert.deepEqual(summary.hintResults.errors, { 'HTTP 401': 1, 'invalid details': 1, IOException: 1 });
  assert.equal(summary.hintResults.present, 1);
  assert.equal(summary.hintResults.noProgram, 1);
  assert.equal(summary.hintResults.error, 3);
  assert.deepEqual(summary.recheckResults.errors, { 'HTTP 429': summary.rolling });
  assert.ok(summary.rolling > 0);
  assert.equal(summary.hintResults.missing, 0);
  assert.doesNotMatch(logs.join('') + files.get('hints-errored.json'), /private|@example/);
});

test('workflow passes the per-run removal cap and defaults to ten on schedule', () => {
  assert.match(workflow, /workflow_dispatch:\s+inputs:\s+removal_cap:/);
  assert.match(workflow, /GPLAY_REMOVAL_CAP: \$\{\{ inputs\.removal_cap \|\| '10' \}\}/);
});

test('main applies the environment cap, warns and still writes both catalogs and settlement', async () => {
  const { run, files, writes, logs } = fixture();
  const state = restore({ legacy, now: day });
  const discovered = legacy.programs.filter(p => targets.includes(p.packageName));
  const verify = answer(p => targets.includes(p) ? miss : present);
  harvest(state, { now: day, seeds, discovered, verify });
  harvest(state, { now: 2 * day, seeds, discovered, verify });
  files.set('state.json', serialize(state));
  await run({ now: day * 3, verify, discover: async () => discovered,
    env: { HINTS_URL: 'https://worker.invalid/hints', HINTS_TOKEN: 'private', GPLAY_REMOVAL_CAP: '3', GPLAY_REMOVAL_DAYS: '2' },
    fetchImpl: async () => Response.json({ hints: [{ packageName: 'org.new', count: 2 }] }),
  });
  assert.equal(writes.length, 6);
  assert.deepEqual(JSON.parse(files.get('hints-consume-pending.json')).packages, ['org.new']);
  const rows = JSON.parse(files.get('catalog.json')).programs;
  assert.equal(rows.length, legacy.programs.length - 3 + 1);
  assert.deepEqual(JSON.parse(files.get('catalog-v3.json')).programs.map(r => r[0]), rows.map(p => p.packageName));
  const removals = logs.filter(s => s.startsWith('Removed ')).map(s => JSON.parse(s.slice(8)).packageName);
  assert.deepEqual(removals.sort(), targets.filter(t => !rows.some(p => p.packageName === t)).sort());
  assert.ok(logs.some(s => /^::warning::.*deferred 9/i.test(s)));
  const summary = JSON.parse(logs.find(s => s.startsWith('Harvest ')).slice(8));
  assert.deepEqual([summary.removalCap, summary.removedToday, summary.deferred], [3, 3, 9]);
});

test('a rotation spike warns and suppresses pending removals despite healthy controls', async () => {
  const { run, files, writes, logs } = fixture();
  const state = restore({ legacy, now: day });
  for (const n of [29, 45]) {
    harvest(state, { now: n * day, seeds, verify: answer(p => p === targets[0] ? miss : present) });
  }
  files.set('state.json', serialize(state));
  await run({ now: 91 * day, verify: answer(p => targets.includes(p) ? miss : present) });
  assert.equal(writes.length, 6);
  assert.equal(JSON.parse(files.get('catalog.json')).programs.length, legacy.programs.length);
  assert.equal(JSON.parse(files.get('state.json')).state.programs[targets[0]].misses, 2);
  const summary = JSON.parse(logs.find(s => s.startsWith('Harvest ')).slice(8));
  assert.equal(summary.rotation.negativeShare, 1);
  assert.equal(summary.rotation.negatives, targets.length);
  assert.equal(summary.openMisses.total, 1);
  assert.ok(logs.some(s => /^::warning::.*rotation/i.test(s)));
  assert.ok(!logs.some(s => s.startsWith('Removed ')));
});

test('a passing group still warns by name on negative and inconclusive controls only', async () => {
  const { run, logs, files } = fixture();
  files.set('seed-packages.json', JSON.stringify({ packages: seeds.concat('org.candidate') }));
  await run({ verify: answer(p => p === seeds[0] ? miss : p === seeds[1] ?
    { kind: 'error', status: 401 } : p === 'org.candidate' ? miss : present) });
  const summary = JSON.parse(logs.find(s => s.startsWith('Harvest ')).slice(8));
  assert.equal(summary.controls.passed, true);
  const warnings = logs.filter(s => s.startsWith('::warning::')).join(' ');
  for (const pkg of seeds.slice(0, 2)) assert.ok(warnings.includes(pkg));
  assert.doesNotMatch(warnings, /org\.seed2|org\.candidate/);
});

test('failed bridge logs exit and a bounded redacted stderr tail without spending the batch', () => {
  const logs = [];
  let stdio;
  const result = enrichViaGplay(targets, {
    env: { GPLAY_ENABLED: '1' }, log: line => logs.push(line),
    exec(command, options) {
      stdio = options.stdio;
      const stderr = [
        'discard this head', 'noise '.repeat(400), 'sign-in expired for alice+dev@example.invalid',
        'AAS_TOKEN=secretShort', 'Authorization: Bearer abc.xyz', '{"access_token":"sensitive"}',
        'oauth2_4/abcdefghijklmno==', 'ya29.secretpart', 'zM2wVq73RAc-5Qft8_Lk4r4ab',
        '::warning::build failure', 'missing artifact gplayapi.jar',
      ].join('\n');
      throw Object.assign(Error('command including private-data'), { status: 17, stderr, stdout: 'private-output' });
    },
  });
  assert.deepEqual(stdio, ['ignore', 'pipe', 'pipe']);
  assert.equal(result, null);
  const text = logs.join(' ');
  assert.match(text, /exit 17/);
  assert.match(text, /missing artifact/);
  assert.match(text, /sign-in expired/);
  assert.doesNotMatch(text, /discard|alice|@|secret|abc\.xyz|sensitive|abcdefgh|zM2w|private|[\r\n]|::warning::/i);
  assert.ok(text.length < 700);
});

test('bridge diagnostics keep the cause before Gradle advice and handle a missing process', () => {
  for (const [failure, expected] of [
    [{ status: 1, stderr: Buffer.from('Compilation failed\n* Try:\n' + 'Run with --info\n'.repeat(60)) }, /Compilation failed/],
    [{ status: null, signal: 'SIGTERM' }, /SIGTERM/],
    [{ code: 'ENOENT' }, /ENOENT/],
  ]) {
    const logs = [];
    assert.equal(enrichViaGplay(targets, {
      env: { GPLAY_ENABLED: '1' }, log: line => logs.push(line),
      exec() { throw Object.assign(Error('user@example.invalid'), failure); },
    }), null);
    assert.match(logs.join(' '), expected);
    assert.doesNotMatch(logs.join(' '), /user|@/);
  }
});

test('the nightly summary counts inconclusive restrictions in each group and keeps positives', async () => {
  const { run, files, logs } = fixture();
  files.set('state.json', serialize(restore({ legacy, now: day })));
  const hints = ['org.restricted', 'org.unknown', 'org.positive'].map(packageName => ({ packageName, count: 2 }));
  await run({
    now: day * 30, fetchImpl: async () => Response.json({ hints }),
    verify: answer(p => {
      if (p === 'org.unknown') return { kind: 'noProgram', name: 'App' };
      if (p === 'org.restricted' || p === seeds[0] || targets.slice(0, 3).includes(p)) {
        return { ...miss, restriction: 2 };
      }
      return { ...present, restriction: 7 };
    }),
  });
  const summary = JSON.parse(logs.find(s => s.startsWith('Harvest ')).slice(8));
  assert.equal(summary.controls.passed, true);
  assert.equal(summary.controls.conclusive, seeds.length - 1);
  assert.deepEqual(summary.controls.unconfirmed, [seeds[0]]);
  for (const [group, count] of [[summary.seedResults, 1], [summary.hintResults, 2], [summary.recheckResults, 3]]) {
    assert.equal(group.restricted, count);
    assert.equal(group.errors.restricted, count);
    assert.equal(group.error, count);
    assert.equal(group.noProgram, 0);
  }
  assert.equal(summary.hintResults.present, 1);
  assert.equal(summary.rotation.conclusive, targets.length - 3);
  assert.equal(summary.rotation.negatives, 0);
  assert.ok(logs.includes('  hint org.restricted: restricted'));
  assert.deepEqual(JSON.parse(files.get('hints-consume-pending.json')).packages, ['org.positive']);
  assert.deepEqual(JSON.parse(files.get('hints-rejected.json')).rejected, []);
  assert.equal(JSON.parse(files.get('catalog.json')).programs.find(p => p.packageName === 'org.positive').source, 'CROWD');
});

test('workflow sets a 90-day removal age and main rejects invalid values before discovery', async () => {
  assert.match(workflow, /GPLAY_REMOVAL_DAYS: '90'/);
  for (const value of ['0', '', '-1', '1.5', 'none', 'Infinity', '9007199254740992']) {
    const { run, writes } = fixture();
    await assert.rejects(run({ env: { GPLAY_REMOVAL_DAYS: value },
      discover: () => assert.fail('discovery started') }), /GPLAY_REMOVAL_DAYS/);
    assert.deepEqual(writes, []);
  }
});

test('the summary counts open entries by latest kind, age, restrictions and raw negative share', async () => {
  const { run, files, logs } = fixture();
  const state = restore({ legacy, now: day });
  harvest(state, { now: day * 30, seeds, verify: answer(p => p === targets[0] ? miss : present) });
  files.set('state.json', serialize(state));
  await run({ now: 40 * day, verify: answer(p => {
    if (targets.slice(0, 2).includes(p)) return { kind: 'missing', status: 404 };
    if (p === targets[2]) return miss;
    if (p === targets[3]) return { ...miss, restriction: 2 };
    return present;
  }) });
  const summary = JSON.parse(logs.find(s => s.startsWith('Harvest ')).slice(8));
  assert.deepEqual(summary.openMisses, {
    total: 3, noProgram: 1, missing: 2, oldestAgeDays: 39, oldestMissAgeDays: 10,
  });
  assert.equal(summary.restricted, 1);
  assert.equal(summary.removalDays, 90);
  assert.equal(summary.rotation.negativeShare, 3 / 11);
  assert.equal(summary.rotation.negatives, 3);
  assert.equal(summary.rotation.conclusive, 11);
  assert.equal(summary.removed, 0);
  assert.equal(summary.deferred, 0);
  assert.equal(logs.filter(line => /^::warning::.*unconfirmed/i.test(line)).length, 1);
  logs.length = 0;
  await run({ now: 41 * day, env: { GPLAY_RECHECK_CAP: '0' } });
  const later = JSON.parse(logs.find(s => s.startsWith('Harvest ')).slice(8));
  assert.equal(later.restricted, 1);
  assert.equal(later.openMisses.total, 3);
  assert.equal(later.rotation.negativeShare, null);
});

test('one open-miss warning per UTC day above 10 percent, none at exactly 10 percent', async () => {
  const { run, files, logs } = fixture();
  const twenty = { ...legacy, programs: legacy.programs.slice(0, 20) };
  files.set('catalog.json', JSON.stringify(twenty));
  const observe = (n, count) => run({
    now: day * n, discover: async () => twenty.programs.slice(-count),
    verify: answer(p => twenty.programs.slice(-count).some(row => row.packageName === p) ? miss : present),
  });
  const warnings = () => logs.filter(line => /^::warning::.*unconfirmed/i.test(line));
  await observe(1, 2);
  assert.equal(warnings().length, 0);
  await observe(2, 3);
  await observe(2, 3);
  assert.equal(warnings().length, 1);
  assert.match(warnings()[0], /3\/20/);
  await observe(3, 3);
  assert.equal(warnings().length, 2);
});
