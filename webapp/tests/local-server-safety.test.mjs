import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const script = fileURLToPath(new URL('../functions/local-server.js', import.meta.url));
const firestore = { FIRESTORE_EMULATOR_HOST: '127.0.0.1:8080' };
const auth = { FIREBASE_AUTH_EMULATOR_HOST: '127.0.0.1:9099' };
const expectStartupRefusal = (env, message) => {
  const result = spawnSync(process.execPath, [script], { env, encoding: 'utf8', timeout: 10000 });
  assert.equal(result.status, 1);
  assert.match(result.stderr, message);
};

test('local server refuses to start without both Firebase emulators or live opt-in', () => {
  const message = /requires FIRESTORE_EMULATOR_HOST and FIREBASE_AUTH_EMULATOR_HOST together/;
  for (const env of [{}, firestore, auth]) expectStartupRefusal(env, message);
});

test('live Firebase opt-in cannot mix emulated authentication with live data', () => {
  const message = /requires FIRESTORE_EMULATOR_HOST and FIREBASE_AUTH_EMULATOR_HOST together/;
  for (const env of [firestore, auth, { FIREBASE_AUTH_EMULATOR_HOST: ' ' }]) {
    expectStartupRefusal({ ...env, TAKEOUTFIX_ALLOW_LIVE_FIREBASE: '1' }, message);
  }
});

test('emulator mode refuses live payments', () => {
  expectStartupRefusal({ ...firestore, ...auth, TAKEOUTFIX_ALLOW_LIVE_PAYMENTS: '1' }, /Live payments require live Firebase/);
});

test('emulator mode rejects non-loopback addresses and invalid ports before initializing Firebase', () => {
  const message = /Firebase emulator addresses must use localhost, 127\.0\.0\.1, or \[::1\] with a valid port/;
  for (const [key, value] of [
    ['FIRESTORE_EMULATOR_HOST', 'firestore.example.test:8080'],
    ['FIREBASE_AUTH_EMULATOR_HOST', 'auth.example.test:9099'],
    ['FIREBASE_AUTH_EMULATOR_HOST', 'localhost:65536'],
    ['FIRESTORE_EMULATOR_HOST', 'http://127.0.0.1:8080'],
    ['FIRESTORE_EMULATOR_HOST', 'localhost'],
  ]) {
    expectStartupRefusal({ ...firestore, ...auth, [key]: value, TAKEOUTFIX_ALLOW_LIVE_FIREBASE: '1' }, message);
  }
});

test('localhost and IPv6 loopback pass the address guard', () => {
  expectStartupRefusal({
    FIRESTORE_EMULATOR_HOST: '[::1]:8080',
    FIREBASE_AUTH_EMULATOR_HOST: 'localhost:9099',
    TAKEOUTFIX_ALLOW_LIVE_PAYMENTS: '1',
  }, /Live payments require live Firebase/);
});
