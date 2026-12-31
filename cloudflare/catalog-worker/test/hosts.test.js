import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import worker from '../src/index.js';
import { database, fakeKv, hash } from '../fixtures/storage.js';

const legacy = 'https://betascout-catalog.jarsi.workers.dev';
const domain = 'betascout-catalog.jrs8205.com';
const config = JSON.parse(readFileSync(new URL('../wrangler.jsonc', import.meta.url), 'utf8')
  .replace(/^\s*\/\/.*$/gm, ''));

test('adding a route keeps the released workers.dev address explicitly enabled', () => {
  assert.equal(config.name, 'betascout-catalog');
  assert.equal(config.workers_dev, true);
});

test('the custom domain covers the whole host', () => {
  assert.deepEqual(config.routes, [{ pattern: domain, custom_domain: true }]);
});

test('HINTS binds to the existing betascout-hints database', () => {
  assert.deepEqual(config.d1_databases.find(db => db.binding === 'HINTS'), {
    binding: 'HINTS', database_name: 'betascout-hints',
    database_id: '33259f79-fe27-47fd-9a43-82cc2f6a373b',
  });
});

test('nightly listing and consumption keep the released host', () => {
  const workflow = readFileSync(new URL('../../../.github/workflows/harvest.yml', import.meta.url), 'utf8');
  const urls = [...workflow.matchAll(/^\s*HINTS_URL:\s*(\S+)/gm)].map(match => match[1]);
  assert.deepEqual(urls, [legacy + '/hints', legacy + '/hints']);
});

test('both hosts return identical statuses, headers and bodies for catalog and hint routes', async () => {
  const v2 = '{"version":2}';
  const v3 = '{"version":3}';
  const kv = fakeKv({ catalog: v2, ['slim:' + hash(v3)]: v3 });
  const env = { CATALOG: kv, HINTS: database(), HINTS_TOKEN: 'test' };

  async function check(path, init, status, body, tag) {
    const responses = [];
    for (const base of [legacy, 'https://' + domain]) {
      const response = await worker.fetch(new Request(base + path, init), env);
      const text = await response.text();
      assert.equal(response.status, status);
      assert.equal(response.headers.get('cache-control'), tag ? 'public, max-age=3600' : 'no-store');
      if (tag) assert.equal(response.headers.get('etag'), tag);
      if (body !== undefined) assert.equal(text, body);
      responses.push({ headers: [...response.headers], text });
    }
    assert.deepEqual(responses[0], responses[1]);
  }

  await check('/v3/catalog.json', {}, 404, '');
  kv.metadata.v3 = hash(v3);
  for (const [path, body] of [['/', v2], ['/v3/catalog.json', v3]]) {
    const tag = '"' + hash(body) + '"';
    await check(path, { headers: { 'If-None-Match': tag } }, 304, '', tag);
    await check(path, {}, 200, body, tag);
    await check(path, { method: 'HEAD' }, 200, '', tag);
  }
  const empty = { method: 'POST', body: '{"packages":[]}' };
  await check('/hints', empty, 204, '');
  await check('/hints', { method: 'POST', body: '{}' }, 400, '');
  await check('/hints', { method: 'POST', body: ' '.repeat(32769) }, 413, '');
  await check('/hints', {}, 401);
  await check('/hints/consume', empty, 401);
  const headers = { authorization: 'Bearer test' };
  await check('/hints', { headers }, 200, '{"hints":[]}');
  await check('/hints/consume', { ...empty, headers }, 204, '');
  assert.deepEqual(env.HINTS.rows(), []);
});
