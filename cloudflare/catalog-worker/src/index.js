// Serves the BetaScout beta catalog from KV (read-only, public, cached) and
// accepts crowd-sourced discovery hints. Hints are only candidates: nothing
// reaches the published catalog until the harvester's gplayapi verification
// confirms it, which is why the intake needs no submitter identity.

import { parseHintRequest, readBodyCapped, MAX_BODY_BYTES } from './hints.js';
import { catalogResponse, knownNames, refreshLegacyIndex } from './catalog.js';
import { addHints, listHints, consumeHints } from './store.js';

// Abuse damping for the unauthenticated intake: a device reports each package
// once, so a real user needs a handful of posts per day — sustained volume is
// either a bug loop or deliberate flooding of the verify queue.
const GLOBAL_DAILY_PACKAGE_LIMIT = 5000;

/**
 * Global daily package budget as a single Durable Object: unlike KV, one
 * object processes its requests serially, so check-and-spend is atomic and a
 * distributed flood cannot race past the limit. It stores only the day number
 * and a count — never any submitter information.
 */
export class HintBudget {
  constructor(state) {
    this.state = state;
  }

  async fetch(request) {
    const { day, count, limit } = await request.json();
    let budget = (await this.state.storage.get('budget')) ?? { day, spent: 0 };
    if (budget.day !== day) budget = { day, spent: 0 };
    if (new URL(request.url).pathname === '/refund') {
      // Gives back budget spent on hints a failed database write never stored, so a
      // storage incident cannot burn the whole day's budget on retries.
      budget.spent = Math.max(0, budget.spent - count);
      await this.state.storage.put('budget', budget);
      return Response.json({ allowed: true });
    }
    if (budget.spent + count > limit) return Response.json({ allowed: false });
    budget.spent += count;
    await this.state.storage.put('budget', budget);
    return Response.json({ allowed: true });
  }
}

async function handleHintPost(request, env) {
  // Per-source damping through the platform's Rate Limiting binding. The app
  // neither stores nor logs the address: it is only passed as the limiter key
  // and never written to KV, the budget object or anywhere else we read —
  // PRIVACY.md promises "no IP logging on the server". A missing binding
  // degrades open rather than breaking the intake.
  const source = request.headers.get('cf-connecting-ip') ?? 'unknown';
  const limit = await env.HINT_LIMITER?.limit({ key: source });
  if (limit && !limit.success) return new Response(null, { status: 429 });

  // A declared oversized body is refused before buffering; a body that arrives
  // oversized anyway (missing or lying Content-Length) is cut off while
  // streaming, so no more than the cap is ever held in memory or parsed.
  const declaredLength = Number(request.headers.get('content-length'));
  if (declaredLength > MAX_BODY_BYTES) return new Response(null, { status: 413 });
  const bodyText = await readBodyCapped(request, MAX_BODY_BYTES);
  if (bodyText === null) return new Response(null, { status: 413 });

  const result = parseHintRequest(bodyText);
  if (result.status !== 204) return new Response(null, { status: result.status });
  const known = await knownNames(env.CATALOG);
  const accepted = result.accepted.filter(name => !known.has(name));
  if (!accepted.length) return new Response(null, { status: 204 });

  const day = Math.floor(Date.now() / 86_400_000);
  // Fail closed: a missing binding or an overloaded/unreachable budget
  // object answers 503 instead of accepting unbudgeted hints — a flood
  // hammering the object must not waive the very limit that stops it.
  // Devices do not mark non-2xx batches reported, so a real submission
  // simply retries after a later scan; nothing is lost.
  let allowed;
  try {
    const stub = env.HINT_BUDGET.get(env.HINT_BUDGET.idFromName('global'));
    const spend = await stub.fetch('https://hint-budget/spend', {
      method: 'POST',
      body: JSON.stringify({
        day,
        count: accepted.length,
        limit: GLOBAL_DAILY_PACKAGE_LIMIT,
      }),
    });
    allowed = (await spend.json()).allowed;
  } catch {
    return new Response(null, { status: 503 });
  }
  if (!allowed) return new Response(null, { status: 429 });

  try {
    await addHints(env.HINTS, accepted, day);
  } catch {
    // The entire SQL statement rolled back. Refund the debit for every name.
    try {
      const stub = env.HINT_BUDGET.get(env.HINT_BUDGET.idFromName('global'));
      await stub.fetch('https://hint-budget/refund', {
        method: 'POST',
        body: JSON.stringify({ day, count: accepted.length }),
      });
    } catch {
      // Best effort: an unrefunded debit expires on the next UTC day.
    }
    return new Response(null, { status: 500 });
  }
  return new Response(null, { status: 204 });
}

/** Raw hints are not publicly readable; only the harvester holds the token. */
function authorized(request, env) {
  return Boolean(env.HINTS_TOKEN) &&
    request.headers.get('authorization') === `Bearer ${env.HINTS_TOKEN}`;
}

function requireToken(request, env, handler) {
  if (!env.HINTS_TOKEN) return new Response('hints token not configured', { status: 503 });
  if (!authorized(request, env)) return new Response('unauthorized', { status: 401 });
  return handler();
}

async function handleHintList(env) {
  await refreshLegacyIndex(env.CATALOG);
  return Response.json({ hints: await listHints(env.HINTS, env.CATALOG) });
}

async function handleHintConsume(request, env) {
  let packages;
  try {
    packages = JSON.parse(await request.text())?.packages;
  } catch {
    // Falls through to the array check below.
  }
  if (!Array.isArray(packages)) return new Response(null, { status: 400 });
  await refreshLegacyIndex(env.CATALOG);
  await consumeHints(env.HINTS, env.CATALOG, packages);
  return new Response(null, { status: 204 });
}

async function route(request, env) {
  const { pathname } = new URL(request.url);
  if (pathname === '/hints') {
    if (request.method === 'POST') return handleHintPost(request, env);
    if (request.method === 'GET') return requireToken(request, env, () => handleHintList(env));
  } else if (pathname === '/hints/consume') {
    if (request.method === 'POST') {
      return requireToken(request, env, () => handleHintConsume(request, env));
    }
  } else if (request.method === 'GET' || request.method === 'HEAD') {
    return catalogResponse(request, env.CATALOG, pathname === '/v3/catalog.json');
  }
  return new Response('Method Not Allowed', { status: 405 });
}

export default {
  async fetch(request, env) {
    let response;
    try {
      response = await route(request, env);
    } catch {
      response = new Response(null, { status: 503 });
    }
    if (!response.headers.has('cache-control')) response.headers.set('cache-control', 'no-store');
    return response;
  },
};
