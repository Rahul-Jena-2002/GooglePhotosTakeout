export const prerender = false;
import type { APIRoute } from 'astro';
import { hasCrossOriginHeader, jsonResponse as json, readJsonObject } from '../../lib/api/apiResponse';
import { env } from 'cloudflare:workers';
import { getGoogleAuthToken } from '../../lib/api/googleServiceAccount';
import { isValidInviteId, readInviteIdentity } from '../../lib/api/inviteIdentity';
import { inviteRateLimitResponse } from '../../lib/api/clientRateLimit';

export const POST: APIRoute = async ({ request }) => {
  if (hasCrossOriginHeader(request)) return json(403, { error: 'Cross-origin requests are not supported.' });
  try {
    const authHeader = request.headers.get('authorization') || '';
    if (!authHeader.startsWith('Bearer ')) {
      return json(401, { error: 'Missing or invalid authorization header.' });
    }

    if (import.meta.env.PROD) {
      const limited = await inviteRateLimitResponse(request, env.INVITE_RATE_LIMIT);
      if (limited) return limited;
    }

    const idToken = authHeader.split('Bearer ')[1];
    let inviteId: unknown;
    try {
      ({ inviteId } = await readJsonObject(request, 8 * 1024));
    } catch (error) {
      return error instanceof RangeError
        ? json(413, { error: 'Request body too large' })
        : json(400, { error: 'Invalid JSON body' });
    }

    if (!isValidInviteId(inviteId)) {
      return json(400, { error: 'Invalid invitation ID.' });
    }

    const runtimeEnv = env as any;
    const serviceAccountStr =
      (env as any)?.FIREBASE_SERVICE_ACCOUNT ||
      runtimeEnv?.FIREBASE_SERVICE_ACCOUNT ||
      (import.meta as any).env?.FIREBASE_SERVICE_ACCOUNT ||
      (typeof process !== 'undefined' ? process.env.FIREBASE_SERVICE_ACCOUNT : undefined);
    if (!serviceAccountStr) {
      return json(500, { error: 'Server configuration error: missing service account credentials.' });
    }

    const serviceAccount = JSON.parse(serviceAccountStr);
    const projectId = serviceAccount.project_id || 'takeout-fix';

    // Step A: Fetch the invitation document from Firestore REST API using the user's ID token.
    const inviteUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/adminInvites/${inviteId}`;
    const userHeaders = {
      'Authorization': `Bearer ${idToken}`,
      'Content-Type': 'application/json'
    };

    const inviteRes = await fetch(inviteUrl, { headers: userHeaders, redirect: 'manual', signal: AbortSignal.timeout(8000) });
    if (!inviteRes.ok) {
      return json(inviteRes.status >= 300 && inviteRes.status < 400 ? 502 : inviteRes.status, { error: 'Access denied or invitation not found.' });
    }

    const inviteDoc = await inviteRes.json();
    const inviteFields = inviteDoc.fields;
    const status = inviteFields.status?.stringValue;

    if (status !== 'pending') {
      return json(400, { error: `This invitation is already ${status}.` });
    }

    const identity = readInviteIdentity(idToken);
    const inviteEmail = inviteFields.email?.stringValue;
    if (!identity || typeof inviteEmail !== 'string' || identity.email.toLowerCase() !== inviteEmail.toLowerCase()) {
      return json(403, { error: 'Use the verified email address on this invitation.' });
    }

    const now = Date.now();

    // Step B: Generate Service Account Auth Token to write with admin credentials
    const adminToken = await getGoogleAuthToken(serviceAccount);
    const adminHeaders = {
      'Authorization': `Bearer ${adminToken}`,
      'Content-Type': 'application/json'
    };

    // Update invitation document status to declined
    if (typeof inviteDoc.updateTime !== 'string') return json(500, { error: 'Invitation version unavailable.' });
    const updateInviteUrl = `${inviteUrl}?updateMask.fieldPaths=status&updateMask.fieldPaths=declinedAt&currentDocument.updateTime=${encodeURIComponent(inviteDoc.updateTime)}`;
    const updateInviteBody = {
      fields: {
        status: { stringValue: 'declined' },
        declinedAt: { integerValue: String(now) }
      }
    };
    const updateInviteRes = await fetch(updateInviteUrl, {
      method: 'PATCH',
      redirect: 'manual',
      signal: AbortSignal.timeout(8000),
      headers: adminHeaders,
      body: JSON.stringify(updateInviteBody)
    });
    if (!updateInviteRes.ok) {
      return json(500, { error: 'Failed to decline invitation. Please try again.' });
    }

    return json(200, { success: true, message: 'Invitation declined successfully.' });
  } catch (err: unknown) {
    console.error('[decline-invite] Request failed:', err instanceof Error ? err.name : typeof err);
    return json(500, { error: 'ServerError', message: 'Invitation could not be declined. Please try again.' });
  }
};
