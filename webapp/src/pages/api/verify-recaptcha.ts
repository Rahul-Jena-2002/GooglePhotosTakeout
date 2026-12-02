export const prerender = false;
import type { APIRoute } from 'astro';
import { checkClientRateLimit } from '../../lib/api/clientRateLimit.ts';
import { hasCrossOriginHeader, jsonResponse, readJsonObject, type JsonRecord } from '../../lib/api/apiResponse.ts';

const RECAPTCHA_SITE_KEY = "6LdDpb4tAAAAADJHZzjrMIC-gvDXkAw0rhdgB5Sb";
const PROJECT_ID = "takeout-fix";

function assessmentResponse(status: number, data: JsonRecord) {
  const response = jsonResponse(status, data);
  response.headers.set('Cache-Control', 'no-store');
  if (status === 429) response.headers.set('Retry-After', '60');
  return response;
}

export const POST: APIRoute = async ({ request }) => {
  if (hasCrossOriginHeader(request)) {
    return assessmentResponse(403, { success: false, reason: 'Cross-origin assessment is not supported' });
  }
  try {
    if (import.meta.env?.PROD) {
      const { env } = await import('cloudflare:workers');
      const status = await checkClientRateLimit(request, env.RECAPTCHA_RATE_LIMIT);
      if (status !== 200) {
        return assessmentResponse(status, { success: false, reason: status === 429 ? 'Too many requests' : 'Assessment unavailable' });
      }
    }
    let body: JsonRecord;
    try {
      body = await readJsonObject(request, 32 * 1024);
    } catch (error) {
      return error instanceof RangeError
        ? assessmentResponse(413, { success: false, reason: 'Request body too large' })
        : assessmentResponse(400, { success: false, reason: 'Invalid JSON body' });
    }
    const { token, action } = body;

    if (typeof token !== 'string' || !token.trim()) {
      return assessmentResponse(400, { success: false, reason: 'Missing reCAPTCHA token' });
    }
    if (action !== undefined && typeof action !== 'string') {
      return assessmentResponse(400, { success: false, reason: 'Invalid reCAPTCHA action' });
    }

    const apiKey = process.env.RECAPTCHA_API_KEY?.trim();
    if (!apiKey) {
      return assessmentResponse(503, { success: false, reason: 'Assessment is not configured' });
    }

    const expectedAction = action || "submit";
    const assessmentUrl = `https://recaptchaenterprise.googleapis.com/v1/projects/${PROJECT_ID}/assessments?key=${encodeURIComponent(apiKey)}`;
    const assessmentRes = await fetch(assessmentUrl, {
      method: "POST",
      redirect: 'manual',
      signal: AbortSignal.timeout(8000),
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        event: {
          token,
          expectedAction,
          siteKey: RECAPTCHA_SITE_KEY
        }
      })
    });

    if (!assessmentRes.ok) {
      console.warn('[verify-recaptcha] Assessment request failed:', assessmentRes.status);
      return assessmentResponse(503, { success: false, reason: 'Assessment unavailable' });
    }

    const result = await assessmentRes.json();
    const tokenProps = result.tokenProperties || {};
    const riskAnalysis = result.riskAnalysis || {};

    const isValid = tokenProps.valid === true && tokenProps.action === expectedAction;

    return assessmentResponse(200, {
      success: isValid,
      score: riskAnalysis.score,
      reasons: riskAnalysis.reasons || [],
      action: tokenProps.action
    });
  } catch {
    console.error('[verify-recaptcha] Assessment could not be completed.');
    return assessmentResponse(503, { success: false, reason: 'Assessment error' });
  }
};
