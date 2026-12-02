import assert from 'node:assert/strict';
import { test } from 'node:test';
import { authErrorCode, authErrorMessage, PASSWORD_RESET_MESSAGE } from '../src/lib/authErrors.ts';
import { readCachedUserProfile, serializeCachedUserProfile } from '../src/lib/cachedUserProfile.ts';

test('the browser profile cache retains display and offline usage fields only', () => {
  const profile = { uid: 'fixture', displayName: 'Demo', plan: 'pro', expiresAt: null, usedFiles: 0, supportWithAds: false };
  const account = {
    ...profile,
    idToken: 'fixture-token', refreshToken: 'fixture-refresh', isAdmin: true,
    sessionIds: ['fixture-session'], photoURL: { privateData: 'fixture' },
  };
  assert.deepEqual(JSON.parse(serializeCachedUserProfile(account)), profile);
});

test('reading an older offline profile prunes extra fields without rewriting an already clean cache', () => {
  const key = 'takeoutfix_user_data';
  const profile = { uid: 'fixture', displayName: 'Demo', plan: 'pro', usedFiles: 0 };
  const entries = new Map([[key, JSON.stringify({ ...profile, refreshToken: 'dummy', sessionIds: ['dummy'] })]]);
  const writes = [];
  const storage = {
    getItem: name => entries.get(name),
    setItem: (name, value) => { writes.push(name); entries.set(name, value); },
  };
  assert.deepEqual(readCachedUserProfile(storage), profile);
  assert.deepEqual(JSON.parse(entries.get(key)), profile);
  assert.deepEqual(readCachedUserProfile(storage), profile);
  assert.deepEqual(writes, [key]);
  entries.set(key, 'not JSON');
  assert.equal(readCachedUserProfile(storage), null);
  assert.equal(readCachedUserProfile({ getItem: () => { throw Error('Unavailable'); } }), null);
  assert.deepEqual(readCachedUserProfile({
    getItem: () => JSON.stringify({ ...profile, refreshToken: 'dummy' }),
    setItem: () => { throw Error('Read-only'); },
  }), profile);
});

test('email sign-in uses the same response for unknown accounts and incorrect credentials', () => {
  const codes = ['auth/user-not-found', 'auth/wrong-password', 'auth/invalid-credential', 'auth/user-disabled'];
  const messages = codes.map(code => authErrorMessage({ code }, 'signin'));
  assert.equal(new Set(messages).size, 1);
  assert.match(PASSWORD_RESET_MESSAGE, /^If an account exists/);
});

test('authentication errors use known codes without exposing raw provider messages', () => {
  const fixture = { code: 'auth/unknown', message: 'private-account@example.test' };
  assert.equal(authErrorCode(fixture), 'auth/unknown');
  for (const flow of ['signin', 'signup', 'reset', 'google']) {
    assert.doesNotMatch(authErrorMessage(fixture, flow), /private-account/);
  }
  assert.match(authErrorMessage({ code: 'auth/multi-factor-auth-required' }, 'google'), /second factor/i);
  assert.match(authErrorMessage({ code: 'auth/too-many-requests' }, 'reset'), /too many/i);
});
