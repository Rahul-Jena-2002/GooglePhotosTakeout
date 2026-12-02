export const prerender = false;
import type { APIRoute } from 'astro';
import { hasCrossOriginHeader, jsonResponse as json, readJsonObject, type JsonRecord } from '../../lib/api/apiResponse';

import { env } from 'cloudflare:workers';
import { resolveGatewayBase } from '../../lib/api/gatewayUrl';
import { checkoutRateLimitResponse } from '../../lib/api/clientRateLimit';

export const POST: APIRoute = async ({ request }) => {
  if (hasCrossOriginHeader(request)) return json(403, { error: 'Cross-origin checkout is not supported' });
  if (import.meta.env.PROD) {
    const limited = await checkoutRateLimitResponse(request, env.CHECKOUT_RATE_LIMIT);
    if (limited) return limited;
  }
  try {
    let payload: JsonRecord;
    try {
      payload = await readJsonObject(request);
    } catch (error) {
      if (error instanceof RangeError) return json(413, { error: 'Request body too large' });
      return json(400, { error: 'Invalid JSON body' });
    }

    const CF_BASE = resolveGatewayBase((env as any).CLOUD_FUNCTION_URL || import.meta.env.CLOUD_FUNCTION_URL, import.meta.env.DEV);

    const targetUrl = `${String(CF_BASE).replace(/\/$/, '')}/create-dodo-upgrade-discount`;

    // Forward the authorization header containing the user's Firebase ID Token
    const authHeader = request.headers.get('authorization') || '';

    const upstream = await fetch(targetUrl, {
      method: 'POST',
      redirect: 'manual',
      signal: AbortSignal.timeout(15000),
      headers: {
        'Content-Type': 'application/json',
        ...(authHeader ? { Authorization: authHeader } : {})
      },
      body: JSON.stringify(payload)
    });

    if ((upstream.status >= 300 && upstream.status < 400) || upstream.status >= 500) {
      return json(502, { error: 'ProxyError', message: 'Checkout is unavailable. Please try again later.' });
    }

    const text = await upstream.text();
    const headers = new Headers({
      'Content-Type': upstream.headers.get('content-type') || 'application/json'
    });
    const retryAfter = upstream.headers.get('Retry-After');
    if (upstream.status === 429 && retryAfter) headers.set('Retry-After', retryAfter);

    return new Response(text, {
      status: upstream.status,
      headers
    });
  } catch (err: unknown) {
    console.error('[create-dodo-upgrade-discount] Request failed:', err instanceof Error ? err.name : typeof err);
    return json(500, {
      error: 'ProxyError',
      message: 'Checkout is unavailable. Please try again later.'
    });
  }
};
