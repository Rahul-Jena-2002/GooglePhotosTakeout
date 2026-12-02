export const prerender = false;
import type { APIRoute } from 'astro';
import { env } from 'cloudflare:workers';
import { jsonResponse } from '../../lib/api/apiResponse';
import { authorizeAdminRequest } from '../../lib/api/adminAuthorization';

const KV_KEY = 'app_config:global';
const CACHE_TTL_MS = 5 * 60 * 1000; // 5 minutes: ~288 Firestore reads/day max

async function fetchFromFirestore(projectId: string): Promise<Record<string, any> | null> {
  const url = `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/databases/(default)/documents/settings/global`;
  const res = await fetch(url, { headers: { Accept: 'application/json' } });
  if (!res.ok) return null;
  const doc = (await res.json()) as { fields?: Record<string, any> };
  if (!doc || !doc.fields) return null;
  return {
    fields: doc.fields,
    syncedAt: Date.now(),
    source: 'firestore',
  };
}

async function readFromStore(): Promise<Record<string, any> | null> {
  const db = (env as any).DB;
  if (db) {
    try {
      const row = await db.prepare('SELECT payload, updated_at FROM app_config WHERE id = ?1').bind('global').first();
      if (row?.payload) {
        return JSON.parse(String(row.payload));
      }
    } catch {
      // Table not initialized yet or D1 unavailable; fall through to KV.
    }
  }
  const kv = (env as any).SESSION;
  if (kv) {
    try {
      const raw = await kv.get(KV_KEY);
      if (raw) return JSON.parse(raw);
    } catch {
      // Ignore KV parse/read issues and refresh from Firestore.
    }
  }
  return null;
}

async function writeToStore(payload: Record<string, any>): Promise<void> {
  const serialized = JSON.stringify(payload);
  const db = (env as any).DB;
  if (db) {
    try {
      await db
        .prepare('CREATE TABLE IF NOT EXISTS app_config (id TEXT PRIMARY KEY, payload TEXT NOT NULL, updated_at INTEGER NOT NULL)')
        .run();
      await db
        .prepare('INSERT INTO app_config (id, payload, updated_at) VALUES (?1, ?2, ?3) ON CONFLICT(id) DO UPDATE SET payload = excluded.payload, updated_at = excluded.updated_at')
        .bind('global', serialized, Date.now())
        .run();
    } catch {
      // Non-fatal if D1 is not bound or schema not ready.
    }
  }
  const kv = (env as any).SESSION;
  if (kv) {
    try {
      await kv.put(KV_KEY, serialized);
    } catch {
      // Non-fatal KV write error.
    }
  }
}

function getProjectId(): string {
  return (env as any).PUBLIC_FIREBASE_PROJECT_ID || import.meta.env.PUBLIC_FIREBASE_PROJECT_ID || 'takeout-fix';
}

export const GET: APIRoute = async () => {
  try {
    const cached = await readFromStore();
    if (cached && typeof cached.syncedAt === 'number' && Date.now() - cached.syncedAt < CACHE_TTL_MS && cached.fields) {
      return new Response(JSON.stringify({ ...cached, cache: 'hit' }), {
        status: 200,
        headers: {
          'Content-Type': 'application/json',
          'Cache-Control': 'public, max-age=30, s-maxage=60',
        },
      });
    }

    const fresh = await fetchFromFirestore(getProjectId());
    if (fresh) {
      await writeToStore(fresh);
      return new Response(JSON.stringify({ ...fresh, cache: 'refreshed' }), {
        status: 200,
        headers: {
          'Content-Type': 'application/json',
          'Cache-Control': 'public, max-age=30, s-maxage=60',
        },
      });
    }

    if (cached?.fields) {
      return new Response(JSON.stringify({ ...cached, cache: 'stale-fallback' }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }

    return jsonResponse(503, { error: 'Global app configuration unavailable.' });
  } catch {
    return jsonResponse(500, { error: 'Failed to load app configuration.' });
  }
};

export const POST: APIRoute = async ({ request }) => {
  try {
    const status = await authorizeAdminRequest(
      request,
      (env as any).PUBLIC_FIREBASE_API_KEY || import.meta.env.PUBLIC_FIREBASE_API_KEY,
      import.meta.env.DEV && import.meta.env.PUBLIC_FIREBASE_USE_LIVE !== 'true'
    );
    if (status !== 200) {
      return jsonResponse(status, { error: status === 503 ? 'Authorization service unavailable.' : 'Access denied.' });
    }

    const fresh = await fetchFromFirestore(getProjectId());
    if (!fresh) {
      return jsonResponse(502, { error: 'Could not read settings/global from Firestore.' });
    }
    await writeToStore(fresh);
    return jsonResponse(200, { ok: true, syncedAt: fresh.syncedAt });
  } catch {
    return jsonResponse(500, { error: 'Failed to synchronize app configuration.' });
  }
};
