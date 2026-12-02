export const prerender = false;
import type { APIRoute } from 'astro';
import { env } from 'cloudflare:workers';
import { hasCrossOriginHeader, jsonResponse, isAuthorizedRequest, readJsonObject } from '../../lib/api/apiResponse';
import { fetchDodoDiscounts, requestDodo, resolveDodoHost } from '../../lib/dodo/client';
import { paymentSyncRateLimitResponse } from '../../lib/api/clientRateLimit';
import { authorizeAdminRequest } from '../../lib/api/adminAuthorization';

async function createDiscount(dodoHost: string, dodoApiKey: string, body: any): Promise<{ statusCode: number; body: string }> {
  const res = await requestDodo(dodoHost, '/discounts', dodoApiKey, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  });
  return { statusCode: res.status, body: await res.text() };
}

async function patchDiscount(dodoHost: string, dodoApiKey: string, discountId: string, body: any): Promise<{ statusCode: number; body: string }> {
  const res = await requestDodo(dodoHost, `/discounts/${encodeURIComponent(discountId)}`, dodoApiKey, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  });
  return { statusCode: res.status, body: await res.text() };
}

export const POST: APIRoute = async ({ request }) => {
  if (hasCrossOriginHeader(request)) return jsonResponse(403, { error: 'Cross-origin requests are not supported.' });
  try {
    const GATEWAY_API_KEY = (env as any).GATEWAY_API_KEY || import.meta.env.GATEWAY_API_KEY || '';
    if (!isAuthorizedRequest(request, {}, GATEWAY_API_KEY)) {
      return jsonResponse(401, { error: 'Unauthorized' });
    }
    const status = await authorizeAdminRequest(request, env.PUBLIC_FIREBASE_API_KEY || import.meta.env.PUBLIC_FIREBASE_API_KEY,
      import.meta.env.DEV && import.meta.env.PUBLIC_FIREBASE_USE_LIVE !== 'true');
    if (status !== 200) return jsonResponse(status, { error: status === 503 ? 'Authorization service unavailable.' : 'Access denied.' });
    if (import.meta.env.PROD) {
      const limited = await paymentSyncRateLimitResponse(env.PAYMENT_SYNC_RATE_LIMIT);
      if (limited) return limited;
    }

    let payload: any = {};
    try {
      payload = await readJsonObject(request);
    } catch (error) {
      if (error instanceof RangeError) return jsonResponse(413, { error: 'Request body too large' });
      return jsonResponse(400, { error: 'Invalid JSON body' });
    }

    const { coupon, targets } = payload;
    if (!coupon || !targets || !Array.isArray(targets)) {
      return jsonResponse(400, { error: 'coupon object and targets array are required.' });
    }

    if (coupon.discountType !== 'PERCENTAGE') {
      return jsonResponse(400, { error: 'Only PERCENTAGE-based discounts are supported by Dodo Payments.' });
    }

    const dodoTestModeVal = (env as any).DODO_TEST_MODE || import.meta.env.DODO_TEST_MODE;
    const testMode = payload.testMode !== undefined
      ? Boolean(payload.testMode)
      : (dodoTestModeVal === 'true' || dodoTestModeVal === true);

    const dodoApiKey = String(payload.dodoApiKey || payload.apiKey || (testMode
      ? ((env as any).DODO_TEST_API_KEY || import.meta.env.DODO_TEST_API_KEY)
      : ((env as any).DODO_API_KEY || import.meta.env.DODO_API_KEY)) || '').trim();

    if (!dodoApiKey) {
      return jsonResponse(400, { error: `Dodo API key not configured (${testMode ? 'DODO_TEST_API_KEY' : 'DODO_API_KEY'}).` });
    }

    const { host: dodoHost } = resolveDodoHost(dodoApiKey, testMode);
    if (import.meta.env.DEV && dodoHost === 'live.dodopayments.com') {
      return jsonResponse(403, { error: 'Local development requires Dodo test mode and test credentials.' });
    }

    // Retrieve active discounts from Dodo
    let dodoDiscountsList: any[];
    try {
      dodoDiscountsList = await fetchDodoDiscounts(dodoHost, dodoApiKey);
    } catch {
      return jsonResponse(502, { error: 'Could not check existing discounts. No coupons were changed.' });
    }

    const results = [];
    for (const target of targets) {
      const { regionCode, planCode, productId } = target;
      if (!productId) {
        results.push({ regionCode, planCode, status: 'FAILED', error: 'No productId provided for target' });
        continue;
      }

      const existingDiscount = dodoDiscountsList.find((d: any) =>
        String(d.code).toUpperCase() === String(coupon.couponCode).toUpperCase() &&
        (Array.isArray(d.restricted_to) ? d.restricted_to.includes(productId) : d.restricted_to === productId)
      );

      const dodoDiscountId = existingDiscount ? (existingDiscount.id || existingDiscount.discount_id) : null;

      let expiresAt: string | null = null;
      if (coupon.validUntil) {
        const d = new Date(coupon.validUntil);
        if (!isNaN(d.getTime())) expiresAt = d.toISOString();
      }

      const discountPayload = {
        code: coupon.couponCode,
        type: 'percentage',
        amount: Math.round(Number(coupon.discountValue || 0) * 100),
        restricted_to: [productId],
        usage_limit: coupon.usageLimit ? Number(coupon.usageLimit) : null,
        expires_at: expiresAt,
        name: coupon.title || coupon.couponCode,
        metadata: { couponId: coupon.id }
      };

      try {
        let apiResp;
        if (dodoDiscountId) {
          apiResp = await patchDiscount(dodoHost, dodoApiKey, dodoDiscountId, discountPayload);
        } else {
          apiResp = await createDiscount(dodoHost, dodoApiKey, discountPayload);
        }

        let parsed: any = {};
        try { parsed = JSON.parse(apiResp.body); } catch (_) {}

        const isSuccess = apiResp.statusCode < 300;
        const finalDiscountId = parsed.id || parsed.discount_id || dodoDiscountId || null;

        results.push({
          regionCode,
          planCode,
          productId,
          dodoCouponId: finalDiscountId,
          status: isSuccess ? 'SUCCESS' : 'FAILED',
          response: `Dodo returned HTTP ${apiResp.statusCode}.`
        });
      } catch {
        results.push({ regionCode, planCode, productId, status: 'FAILED', error: 'Could not sync the discount with Dodo.' });
      }
    }

    return jsonResponse(200, { success: true, couponId: coupon.id, results });

  } catch (err: unknown) {
    console.error('[sync-coupon] Request failed:', err instanceof Error ? err.name : typeof err);
    return jsonResponse(500, { error: 'ServerError', message: 'Coupon synchronization failed. Please try again.' });
  }
};
