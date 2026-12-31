import { test } from 'node:test';
import assert from 'node:assert/strict';

import { mergeCatalogEntries } from '../src/merge.js';
import { restore, harvest } from '../src/state.js';
import { buildCatalogEntry } from '../src/catalog.js';

test('gplay data enriches a discovered app as authoritative', () => {
  const entries = mergeCatalogEntries(
    [{ packageName: 'com.a', appName: 'A' }],
    [{ packageName: 'com.a', kind: 'present', subscribed: false, versionCode: 100, name: 'App A' }],
  );

  const entry = entries.find((e) => e.packageName === 'com.a');
  assert.equal(entry.hasBeta, true);
  assert.equal(entry.productionVersionCode, 100);
  assert.equal(entry.appName, 'App A');
  assert.equal(entry.source, 'GPLAYAPI');
});

test('unrestricted no program overrides APKMirror discovery', () => {
  const entries = mergeCatalogEntries(
    [{ packageName: 'com.b', appName: 'B' }],
    [{ packageName: 'com.b', kind: 'noProgram', restriction: 1, versionCode: 5, name: 'B' }],
  );

  assert.equal(entries.find((e) => e.packageName === 'com.b').hasBeta, false);
});

test('discovered app without gplay data falls back to APKMirror', () => {
  const entries = mergeCatalogEntries([{ packageName: 'com.c', appName: 'C' }], []);

  const entry = entries.find((e) => e.packageName === 'com.c');
  assert.equal(entry.hasBeta, true);
  assert.equal(entry.source, 'APKMIRROR');
  assert.equal(entry.productionVersionCode, undefined);
});

test('a gplay error counts as no data', () => {
  const entries = mergeCatalogEntries(
    [{ packageName: 'com.d', appName: 'D' }],
    [{ packageName: 'com.d', error: 'boom' }],
  );

  assert.equal(entries.find((e) => e.packageName === 'com.d').source, 'APKMIRROR');
});

test('a gplay-only package is included', () => {
  const entries = mergeCatalogEntries(
    [],
    [{ packageName: 'com.e', kind: 'present', versionCode: 9, name: 'E' }],
  );

  assert.equal(entries.find((e) => e.packageName === 'com.e').source, 'GPLAYAPI');
});

function feedRun(source, response) {
  const pkg = 'com.a';
  const original = { ...buildCatalogEntry({ packageName: pkg, appName: 'Original' }), source };
  const legacy = { version: 2, programs: [original] };
  const state = restore({ legacy, now: 1 });
  harvest(state, {
    now: 2, recheckCap: 0, verify: () => response,
    discovered: [{ packageName: pkg, appName: 'New sighting' }, { packageName: 'com.b', appName: 'B' }],
  });
  return state.programs;
}

test('an unverified sighting cannot downgrade either verified source', () => {
  for (const source of ['CROWD', 'GPLAYAPI']) {
    const rows = feedRun(source, null);
    assert.equal(rows['com.a'].legacy.source, source);
    assert.equal(rows['com.a'].legacy.appName, 'Original');
    assert.equal(rows['com.b'].legacy.source, 'APKMIRROR');
  }
});

test('a failed verification keeps earlier evidence intact even for a feed row', () => {
  const rows = feedRun('APKMIRROR', [{ packageName: 'com.a', kind: 'error', error: 'slow' }]);
  assert.equal(rows['com.a'].legacy.appName, 'Original');
  assert.equal(rows['com.a'].checkedAt, null);
});

test('Play details upgrade a sighting and preserve the original admission day', () => {
  const rows = feedRun('APKMIRROR', [
    { packageName: 'com.a', kind: 'present', name: 'Verified', versionCode: 9 },
  ]);
  assert.equal(rows['com.a'].legacy.productionVersionCode, 9);
  assert.equal(rows['com.a'].legacy.source, 'GPLAYAPI');
  assert.equal(rows['com.a'].addedDay, null);
});

test('restricted absence cannot turn an independent feed sighting into a negative', () => {
  const feed = [{ packageName: 'org.sighting', appName: 'App' }];
  const entries = mergeCatalogEntries(feed, [
    { packageName: 'org.sighting', kind: 'noProgram', restriction: 7 },
    { packageName: 'org.unknown', kind: 'noProgram' },
  ]);
  assert.deepEqual(entries, mergeCatalogEntries(feed, []));
});
