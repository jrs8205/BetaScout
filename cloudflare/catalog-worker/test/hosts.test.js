import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import worker from '../src/index.js';
import { database, fakeKv, hash } from '../fixtures/storage.js';

const origin = 'https://betascout-catalog.jarsi.workers.dev';
const config = JSON.parse(readFileSync(new URL('../wrangler.jsonc', import.meta.url), 'utf8')
  .replace(/^\s*\/\/.*$/gm, ''));

test('the catalog Worker keeps its workers.dev address explicitly enabled', () => {
  assert.equal(config.name, 'betascout-catalog');
  assert.equal(config.workers_dev, true);
});

test('the Worker declares no route or custom domain', () => {
  for (const settings of [config, ...Object.values(config.env ?? {})]) {
    for (const key of ['route', 'routes', 'custom_domain']) {
      assert.equal(Object.hasOwn(settings, key), false, 'Unexpected ' + key);
    }
  }
});

test('HINTS binds to the existing betascout-hints database', () => {
  assert.deepEqual(config.d1_databases.find(db => db.binding === 'HINTS'), {
    binding: 'HINTS', database_name: 'betascout-hints',
    database_id: '33259f79-fe27-47fd-9a43-82cc2f6a373b',
  });
});

test('nightly listing and consumption both use the workers.dev address', () => {
  const workflow = readFileSync(new URL('../../../.github/workflows/harvest.yml', import.meta.url), 'utf8');
  const urls = [...workflow.matchAll(/^\s*HINTS_URL:\s*(\S+)/gm)].map(match => match[1]);
  assert.deepEqual(urls, [origin + '/hints', origin + '/hints']);
});

test('a 304 is followed by a full GET and a bodyless HEAD with the same public cache headers', async () => {
  const v2 = '{"version":2}';
  const v3 = '{"version":3}';
  const kv = fakeKv({ catalog: v2, ['slim:' + hash(v3)]: v3 });
  kv.metadata.v3 = hash(v3);
  for (const [path, body] of [['/', v2], ['/v3/catalog.json', v3]]) {
    const tag = '"' + hash(body) + '"';
    for (const [init, status, expected] of [
      [{ headers: { 'If-None-Match': tag } }, 304, ''],
      [{}, 200, body],
      [{ method: 'HEAD' }, 200, ''],
    ]) {
      const response = await worker.fetch(new Request(origin + path, init), { CATALOG: kv });
      assert.equal(response.status, status);
      assert.equal(response.headers.get('cache-control'), 'public, max-age=3600');
      assert.equal(response.headers.get('etag'), tag);
      assert.equal(await response.text(), expected);
    }
  }
});

test('empty hint batches, an oversized POST and an empty authenticated listing stay uncached', async () => {
  const env = { CATALOG: fakeKv(), HINTS: database(), HINTS_TOKEN: 'test' };
  async function check(path, init, status, body) {
    const response = await worker.fetch(new Request(origin + path, init), env);
    assert.equal(response.status, status);
    assert.equal(response.headers.get('cache-control'), 'no-store');
    assert.equal(await response.text(), body);
  }

  const empty = { method: 'POST', body: '{"packages":[]}' };
  await check('/hints', empty, 204, '');
  await check('/hints', { method: 'POST', body: ' '.repeat(32769) }, 413, '');
  const headers = { authorization: 'Bearer test' };
  await check('/hints', { headers }, 200, '{"hints":[]}');
  await check('/hints/consume', { ...empty, headers }, 204, '');
  assert.deepEqual(env.HINTS.rows(), []);
});
