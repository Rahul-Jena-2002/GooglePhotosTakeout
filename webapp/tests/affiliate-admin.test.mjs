import { test } from 'node:test';
import assert from 'node:assert/strict';
import { authorizeAdminRequest } from '../src/lib/api/adminAuthorization.ts';

const request = token => new Request('https://example.test/api/extract-metadata', {
  headers: token ? { Authorization: `Bearer ${token}` } : {}
});

test('emulator mode uses only the local identity and Firestore endpoints', async () => {
  const originalFetch = globalThis.fetch;
  const urls = [];
  globalThis.fetch = async (url, options) => {
    assert.equal(options.redirect, 'manual');
    urls.push(String(url));
    return urls.length === 1
      ? Response.json({ users: [{ localId: 'uid', email: 'admin@example.invalid', emailVerified: true }] })
      : Response.json({});
  };
  try {
    assert.equal(await authorizeAdminRequest(request('token'), 'test-key', true), 200);
    assert.ok(urls[0].startsWith('http://127.0.0.1:9099/identitytoolkit.googleapis.com/'));
    assert.equal(urls[1], 'http://127.0.0.1:8080/v1/projects/takeout-fix/databases/(default)/documents/adminApiAccess?pageSize=1');
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('fails closed when Firebase identity or role lookup redirects', async t => {
  const redirect = () => new Response(null, { status: 307, headers: { Location: 'https://other.example' } });
  const fetch = t.mock.method(globalThis, 'fetch', async (_url, options) => {
    assert.equal(options.redirect, 'manual');
    return redirect();
  });
  assert.equal(await authorizeAdminRequest(request('token'), 'key'), 503);
  assert.equal(fetch.mock.callCount(), 1);
  fetch.mock.mockImplementation(async (url, options) => {
    assert.equal(options.redirect, 'manual');
    return url.includes('accounts:lookup')
      ? Response.json({ users: [{ localId: 'uid', email: 'admin@example.invalid', emailVerified: true }] })
      : redirect();
  });
  assert.equal(await authorizeAdminRequest(request('token'), 'key'), 503);
  assert.equal(fetch.mock.callCount(), 3);
});

test('rejects missing credentials and fails closed without configuration', async () => {
  assert.equal(await authorizeAdminRequest(request(), 'key'), 401);
  assert.equal(await authorizeAdminRequest(request('token'), ''), 503);
});

test('requires a verified identity and a successful Firestore access check for every admin', async () => {
  const originalFetch = globalThis.fetch;
  try {
    let account = { localId: 'uid', email: 'other@example.invalid', emailVerified: true };
    let access = 200;
    let firestoreRequests = 0;
    globalThis.fetch = async (url, options) => {
      if (String(url).includes('identitytoolkit.googleapis.com')) return Response.json({ users: [account] });
      firestoreRequests++;
      assert.equal(options.headers.Authorization, 'Bearer token');
      return new Response(null, { status: access });
    };
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 200);
    account.emailVerified = false;
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 403);
    account.emailVerified = true;
    access = 403;
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 403);
    account = { localId: 'uid', email: 'rahuljena.dev@gmail.com', emailVerified: false };
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 403);
    account.emailVerified = true;
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 403);
    access = 404;
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 503);
    access = 200;
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 200);
    account.disabled = true;
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 403);
    account.disabled = false;
    account.localId = '../invalid';
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 401);
    assert.equal(firestoreRequests, 5);
    globalThis.fetch = async () => new Response(null, { status: 401 });
    assert.equal(await authorizeAdminRequest(request('bad-token'), 'key'), 401);
    globalThis.fetch = async () => { throw new Error('offline'); };
    assert.equal(await authorizeAdminRequest(request('token'), 'key'), 503);
  } finally {
    globalThis.fetch = originalFetch;
  }
});
