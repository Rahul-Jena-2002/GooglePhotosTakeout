import { jsonResponse } from './apiResponse.ts';

type RateLimiter = { limit: (options: { key: string }) => Promise<{ success: boolean }> };

export async function paymentSyncRateLimitResponse(limiter?: RateLimiter): Promise<Response | null> {
  let success: boolean | undefined;
  try {
    success = (await limiter?.limit({ key: 'payment-admin' }))?.success;
  } catch {
    success = undefined;
  }
  if (success === undefined) return jsonResponse(503, { error: 'Payment synchronization is temporarily unavailable.' });
  if (success) return null;
  const response = jsonResponse(429, { error: 'Too many payment sync requests. Try again shortly.' });
  response.headers.set('Retry-After', '60');
  return response;
}

export async function checkClientRateLimit(request: Request, limiter?: RateLimiter): Promise<200 | 429 | 503> {
  const clientIp = request.headers.get('CF-Connecting-IP');
  if (!clientIp || !limiter) return 503;
  try {
    return (await limiter.limit({ key: clientIp })).success ? 200 : 429;
  } catch {
    return 503;
  }
}

export async function checkoutRateLimitResponse(request: Request, limiter?: RateLimiter): Promise<Response | null> {
  const status = await checkClientRateLimit(request, limiter);
  if (status === 200) return null;
  const response = jsonResponse(status, {
    error: status === 429 ? 'Too many checkout requests. Try again shortly.' : 'Checkout is temporarily unavailable.'
  });
  if (status === 429) response.headers.set('Retry-After', '60');
  return response;
}

export async function inviteRateLimitResponse(request: Request, limiter?: RateLimiter): Promise<Response | null> {
  const status = await checkClientRateLimit(request, limiter);
  if (status === 200) return null;
  const response = jsonResponse(status, {
    error: status === 429 ? 'Too many invitation requests. Try again shortly.' : 'Invitation responses are temporarily unavailable.'
  });
  response.headers.set('Cache-Control', 'no-store');
  if (status === 429) response.headers.set('Retry-After', '60');
  return response;
}
