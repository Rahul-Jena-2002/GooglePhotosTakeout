import { timingSafeEqual } from 'node:crypto';

export type JsonRecord = Record<string, unknown>;

export function hasCrossOriginHeader(request: Request): boolean {
  const origin = request.headers.get('Origin');
  return origin !== null && origin !== new URL(request.url).origin;
}

export function parseJsonObject(raw: string): JsonRecord {
  const value: unknown = JSON.parse(raw || '{}');
  if (value === null || typeof value !== 'object' || Array.isArray(value)) {
    throw new TypeError('Expected a JSON object');
  }
  return value as JsonRecord;
}

export async function readTextBody(request: Request, maxBytes = 1024 * 1024): Promise<string> {
  if (!request.body) return '';
  const reader = request.body.getReader();
  const decoder = new TextDecoder();
  let total = 0;
  let raw = '';
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel().catch(() => {});
        throw new RangeError('Request body too large');
      }
      raw += decoder.decode(value, { stream: true });
    }
    return raw + decoder.decode();
  } finally {
    reader.releaseLock();
  }
}

export async function readJsonObject(request: Request, maxBytes?: number): Promise<JsonRecord> {
  return parseJsonObject(await readTextBody(request, maxBytes));
}

export function jsonResponse(status: number, data: JsonRecord): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'Content-Type': 'application/json' }
  });
}

export function isAuthorizedRequest(
  request: Request,
  _payload: Record<string, any>,
  gatewayApiKey?: string
): boolean {
  if (!gatewayApiKey) return false; // Fail closed: unconfigured gateway secret must reject external callers

  const headerKey = request.headers.get('x-api-key') || request.headers.get('authorization')?.replace('Bearer ', '');
  if (!headerKey) return false;
  const a = Buffer.from(headerKey);
  const b = Buffer.from(gatewayApiKey);
  return a.length === b.length && timingSafeEqual(a, b);
}
