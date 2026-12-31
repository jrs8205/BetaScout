const DIGEST = /^[0-9a-f]{64}$/;

async function sha256(bytes) {
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  return Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, '0')).join('');
}

// KV list returns metadata without transferring the value. A prefix hit
// alone is insufficient if the catalog key was deleted.
async function keyInfo(kv, name) {
  const page = await kv.list({ prefix: name, limit: 1 });
  return page.keys.find(key => key.name === name);
}

function matches(header, tag) {
  if (!header) return false;
  if (header.trim() === '*') return true;
  // Entity tags may contain commas. GET and HEAD use weak comparison.
  const part = /\s*(?:W\/)?("[^"]*")\s*(?:,|$)/y;
  let found = false;
  while (part.lastIndex < header.length) {
    const item = part.exec(header);
    if (!item) return false;
    if (item[1] === tag) found = true;
  }
  return found;
}

function headers(digest) {
  return {
    'content-type': 'application/json; charset=utf-8',
    'access-control-allow-origin': '*',
    'cache-control': 'public, max-age=3600',
    ...(digest ? { etag: '"' + digest + '"' } : {}),
  };
}

export async function catalogResponse(request, kv, slim) {
  const condition = request.headers.get('if-none-match');
  let key = 'catalog';
  let expected;
  if (slim || condition) {
    const root = await keyInfo(kv, key);
    if (!root) return new Response(null, { status: 404 });
    expected = slim ? root.metadata?.v3 : root.metadata?.v2;
    if (slim) {
      if (!DIGEST.test(expected)) return new Response(null, { status: 404 });
      key = 'slim:' + expected;
    }
    // A wildcard only tests existence, even during legacy publication.
    if (!slim && !DIGEST.test(expected) && condition.trim() === '*') {
      return new Response(null, { status: 304, headers: headers() });
    }
    if (DIGEST.test(expected) && matches(condition, '"' + expected + '"')) {
      if (slim && !await keyInfo(kv, key)) return new Response(null, { status: 404 });
      return new Response(null, { status: 304, headers: headers(expected) });
    }
  }

  const bytes = await kv.get(key, 'arrayBuffer');
  if (bytes === null) return new Response(null, { status: 404 });
  // Another generation can win between list and get. The mutable v2 tag
  // must always follow the bytes, even with an older, metadata-free writer.
  const actual = await sha256(bytes);
  if (slim && actual !== expected) return new Response(null, { status: 503 });
  return new Response(request.method === 'HEAD' ? null : bytes, { headers: headers(actual) });
}

const LEGACY_INDEX = 'legacy-names';

export async function knownNames(kv) {
  const digest = (await keyInfo(kv, 'catalog'))?.metadata?.names;
  const raw = await kv.get(DIGEST.test(digest) ? 'names:' + digest : LEGACY_INDEX);
  if (!raw || (digest && await sha256(new TextEncoder().encode(raw)) !== digest)) {
    throw Error('Names index unavailable');
  }
  const packages = JSON.parse(raw);
  if (!Array.isArray(packages)) throw Error('Invalid names index');
  return new Set(packages);
}

// An old workflow publishes only the v2 value. Refresh its fallback index
// during the authenticated harvest, never on a device submission.
export async function refreshLegacyIndex(kv) {
  const root = await keyInfo(kv, 'catalog');
  if (!root || DIGEST.test(root.metadata?.names)) return;
  const catalog = JSON.parse(await kv.get('catalog'));
  const names = JSON.stringify(catalog.programs.map(row => row.packageName));
  if (await kv.get(LEGACY_INDEX) !== names) await kv.put(LEGACY_INDEX, names);
}
