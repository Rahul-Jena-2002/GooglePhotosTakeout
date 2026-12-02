import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ensureGuestUsageLoaded, guestQuotaDecision, GUEST_MAX_FILES } from '../src/tool-workspace/guestQuota.ts';
import { indexedDbService } from '../src/lib/indexedDbService.ts';
import { PendingZipUsage } from '../src/tool-workspace/pendingUsage.ts';

test('the last guest slot can be reserved once and committed usage stops file 101', () => {
  assert.equal(GUEST_MAX_FILES, 100);
  assert.equal(guestQuotaDecision(99, 0), 'fit');
  assert.equal(guestQuotaDecision(99, 1), 'wait');
  assert.equal(guestQuotaDecision(100, 0), 'limit');
  assert.equal(guestQuotaDecision(120, 0), 'limit');
});

test('an unfinished guest ZIP part counts toward the limit until finalized or discarded', () => {
  const pending = new PendingZipUsage();
  pending.add(2 * 1024 ** 3);
  assert.equal(guestQuotaDecision(99 + pending.snapshot().files, 0), 'limit');
  assert.equal(guestQuotaDecision(98 + pending.snapshot().files, 0), 'fit');
  pending.take();
  assert.equal(guestQuotaDecision(99 + pending.snapshot().files, 0), 'fit');
});

test('guest usage retries a failed IndexedDB read and waits for the saved count before starting', async t => {
  const oldWindow = globalThis.window;
  const oldStorage = globalThis.localStorage;
  const oldGet = indexedDbService.get;
  const oldSet = indexedDbService.set;
  let completeRead;
  const warning = t.mock.method(console, 'warn', () => {});
  const values = new Map();
  globalThis.window = {};
  globalThis.localStorage = {
    getItem: key => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
  };
  const readFailure = new Error('Private storage diagnostic details');
  indexedDbService.get = async () => { throw readFailure; };
  indexedDbService.set = async () => {};
  try {
    await assert.rejects(ensureGuestUsageLoaded(), error => error === readFailure);
    assert.deepEqual(warning.mock.calls.map(call => call.arguments), [['Could not load saved guest usage.']]);
    indexedDbService.get = () => new Promise(resolve => { completeRead = resolve; });
    let settled = false;
    const usage = ensureGuestUsageLoaded().then(value => { settled = true; return value; });
    await Promise.resolve();
    assert.equal(settled, false);
    completeRead({ files: 7, bytes: 900 });
    const { files, bytes } = await usage;
    assert.equal(files, 7);
    assert.equal(bytes, 900);
  } finally {
    globalThis.window = oldWindow;
    globalThis.localStorage = oldStorage;
    indexedDbService.get = oldGet;
    indexedDbService.set = oldSet;
  }
});
