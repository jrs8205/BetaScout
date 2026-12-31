// One atomic statement for the entire validated batch. Remember the first
// arrival after a listing, so a later consume can keep that suffix intact.
export async function addHints(db, packages, utcDay) {
  // Retain day precision only. Millisecond units keep legacy hints sortable.
  const midnight = utcDay * 86_400_000;
  await db.prepare(`
    INSERT INTO hints (packageName, firstSeen, count)
    SELECT value, ?1, 1 FROM json_each(?2) WHERE true
    ON CONFLICT(packageName) DO UPDATE SET
      count = count + 1,
      firstSeen = min(firstSeen, excluded.firstSeen),
      nextSeen = CASE WHEN listed > 0 THEN coalesce(nextSeen, excluded.firstSeen) END
  `).bind(midnight, JSON.stringify(packages)).run();
}

async function legacyKeys(kv) {
  const names = new Set();
  let cursor;
  do {
    const page = await kv.list({ prefix: 'hint:', cursor });
    for (const key of page.keys) names.add(key.name);
    cursor = page.list_complete ? undefined : page.cursor;
  } while (cursor);
  return [...names];
}

export async function listHints(db, kv) {
  // The single serialized harvester takes a new snapshot each run. Include
  // reports that accumulated while an earlier check was deferred or failed.
  const { results } = await db.prepare(`
    UPDATE hints SET listed = count, nextSeen = NULL
    RETURNING packageName, firstSeen, listed AS count
  `).all();
  const hints = new Map(results.map(row => [row.packageName, row]));
  const keys = await legacyKeys(kv);
  for (let i = 0; i < keys.length; i += 100) {
    const values = await kv.get(keys.slice(i, i + 100));
    for (const [key, raw] of values) {
      if (raw === null) continue;
      const packageName = key.slice('hint:'.length);
      let old;
      try {
        old = JSON.parse(raw);
      } catch {
        // Keep even a damaged legacy candidate for verification.
      }
      const row = hints.get(packageName);
      hints.set(packageName, {
        packageName,
        firstSeen: Math.min(row?.firstSeen ?? Infinity, old?.firstSeen ?? 0),
        count: (row?.count ?? 0) + (old?.count ?? 0),
      });
    }
  }
  return [...hints.values()];
}

export async function consumeHints(db, kv, packages) {
  const settled = new Set(packages.filter(name => typeof name === 'string'));
  if (!settled.size) return;
  const names = JSON.stringify([...settled]);
  const filter = 'packageName IN (SELECT value FROM json_each(?1))';
  await db.batch([
    db.prepare(`DELETE FROM hints WHERE count = listed AND ${filter}`).bind(names),
    db.prepare(`
      UPDATE hints SET count = count - listed, firstSeen = nextSeen, nextSeen = NULL, listed = 0
      WHERE listed > 0 AND ${filter}
    `).bind(names),
  ]);
  // Only legacy rows need per-key deletes. New SQL-only queues can exceed
  // the KV operations budget without making consumption fail.
  for (const key of await legacyKeys(kv)) {
    if (settled.has(key.slice('hint:'.length))) await kv.delete(key);
  }
}
