// Run production SQL against an in-memory SQLite database, with the D1 call surface.
import { DatabaseSync } from 'node:sqlite';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';

export const hash = data => createHash('sha256').update(data).digest('hex');

export function database() {
  const db = new DatabaseSync(':memory:');
  db.exec(readFileSync(new URL('../migrations/0001_hints.sql', import.meta.url), 'utf8'));
  return {
    db,
    prepare(sql) {
      const stmt = db.prepare(sql);
      let params = [];
      return {
        bind(...args) { params = args; return this; },
        run: () => stmt.run(...params),
        all: () => ({ results: stmt.all(...params) }),
      };
    },
    batch(statements) {
      db.exec('BEGIN');
      try {
        const results = statements.map(s => s.run());
        db.exec('COMMIT');
        return results;
      } catch (e) {
        db.exec('ROLLBACK');
        throw e;
      }
    },
    rows: () => db.prepare('SELECT * FROM hints ORDER BY packageName').all(),
  };
}

export function fakeKv(initial = {}, known = [], pageSize = 1000) {
  const names = JSON.stringify(known);
  const store = new Map(Object.entries({
    catalog: '{"version":2}', ['names:' + hash(names)]: names, ...initial,
  }));
  const metadata = new Map([['catalog', { names: hash(names), v2: hash(store.get('catalog')) }]]);
  const reads = [];
  return {
    store, reads,
    get metadata() { return metadata.get('catalog'); },
    async get(key, type) {
      if (Array.isArray(key) && key.length > 100) throw Error('Maximum 100 keys per read');
      reads.push(key);
      if (Array.isArray(key)) return new Map(key.map(k => [k, store.get(k) ?? null]));
      if (!store.has(key)) return null;
      const text = store.get(key);
      return type === 'arrayBuffer' ? new TextEncoder().encode(text).buffer : text;
    },
    async put(key, value, options = {}) {
      store.set(key, String(value));
      metadata.set(key, structuredClone(options.metadata ?? null));
    },
    async delete(key) {
      store.delete(key);
      metadata.delete(key);
    },
    async list({ prefix = '', limit = 1000, cursor } = {}) {
      const remaining = [...store.keys()]
        .filter(k => k.startsWith(prefix) && (!cursor || k > cursor)).sort();
      const names = remaining.slice(0, Math.min(pageSize, limit));
      const complete = names.length === remaining.length;
      return {
        keys: names.map(name => ({ name, metadata: structuredClone(metadata.get(name) ?? null) })),
        list_complete: complete,
        cursor: complete ? undefined : names.at(-1),
      };
    },
  };
}
