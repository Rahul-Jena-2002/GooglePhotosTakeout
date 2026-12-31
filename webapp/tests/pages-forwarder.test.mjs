import { test } from 'node:test';
import assert from 'node:assert/strict';
import forwarder from '../pages-forwarder/_worker.js';
import { readFileSync } from 'node:fs';

test('only a desktop login can connect to its exact callback without caching the policy', async () => {
  const policy = readFileSync(new URL('../public/_headers', import.meta.url), 'utf8')
    .match(/Content-Security-Policy: (.*)/)[1];
  const state = 'a'.repeat(43);
  const query = '?port=54321&desktop_port=54321&state=' + state;
  const env = { WEBSITE: { fetch(request) {
    if (request.headers.has('If-None-Match')) return new Response(null, { status: 304 });
    return new Response('login', { headers: { 'Content-Type': 'text/html; charset=utf-8', 'Content-Security-Policy': policy } });
  } } };
  const get = (path, headers) => forwarder.fetch(new Request('https://takeoutfix.pages.dev' + path, { headers }), env);
  for (const path of ['/login' + query, '/login/?desktop_port=54321&state=' + state]) {
    const result = await get(path, { 'If-None-Match': 'old' });
    assert.equal(await result.text(), 'login');
    assert.equal(result.headers.get('Content-Security-Policy'), policy.replace('connect-src ', 'connect-src http://127.0.0.1:54321/callback '));
    assert.equal(result.headers.get('Cache-Control'), 'private, no-store');
    assert.equal(result.headers.get('Referrer-Policy'), 'no-referrer');
  }
  for (const path of ['/login', '/other' + query, '/login' + query + '&port=1234',
    '/login' + query + '&state=' + state, '/login?port=65536&state=' + state, '/login?port=12&state=wrong']) {
    assert.equal((await get(path)).headers.get('Content-Security-Policy'), policy);
  }
});

test('forwards the original request and response through the service binding', async () => {
  const request = new Request('https://takeoutfix.pages.dev/api/example?q=1', { method: 'POST', body: 'example' });
  const expected = new Response('result', { status: 201, headers: { 'x-test': 'yes' } });
  let received;
  const response = await forwarder.fetch(request, { WEBSITE: { fetch: async value => { received = value; return expected; } } });
  assert.equal(received, request);
  assert.equal(await received.text(), 'example');
  assert.equal(response, expected);
  assert.equal(response.status, 201);
  assert.equal(response.headers.get('x-test'), 'yes');
});

test('Firebase helpers use a fixed upstream without forwarding site credentials', async t => {
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    assert.equal(url.href, 'https://takeout-fix.firebaseapp.com/__/auth/handler?state=a%2Bb')
    assert.equal(init.headers.has('Cookie'), false)
    assert.equal(init.headers.has('Authorization'), false)
    assert.equal(init.redirect, 'manual')
    assert.equal(await new Response(init.body).text(), 'code=test')
    return new Response('helper', {headers: {'Set-Cookie':'private=value'}})
  })
  const result = await forwarder.fetch(new Request('https://takeoutfix.pages.dev/__/auth/handler?state=a%2Bb', {
    method: 'POST', body: 'code=test', headers: {Cookie:'site=test', Authorization:'Bearer test'}
  }), {})
  assert.equal(await result.text(), 'helper')
  assert.equal(result.headers.has('Set-Cookie'), false)
  assert.match(result.headers.get('Cache-Control'), /no-store/)
})
