import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { fakeKv, hash } from '../fixtures/storage.js';

const get = (kv, path, match, method = 'GET') => worker.fetch(new Request('https://worker.test' + path,
  { method, headers: match ? { 'If-None-Match': match } : {} }), { CATALOG: kv });

for (const path of ['/', '/v3/catalog.json']) {
  test(path + ' hashes exact bytes, GET and HEAD revalidate without reading values', async () => {
    const slim = '{"version":3,"name":"Ä"}\n';
    const kv = fakeKv({ ['slim:' + hash(slim)]: slim });
    kv.metadata.v3 = hash(slim);
    const expected = path === '/' ? kv.store.get('catalog') : slim;
    const tag = '"' + hash(expected) + '"';
    for (const match of [tag, '*', '"tricky,tag", W/' + tag, tag + ', "x"']) {
      for (const method of ['GET','HEAD']) {
        const response = await get(kv, path, match, method);
        assert.equal(response.status, 304);
        assert.equal(response.headers.get('etag'), tag);
        assert.equal(response.body, null);
      }
    }
    assert.deepEqual(kv.reads, []);
    const response = await get(kv, path, '"different"');
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('etag'), tag);
    assert.match(response.headers.get('cache-control'), /max-age=3600/);
    assert.equal(await response.text(), expected);
    assert.equal((await get(kv, path, null, 'HEAD')).body, null);
  });
}

test('untagged publisher and metadata race never pair the wrong tag with bytes', async () => {
  const kv = fakeKv();
  delete kv.metadata.v2;
  for (const text of ['old publisher', 'racing new body']) {
    kv.store.set('catalog', text);
    const r = await get(kv, '/', '"different"');
    assert.equal(r.headers.get('etag'), '"' + hash(text) + '"');
    assert.equal(await r.text(), text);
    kv.metadata.v2 = hash(text);
  }
});

test('missing root, absent or corrupt slim targets fail uncached, never substitute v2', async () => {
  const kv = fakeKv();
  const missing = async path => {
    const r = await get(kv, path, '*');
    assert.equal(r.status, 404);
    assert.equal(r.headers.get('cache-control'), 'no-store');
  };
  await missing('/v3/catalog.json');
  kv.metadata.v3 = hash('abc');
  await missing('/v3/catalog.json');
  kv.store.set('slim:' + kv.metadata.v3, 'wrong');
  const corrupt = await get(kv, '/v3/catalog.json');
  assert.equal(corrupt.status, 503);
  assert.equal(corrupt.headers.get('cache-control'), 'no-store');
  kv.store.delete('catalog');
  await missing('/');
});

test('hints, invalid methods and unauthorized consumers never become public cache entries', async () => {
  for (const [path, method, status] of [['/hints','GET',401], ['/hints/consume','POST',401],
      ['/hints','HEAD',405], ['/','POST',405], ['/hints','POST',400]]) {
    const response = await worker.fetch(new Request('https://worker.test' + path, { method }),
      { CATALOG: fakeKv(), HINTS_TOKEN: 'test' });
    assert.equal(response.status, status);
    assert.equal(response.headers.get('cache-control'), 'no-store');
  }
});

test('wildcard on an existing legacy key needs no value, even before the first tagged publish', async () => {
  const kv = fakeKv();
  delete kv.metadata.v2;
  const r = await get(kv, '/', '*');
  assert.equal(r.status, 304);
  assert.deepEqual(kv.reads, []);
});

test('the publisher and Worker agree on all three byte sequences and reference names', async () => {
  const { publish } = await import('../../../harvester/src/publish.js');
  const kv = fakeKv();
  const legacy = '{"version":2,"programs":[{"packageName":"com.example"}]}\n';
  const slim = '{"version":3,"programs":[["com.example","Ä",null,null,null,null,20640]]}\n';
  await publish({
    list: () => [],
    put: (key, body, metadata) => kv.put(key, body, { metadata }),
  }, { legacy, slim, now: 1 });
  for (const [path, body] of [['/', legacy], ['/v3/catalog.json', slim]]) {
    const response = await get(kv, path);
    assert.equal(await response.text(), body);
    assert.equal((await get(kv, path, response.headers.get('etag'))).status, 304);
  }
  const known = await worker.fetch(new Request('https://worker.test/hints', {
    method: 'POST', body: JSON.stringify({ packages: ['com.example'] }),
  }), { CATALOG: kv });
  assert.equal(known.status, 204);
  // A v2-only republish drops metadata. The last fallback must still work before the next list.
  await kv.put('catalog', legacy);
  assert.equal((await kv.list({ prefix: 'catalog' })).keys[0].metadata, null);
  assert.equal((await get(kv, '/v3/catalog.json')).status, 404);
  const rolledBack = await worker.fetch(new Request('https://worker.test/hints', {
    method: 'POST', body: JSON.stringify({ packages: ['com.example'] }),
  }), { CATALOG: kv });
  assert.equal(rolledBack.status, 204);
});

test('a fresh put replaces all metadata and a following untagged put clears it', async () => {
  const kv = fakeKv();
  await kv.put('catalog', 'replacement', { metadata: { v2: hash('replacement') } });
  assert.deepEqual((await kv.list({ prefix: 'catalog' })).keys[0].metadata, { v2: hash('replacement') });
  await kv.put('catalog', 'untagged');
  assert.equal((await get(kv, '/', '"' + hash('replacement') + '"')).status, 200);
});
