import test from 'node:test';
import assert from 'node:assert/strict';
import { submitFeedback } from '../src/lib/api/submitFeedback.ts';

const payload = { rating: 4, category: 'general', message: ' Helpful ', email: 'untrusted@example.test' };

function feedbackRequest(body = JSON.stringify(payload), headers = {}) {
  return new Request('https://takeoutfix.example/api/feedback', {
    method: 'POST', headers: { 'CF-Connecting-IP': '192.0.2.1', 'Content-Type': 'application/json', ...headers }, body,
  });
}

test('feedback rejects foreign origins and unavailable or exhausted rate limits before processing the body', async () => {
  const unavailable = { useEmulators: false };
  assert.equal((await submitFeedback(feedbackRequest('', { Origin: 'https://other.example' }), unavailable)).status, 403);
  assert.equal((await submitFeedback(feedbackRequest(undefined, { 'Content-Type': 'text/plain' }), unavailable)).status, 415);
  assert.equal((await submitFeedback(feedbackRequest('invalid'), unavailable)).status, 503);
  const response = await submitFeedback(feedbackRequest('invalid'), {
    useEmulators: false, limiter: { limit: async () => ({ success: false }) },
  });
  assert.equal(response.status, 429);
  assert.equal(response.headers.get('Retry-After'), '60');
});

test('feedback validates sizes and writes account attribution from the verified session', async t => {
  let identityStatus = 200;
  let stored;
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    if (url.includes('accounts:lookup')) {
      return Response.json({ users: [{ localId: 'account-id', emailVerified: true, email: 'account@example.test' }] }, { status: identityStatus });
    }
    assert.match(url, /^http:\/\/127\.0\.0\.1:8080\/v1\/projects\/demo-takeoutfix\//);
    stored = JSON.parse(options.body).fields;
    return Response.json({ name: 'feedback/fixture' });
  });
  const emulators = { useEmulators: true, projectId: 'demo-takeoutfix', apiKey: 'demo-key' };
  assert.equal((await submitFeedback(feedbackRequest(JSON.stringify({ ...payload, message: 'x'.repeat(4001) })), emulators)).status, 400);
  assert.equal((await submitFeedback(feedbackRequest('x'.repeat(32769)), emulators)).status, 413);
  const guest = await submitFeedback(feedbackRequest(), emulators);
  assert.equal(guest.status, 201);
  assert.equal(stored.uid.stringValue, 'anonymous');
  assert.equal(stored.email.stringValue, 'anonymous');
  assert.equal(stored.message.stringValue, 'Helpful');
  const signedIn = feedbackRequest(undefined, { Authorization: 'Bearer verified-fixture', 'Content-Type': 'application/json; charset=UTF-8' });
  assert.equal((await submitFeedback(signedIn, emulators)).status, 201);
  assert.equal(stored.uid.stringValue, 'account-id');
  assert.equal(stored.email.stringValue, 'account@example.test');
  identityStatus = 400;
  assert.equal((await submitFeedback(feedbackRequest(undefined, { Authorization: 'Bearer expired-fixture' }), emulators)).status, 401);
});
