import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { publish } from '../src/publish.js';

const hash = text => createHash('sha256').update(text).digest('hex');
const legacy = '{"version":2,"programs":[{"packageName":"com.a"}]}\n';
const slim = '{"version":3,"programs":[["com.a","ä",null,null,null,null,20640]]}\n';
const now = 10 * 86400000;
function store() {
  const calls = [];
  const previous = hash('previous');
  return {
    calls, previous,
    list: () => [
      { name: 'catalog', metadata: { v3: previous, names: hash('old-index') } },
      { name: 'slim:' + previous, metadata: { writtenAt: 1 } },
      { name: 'slim:' + hash('ancient'), metadata: { writtenAt: 1 } },
      { name: 'names:' + hash('recent'), metadata: { writtenAt: now - 1000 } },
      { name: 'hint:com.a' },
    ],
    put: (name, body, metadata) => calls.push({ name, body, metadata }),
    remove: name => calls.push({ remove: name }),
  };
}

test('published pointer is last and matches exact documents, cleanup preserves prior and recent keys', async () => {
  const kv = store();
  await publish(kv, { legacy, slim, now });
  const [v3, names, fallback, root, cleanup] = kv.calls;
  assert.equal(v3.name, 'slim:' + hash(slim));
  assert.equal(names.name, 'names:' + hash('["com.a"]'));
  assert.equal(fallback.name, 'legacy-names');
  assert.equal(fallback.body, names.body);
  assert.equal(root.name, 'catalog');
  assert.equal(root.body, legacy);
  assert.equal(root.metadata.v2, hash(legacy));
  assert.equal(root.metadata.v3, hash(slim));
  assert.equal(root.metadata.names, hash(names.body));
  assert.deepEqual(cleanup, { remove: 'slim:' + hash('ancient') });
  assert.equal(kv.calls.length, 5);
});

test('failed target upload leaves root and previous objects untouched', async () => {
  const kv = store();
  kv.put = async name => {
    if (name.startsWith('names:')) throw Error('failed upload');
    kv.calls.push(name);
  };
  await assert.rejects(publish(kv, { legacy, slim, now }), /failed upload/);
  assert.deepEqual(kv.calls, ['slim:' + hash(slim)]);
});

test('different memberships and truncated slim documents cannot switch the root', async () => {
  const kv = store();
  await assert.rejects(publish(kv, { legacy, slim: slim.replace('com.a', 'com.b'), now }));
  await assert.rejects(publish(kv, { legacy, slim: slim.slice(0, -3), now }));
  assert.deepEqual(kv.calls, []);
});

test('workflow executes the publisher unconditionally between push and consumption', () => {
  const workflow = readFileSync(new URL('../../.github/workflows/harvest.yml', import.meta.url), 'utf8');
  assert.match(workflow, /if git push;[\s\S]+node harvester\/src\/publish-cli\.js[\s\S]+node harvester\/src\/consume\.js/);
  const cli = readFileSync(new URL('../src/publish-cli.js', import.meta.url), 'utf8');
  assert.match(cli, /^import \{ publishFiles \} from '\.\/publish\.js';\s+await publishFiles\(\);\s*$/);
});

test('pinned CLI lists by prefix, uploads exact file bytes with metadata, deletes obsolete keys', async () => {
  const { publishFiles } = await import('../src/publish.js');
  const stale = 'slim:' + hash('ancient');
  const calls = [];
  const file = name => ({ 'catalog/catalog.json': legacy, 'catalog/catalog-v3.json': slim })[name];
  await publishFiles({ read: file, now, exec(bin, args) {
    assert.equal(bin, 'npx');
    const action = args[4];
    assert.deepEqual(args.slice(0, 8), ['--yes', 'wrangler@4.151.3', 'kv', 'key', action, '--remote',
      '--namespace-id', '5deb2577b8524356a98468b5fb60f5df']);
    calls.push([action, ...args.slice(8, action === 'put' ? 9 : undefined)]);
    if (action === 'list') return args[9] === 'slim:' ?
      JSON.stringify([{ name: stale, metadata: { writtenAt: 1 } }]) : '[]';
    if (action === 'put') {
      assert.equal(args[9], '--path');
      assert.equal(args[11], '--metadata');
      const body = readFileSync(args[10], 'utf8');
      assert.equal(body, args[8] === 'catalog' ? legacy : args[8].startsWith('slim:') ? slim : '["com.a"]');
      const metadata = JSON.parse(args[12]);
      if (args[8] === 'catalog') {
        assert.deepEqual(metadata, { v2: hash(legacy), v3: hash(slim), names: hash('["com.a"]') });
      }
    }
  } });
  assert.deepEqual(calls, [
    ['list','--prefix','catalog'], ['list','--prefix','slim:'], ['list','--prefix','names:'],
    ['put','slim:' + hash(slim)], ['put','names:' + hash('["com.a"]')], ['put','legacy-names'],
    ['put','catalog'], ['delete',stale],
  ]);
  await assert.rejects(publishFiles({ read: file, exec() { throw Error('list failed'); } }), /list failed/);
});
