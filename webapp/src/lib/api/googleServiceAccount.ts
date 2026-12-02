const TOKEN_URL = 'https://oauth2.googleapis.com/token';
const SIGNING_ALGORITHM = 'RSASSA-PKCS1-v1_5';

function base64Url(binary: string): string {
  return btoa(binary).replace(/=+$/, '').replaceAll('+', '-').replaceAll('/', '_');
}

export async function getGoogleAuthToken(serviceAccount: { client_email?: unknown; private_key?: unknown } | null): Promise<string> {
  const email = serviceAccount?.client_email;
  const privateKey = serviceAccount?.private_key;
  if (typeof email !== 'string' || !email.trim() || typeof privateKey !== 'string' || !privateKey.trim()) {
    throw new Error('Google service account is incomplete.');
  }

  const now = Math.floor(Date.now() / 1000);
  const claims = { iss: email, sub: email, aud: TOKEN_URL, scope: 'https://www.googleapis.com/auth/datastore', iat: now, exp: now + 3600 };
  const unsigned = `${base64Url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }))}.${base64Url(JSON.stringify(claims))}`;
  const pem = privateKey.replaceAll(String.raw`\n`, '\n')
    .replace('-----BEGIN PRIVATE KEY-----', '')
    .replace('-----END PRIVATE KEY-----', '')
    .replace(/\s/g, '');
  const key = await crypto.subtle.importKey('pkcs8', Uint8Array.from(atob(pem), char => char.charCodeAt(0)), {
    name: SIGNING_ALGORITHM, hash: 'SHA-256',
  }, false, ['sign']);
  const signature = await crypto.subtle.sign(SIGNING_ALGORITHM, key, new TextEncoder().encode(unsigned));
  const assertion = `${unsigned}.${base64Url(String.fromCharCode(...new Uint8Array(signature)))}`;
  const response = await fetch(TOKEN_URL, {
    method: 'POST',
    redirect: 'manual',
    signal: AbortSignal.timeout(8000),
    body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion }),
  });
  if (!response.ok) throw new Error(`Google token exchange failed with HTTP ${response.status}.`);
  const { access_token: token } = await response.json() ?? {};
  if (typeof token !== 'string' || !token.trim()) throw new Error('Google token exchange returned no access token.');
  return token;
}
