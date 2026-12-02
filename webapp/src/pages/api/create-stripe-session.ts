export const prerender = false;
import type { APIRoute } from 'astro';
import { hasCrossOriginHeader, jsonResponse as json, readJsonObject, type JsonRecord } from '../../lib/api/apiResponse';

import { env } from 'cloudflare:workers';
import { resolveGatewayBase } from '../../lib/api/gatewayUrl';
import { checkoutRateLimitResponse } from '../../lib/api/clientRateLimit';

export const POST: APIRoute = async ({ request }) => {
  if (hasCrossOriginHeader(request)) return json(403, { error: 'Cross-origin checkout is not supported' });
  const authorization = request.headers.get('authorization');
  if (!authorization || !/^Bearer \S+$/.test(authorization)) {
    return json(401, { error: 'Sign in before starting checkout.' });
  }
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

    const targetUrl = `${String(CF_BASE).replace(/\/$/, '')}/create-stripe-session`;

    const upstream = await fetch(targetUrl, {
      method: 'POST',
      redirect: 'manual',
      signal: AbortSignal.timeout(15000),
      headers: {
        'Content-Type': 'application/json',
        Authorization: authorization
      },
      body: JSON.stringify({ priceId: payload.priceId })
    });

    if ((upstream.status >= 300 && upstream.status < 400) || upstream.status >= 500) {
      return json(502, { error: 'ProxyError', message: 'Checkout is unavailable. Please try again later.' });
    }

    const text = await upstream.text();
    const contentType = upstream.headers.get('content-type') || 'application/json';

    return new Response(text, {
      status: upstream.status,
      headers: {
        'Content-Type': contentType,
        'Cache-Control': 'no-store'
      }
    });
  } catch (err: unknown) {
    console.error('[create-stripe-session] Request failed:', err instanceof Error ? err.name : typeof err);
    return json(500, {
      error: 'ProxyError',
      message: 'Checkout is unavailable. Please try again later.'
    });
  }
};
