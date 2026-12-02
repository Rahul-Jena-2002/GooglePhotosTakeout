import { hasCrossOriginHeader, jsonResponse, readJsonObject } from './apiResponse.ts';
import { checkClientRateLimit } from './clientRateLimit.ts';
import { getGoogleAuthToken } from './googleServiceAccount.ts';

const categories = new Set(['general', 'feature', 'bug', 'praise']);

export async function submitFeedback(request: Request, options: {
  useEmulators: boolean;
  limiter?: Parameters<typeof checkClientRateLimit>[1];
  apiKey?: string;
  projectId?: string;
  serviceAccountJson?: string;
}): Promise<Response> {
  if (hasCrossOriginHeader(request)) return jsonResponse(403, { error: 'Cross-origin feedback is unavailable.' });
  const mediaType = request.headers.get('Content-Type')?.split(';', 1)[0].trim().toLowerCase();
  if (mediaType !== 'application/json') return jsonResponse(415, { error: 'Feedback requests must use JSON.' });
  if (!options.useEmulators) {
    const status = await checkClientRateLimit(request, options.limiter);
    if (status !== 200) {
      const response = jsonResponse(status, { error: status === 429 ? 'Too many submissions. Try again shortly.' : 'Feedback is temporarily unavailable.' });
      if (status === 429) response.headers.set('Retry-After', '60');
      return response;
    }
  }

  let body;
  try {
    body = await readJsonObject(request, 32 * 1024);
  } catch (error) {
    return error instanceof RangeError
      ? jsonResponse(413, { error: 'Request body too large.' })
      : jsonResponse(400, { error: 'Invalid feedback.' });
  }
  const { rating, category } = body;
  const message = typeof body.message === 'string' ? body.message.trim() : '';
  if (typeof rating !== 'number' || !Number.isInteger(rating) || rating < 1 || rating > 5
    || typeof category !== 'string' || !categories.has(category) || !message || message.length > 4000) {
    return jsonResponse(400, { error: 'Choose a valid rating, category, and message.' });
  }

  const authorization = request.headers.get('Authorization');
  const token = authorization?.match(/^Bearer ([^\s]+)$/)?.[1];
  if (authorization !== null && (!token || token.length > 8192)) return jsonResponse(401, { error: 'Invalid sign-in session.' });

  try {
    let uid = 'anonymous', email = 'anonymous', displayName = 'Anonymous User';
    if (token) {
      if (!options.apiKey) return jsonResponse(503, { error: 'Feedback is temporarily unavailable.' });
      const identityOrigin = options.useEmulators ? 'http://127.0.0.1:9099/identitytoolkit.googleapis.com' : 'https://identitytoolkit.googleapis.com';
      const identity = await fetch(
        `${identityOrigin}/v1/accounts:lookup?key=${encodeURIComponent(options.apiKey)}`, {
          method: 'POST', redirect: 'manual', signal: AbortSignal.timeout(5000),
          headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ idToken: token }),
        },
      );
      if ([400, 401, 403].includes(identity.status)) return jsonResponse(401, { error: 'Invalid sign-in session.' });
      if (!identity.ok) return jsonResponse(503, { error: 'Feedback is temporarily unavailable.' });
      const account = (await identity.json())?.users?.[0];
      if (account?.disabled || typeof account?.localId !== 'string' || !account.localId || account.localId.length > 128) {
        return jsonResponse(401, { error: 'Invalid sign-in session.' });
      }
      uid = account.localId;
      if (account.emailVerified === true && typeof account.email === 'string' && account.email.length <= 320) email = account.email;
      if (typeof account.displayName === 'string' && account.displayName.trim()) displayName = account.displayName.trim().slice(0, 200);
    }

    const credentials = options.useEmulators ? null : JSON.parse(options.serviceAccountJson || 'null');
    const projectId = options.useEmulators ? options.projectId : credentials?.project_id;
    if (typeof projectId !== 'string' || !/^[a-z][a-z0-9-]{4,62}$/.test(projectId)) {
      return jsonResponse(503, { error: 'Feedback is temporarily unavailable.' });
    }
    const accessToken = options.useEmulators ? 'owner' : await getGoogleAuthToken(credentials);
    const firestoreOrigin = options.useEmulators ? 'http://127.0.0.1:8080' : 'https://firestore.googleapis.com';
    const saved = await fetch(`${firestoreOrigin}/v1/projects/${projectId}/databases/(default)/documents/feedback`, {
      method: 'POST', redirect: 'manual', signal: AbortSignal.timeout(8000),
      headers: { Authorization: `Bearer ${accessToken}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({ fields: {
        uid: { stringValue: uid }, email: { stringValue: email }, displayName: { stringValue: displayName },
        rating: { integerValue: String(rating) }, category: { stringValue: category }, message: { stringValue: message },
        createdAt: { integerValue: String(Date.now()) },
      } }),
    });
    return saved.ok ? jsonResponse(201, { success: true }) : jsonResponse(503, { error: 'Feedback could not be saved.' });
  } catch {
    return jsonResponse(503, { error: 'Feedback is temporarily unavailable.' });
  }
}
