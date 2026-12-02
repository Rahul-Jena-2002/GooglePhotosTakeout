import { test } from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { sendDesktopAuth } from '../src/lib/desktopAuth.ts';

test('desktop handoff sends credentials only in the POST body and checks the response', async () => {
  const originalFetch = globalThis.fetch;
  const payload = { state: 'state', idToken: 'id-token', refreshToken: 'refresh-token' };
  try {
    globalThis.fetch = async (url, options) => {
      assert.equal(url, 'http://127.0.0.1:4321/callback');
      assert.equal(options.method, 'POST');
      assert.equal(options.redirect, 'error');
      assert.equal(options.credentials, 'omit');
      assert.equal(options.cache, 'no-store');
      assert.equal(options.referrerPolicy, 'no-referrer');
      assert.ok(options.signal instanceof AbortSignal);
      assert.deepEqual(JSON.parse(options.body), payload);
      return { ok: true };
    };
    await sendDesktopAuth('4321', payload);
    globalThis.fetch = async () => new Response(null, {
      status: 307, headers: { Location: 'https://example.invalid/callback' },
    });
    await assert.rejects(sendDesktopAuth('4321', payload));
    globalThis.fetch = async () => { throw new Error('offline'); };
    await assert.rejects(sendDesktopAuth('4321', payload));
    await assert.rejects(sendDesktopAuth('4321/path', payload));
    await assert.rejects(sendDesktopAuth('4321', { idToken: 'id-token' }));
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('desktop handoff never forwards the callback body on a redirect', async () => {
  const paths = [];
  const server = createServer((request, response) => {
    paths.push(request.url);
    request.resume();
    if (request.url === '/callback') {
      response.writeHead(307, { Location: '/other-path' });
    }
    response.end();
  });
  server.listen(0, '127.0.0.1');
  try {
    await once(server, 'listening');
    const port = String(server.address().port);
    await assert.rejects(sendDesktopAuth(port, {
      state: 'fixture-state',
      idToken: 'fixture-id-token',
      refreshToken: 'fixture-refresh-token',
    }));
    assert.deepEqual(paths, ['/callback']);
  } finally {
    await new Promise((resolve, reject) => server.close(error => error ? reject(error) : resolve()));
  }
});

test('desktop handoff validates the refresh token before contacting the app', async () => {
  const originalFetch = globalThis.fetch;
  let requests = 0;
  try {
    globalThis.fetch = async () => { requests++; return { ok: true }; };
    const payload = { state: 'fixture-state', idToken: 'fixture-id-token' };
    await assert.rejects(sendDesktopAuth('4321', payload), /Invalid desktop sign-in request/);
    await assert.rejects(sendDesktopAuth('4321', { ...payload, refreshToken: ' ' }), /Invalid desktop sign-in request/);
    assert.equal(requests, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});
