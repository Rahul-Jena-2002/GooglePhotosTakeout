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
    // This leverages Firestore security rules to verify that the user owns the email on the invite.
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
    const expiresAtStr = inviteFields.expiresAt?.timestampValue || inviteFields.expiresAt?.stringValue;
    const role = inviteFields.role?.stringValue;
    if (!['SUPER_ADMIN', 'ADMIN', 'SUPPORT', 'MODERATOR', 'DEVELOPER'].includes(role)) {
      return json(400, { error: 'Invalid invitation role.' });
    }

    if (status !== 'pending') {
      return json(400, { error: `This invitation is already ${status}.` });
    }

    const now = Date.now();
    const expiresAtMs = new Date(expiresAtStr).getTime();
    if (!Number.isFinite(expiresAtMs) || now >= expiresAtMs) {
      return json(400, { error: 'This invitation has expired.' });
    }

    // Step B: Decode user token to extract metadata (since we successfully authenticated it with Firestore)
    const identity = readInviteIdentity(idToken);
    const inviteEmail = inviteFields.email?.stringValue;
    if (!identity || typeof inviteEmail !== 'string' || identity.email.toLowerCase() !== inviteEmail.toLowerCase()) {
      return json(403, { error: 'Use the verified email address on this invitation.' });
    }
    const { uid: userId, email: userEmail, name: userName } = identity;

    // Step C: Generate Service Account Auth Token to write with admin credentials
    const adminToken = await getGoogleAuthToken(serviceAccount);
    const adminHeaders = {
      'Authorization': `Bearer ${adminToken}`,
      'Content-Type': 'application/json'
    };

    if (typeof inviteDoc.updateTime !== 'string') return json(500, { error: 'Invitation version unavailable.' });
    const documentRoot = `projects/${projectId}/databases/(default)/documents`;
    const commitUrl = `https://firestore.googleapis.com/v1/${documentRoot}:commit`;
    const commitRes = await fetch(commitUrl, {
      method: 'POST',
      redirect: 'manual',
      signal: AbortSignal.timeout(8000),
      headers: adminHeaders,
      body: JSON.stringify({ writes: [
        {
          update: { name: `${documentRoot}/adminInvites/${inviteId}`, fields: {
            status: { stringValue: 'accepted' }, acceptedAt: { integerValue: String(now) }, acceptedUid: { stringValue: userId }
          } },
          updateMask: { fieldPaths: ['status', 'acceptedAt', 'acceptedUid'] },
          currentDocument: { updateTime: inviteDoc.updateTime }
        },
        {
          update: { name: `${documentRoot}/admins/${userId}`, fields: {
            uid: { stringValue: userId }, email: { stringValue: userEmail }, displayName: { stringValue: userName },
            role: { stringValue: role }, status: { stringValue: 'online' }, lastSeen: { integerValue: String(now) }, createdAt: { integerValue: String(now) }
          } },
          currentDocument: { exists: false }
        },
        {
          update: { name: `${documentRoot}/users/${userId}`, fields: { isAdmin: { booleanValue: true } } },
          updateMask: { fieldPaths: ['isAdmin'] }
        }
      ] })
    });
    if (!commitRes.ok) {
      console.error('[accept-invite] Firestore commit failed:', commitRes.status);
      return json(500, { error: 'Invitation could not be accepted. Check its status or contact support.' });
    }

    return json(200, { success: true, message: 'Invitation accepted successfully.' });
  } catch (err: unknown) {
    console.error('[accept-invite] Request failed:', err instanceof Error ? err.name : typeof err);
    return json(500, { error: 'ServerError', message: 'Invitation could not be accepted. Please try again.' });
  }
};
