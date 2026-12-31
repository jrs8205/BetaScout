import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const digest = text => createHash('sha256').update(text).digest('hex');
const GRACE = 48 * 3600 * 1000;

export async function publish(kv, { legacy, slim, now }) {
  const v2 = JSON.parse(legacy);
  const v3 = JSON.parse(slim);
  const packages = v2.programs.map(row => row.packageName);
  const index = JSON.stringify(packages);
  if (!packages.length || v2.version !== 2 || v3.version !== 3 ||
      JSON.stringify(v3.programs.map(row => row[0])) !== index) {
    throw Error('Inconsistent catalog outputs');
  }
  const metadata = { v2: digest(legacy), v3: digest(slim), names: digest(index) };
  const existing = await kv.list();
  const prior = existing.find(k => k.name === 'catalog')?.metadata;
  const keep = new Set([metadata, prior].flatMap(m => ['slim:' + m?.v3, 'names:' + m?.names]));

  await kv.put('slim:' + metadata.v3, slim, { writtenAt: now });
  await kv.put('names:' + metadata.names, index, { writtenAt: now });
  // Keep the untagged fallback ready in case a v2-only writer returns.
  await kv.put('legacy-names', index, { writtenAt: now });
  // This one write publishes the pointer and the v2 bytes to old and new Workers alike.
  await kv.put('catalog', legacy, metadata);

  for (const { name, metadata: info } of existing) {
    if (/^(slim|names):[a-f0-9]{64}$/.test(name) && !keep.has(name) &&
        Number.isSafeInteger(info?.writtenAt) && now - info.writtenAt > GRACE) {
      await kv.remove(name);
    }
  }
}

// Only run from the Linux publish step after Git succeeds. Pass bytes via
// --path even for the index, avoiding shell limits and CLI value logging.
export async function publishFiles({ exec = execFileSync, read = readFileSync, now = Date.now() } = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'catalog-'));
  const path = join(dir, 'value');
  const command = (action, ...args) => exec('npx', [
    '--yes', 'wrangler@4.151.3', 'kv', 'key', action, '--remote',
    '--namespace-id', '5deb2577b8524356a98468b5fb60f5df', ...args,
  ], { encoding: 'utf8', maxBuffer: 8 * 1024 * 1024 });
  try {
    await publish({
      list: () => ['catalog', 'slim:', 'names:'].flatMap(prefix =>
        JSON.parse(command('list', '--prefix', prefix))),
      put(name, body, metadata) {
        writeFileSync(path, body);
        command('put', name, '--path', path, '--metadata', JSON.stringify(metadata));
      },
      remove: name => command('delete', name),
    }, {
      legacy: read('catalog/catalog.json', 'utf8'),
      slim: read('catalog/catalog-v3.json', 'utf8'),
      now,
    });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}
