import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker from '../src/index.js';
import { database, fakeKv } from '../fixtures/storage.js';

function setup(kv = fakeKv()) {
  const HINTS = database();
  const env = { CATALOG: kv, HINTS, HINTS_TOKEN: 'test',
    HINT_BUDGET: { idFromName: n => n, get: () => ({ fetch: () => Response.json({ allowed: true }) }) } };
  const call = (path, packages) => worker.fetch(new Request('https://worker.test/hints' + path, {
    method: packages ? 'POST' : 'GET', headers: { authorization: 'Bearer test' },
    body: packages ? JSON.stringify({ packages }) : undefined,
  }), env);
  return { post: names => call('', names), consume: names => call('/consume', names),
    list: async () => (await (await call('')).json()).hints, HINTS };
}

test('concurrent submissions count once each without reading catalog or writing KV hints', async () => {
  const kv = fakeKv({}, ['com.known']);
  const { post, list } = setup(kv);
  const responses = await Promise.all(Array.from({ length: 10 }, () => post(['com.a','com.a','com.known'])));
  assert.ok(responses.every(r => r.status === 204 && r.headers.get('cache-control') === 'no-store'));
  assert.ok(!kv.reads.includes('catalog'));
  assert.ok(!kv.store.has('hint:com.a'));
  const rows = await list();
  assert.equal(rows.length, 1);
  assert.equal(rows[0].count, 10);
});

test('merge legacy and SQL, preserve arrivals after listing and consume idempotently', async () => {
  const old = JSON.stringify({ firstSeen: 7, count: 4 });
  const kv = fakeKv({ 'hint:com.same': old, 'hint:com.old': old });
  const { post, list, consume } = setup(kv);
  await post(['com.same','org.new']);
  const rows = await list();
  assert.equal(rows.length, 3);
  assert.deepEqual(rows.find(r => r.packageName === 'com.same'),
    { packageName: 'com.same', firstSeen: 7, count: 5 });
  await post(['com.same','org.new','org.later']);
  const names = ['com.same','com.old','org.new','org.later'];
  for (let i = 0; i < 2; i++) assert.equal((await consume(names)).status, 204);
  assert.ok(!kv.store.has('hint:com.old') && !kv.store.has('hint:com.same'));
  const pending = await list();
  assert.deepEqual(pending.map(r => r.packageName).sort(), ['com.same','org.later','org.new']);
  assert.ok(pending.every(r => r.firstSeen > 7 && r.count === 1));
});

test('legacy catalog is indexed on authenticated list, never on a POST', async () => {
  const kv = fakeKv({ catalog: '{"programs":[{"packageName":"com.a"}]}' });
  delete kv.metadata.names;
  delete kv.metadata.v2;
  const { list, post, HINTS } = setup(kv);
  await list();
  kv.reads.length = 0;
  assert.equal((await post(['com.a'])).status, 204);
  assert.deepEqual(HINTS.rows(), []);
  assert.ok(!kv.reads.includes('catalog'));
});

test('consume large SQL-only list without one KV operation per package', async () => {
  const kv = fakeKv();
  const { post, list, consume } = setup(kv);
  const names = Array.from({ length: 1200 }, (_, i) => 'org.p' + i);
  for (let i = 0; i < names.length; i += 50) await post(names.slice(i, i + 50));
  kv.delete = () => { throw Error('unexpected KV deletion'); };
  assert.equal((await list()).length, 1200);
  assert.equal((await consume(names)).status, 204);
  assert.deepEqual(await list(), []);
});

test('a missing or corrupt digest index fails closed without spending budget', async () => {
  const kv = fakeKv();
  const key = 'names:' + kv.metadata.names;
  let spent = false;
  for (const value of [undefined, '["wrong.package"]']) {
    if (value) kv.store.set(key, value);
    else kv.store.delete(key);
    const response = await worker.fetch(new Request('https://worker.test/hints', {
      method: 'POST', body: JSON.stringify({ packages: ['com.new'] }),
    }), { CATALOG: kv, HINT_BUDGET: { idFromName: () => { spent = true; } } });
    assert.equal(response.status, 503);
    assert.equal(spent, false);
    assert.ok(!kv.reads.includes('catalog'));
  }
});

test('legacy consume refreshes the names index after the old workflow publishes', async () => {
  const kv = fakeKv({ catalog: '{"programs":[{"packageName":"com.a"}]}' });
  delete kv.metadata.names;
  delete kv.metadata.v2;
  const { list, consume, post, HINTS } = setup(kv);
  await list();
  kv.store.set('catalog', '{"programs":[{"packageName":"com.b"}]}');
  assert.equal((await consume(['com.b'])).status, 204);
  await post(['com.a', 'com.b']);
  assert.deepEqual(HINTS.rows().map(r => r.packageName), ['com.a']);
});

test('next harvest snapshots every pending report and preserves only later arrivals', async t => {
  const { list, consume, post, HINTS } = setup();
  const day = 86_400_000;
  let now = day + 100;
  t.mock.method(Date, 'now', () => now);
  await post(['com.same']);
  assert.equal((await list())[0].count, 1);
  await post(['com.same']);
  await post(['com.same']);
  now += day;
  assert.equal((await list())[0].count, 3);
  assert.equal(HINTS.rows()[0].nextSeen, null);
  await post(['com.same']);
  await consume(['com.same']);
  assert.deepEqual(await list(), [{ packageName: 'com.same', count: 1, firstSeen: 2 * day }]);
});

test('different submissions within a day leave only UTC midnight in both columns', async t => {
  const { list, post, HINTS } = setup();
  const day = 86_400_000;
  let now = 4 * day + 1234;
  t.mock.method(Date, 'now', () => now);
  await post(['org.b','org.z']);
  now = 5 * day - 1;
  await post(['org.a']);
  await list();
  now++;
  await post(['org.b','org.a']);
  now += 44444;
  await post(['org.z']);
  assert.deepEqual(HINTS.rows().map(r => [r.firstSeen, r.nextSeen]), Array(3).fill([4 * day, 5 * day]));
});

test('the hints migration exposes no insertion-order rowid', () => {
  const { HINTS } = setup();
  assert.throws(() => HINTS.db.prepare('SELECT rowid FROM hints'), /no such column/);
});

test('250 legacy candidates span pages and bulk reads of at most 100', async () => {
  const names = Array.from({ length: 250 }, (_, i) => 'org.old' + i);
  const old = JSON.stringify({ firstSeen: 1, count: 2 });
  const kv = fakeKv(Object.fromEntries(names.map(p => ['hint:' + p, old])), [], 79);
  const { list, consume } = setup(kv);
  const page = await kv.list({ prefix: 'hint:', limit: 3 });
  assert.equal(page.keys.length, 3);
  assert.equal(page.list_complete, false);
  assert.ok(page.cursor);
  const next = await kv.list({ prefix: 'hint:', cursor: page.cursor });
  assert.equal(next.keys.length, 79);
  assert.ok(next.keys.every(k => !page.keys.some(x => x.name === k.name)));
  await assert.rejects(kv.get(names.slice(0, 101)), /100/);
  const rows = await list();
  assert.deepEqual(rows.map(r => r.packageName).sort(), names.sort());
  assert.deepEqual(kv.reads.filter(Array.isArray).map(keys => keys.length), [100, 100, 50]);
  assert.equal((await consume(names)).status, 204);
  assert.deepEqual(await list(), []);
});

test('a partially failed legacy delete retries without subtracting new SQL reports', async () => {
  const names = ['org.a','org.b','org.c'];
  const kv = fakeKv(Object.fromEntries(names.map(p => ['hint:' + p, '{"firstSeen":1,"count":3}'])));
  const { post, list, consume } = setup(kv);
  const remove = kv.delete;
  await post(names);
  await list();
  await post(['org.b']);
  let deletes = 0;
  kv.delete = async key => {
    if (++deletes === 2) throw Error('temporary outage');
    await remove(key);
  };
  const failed = await consume(names);
  assert.equal(failed.status, 503);
  assert.equal(failed.headers.get('cache-control'), 'no-store');
  assert.equal(kv.store.has('hint:org.a'), false);
  assert.ok(kv.store.has('hint:org.b'));
  await post(['org.c']);
  assert.equal((await consume(names)).status, 204);
  assert.deepEqual((await list()).map(r => [r.packageName, r.count]).sort(), [['org.b', 1], ['org.c', 1]]);
});

test('admin routes reject a wrong token and fail closed without configuration', async () => {
  for (const [path, method] of [['/hints','GET'], ['/hints/consume','POST']]) {
    for (const [token, expected] of [['correct',401], [undefined,503]]) {
      const kv = fakeKv();
      const response = await worker.fetch(new Request('https://worker.test' + path,
        { method, headers: { authorization: 'Bearer wrong' } }), { HINTS_TOKEN: token, CATALOG: kv });
      assert.equal(response.status, expected);
      assert.equal(response.headers.get('cache-control'), 'no-store');
      assert.deepEqual(kv.reads, []);
    }
  }
});
