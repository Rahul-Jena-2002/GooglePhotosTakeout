const fs = require('node:fs');
const { getGlobalDefaultAccount } = require('firebase-tools/lib/auth');
const { requireAuth } = require('firebase-tools/lib/requireAuth');
const { Client } = require('firebase-tools/lib/apiv2');

async function main() {
  const account = getGlobalDefaultAccount();
  if (!account) throw new Error('Firebase CLI login required');
  await requireAuth({ project: 'takeout-fix', ...account });
  const client = new Client({ urlPrefix: 'https://firebaserules.googleapis.com', apiVersion: 'v1' });
  const source = fs.readFileSync('firebase/firestore.rules', 'utf8');
  const testCases = [
    { expectation: 'DENY', request: { auth: null, path: '/databases/(default)/documents/settings/system', method: 'get' } },
    { expectation: 'DENY', request: { auth: null, path: '/databases/(default)/documents/admins/test-user', method: 'create' } },
    { expectation: 'ALLOW', request: { auth: { uid: 'test-user', token: {} }, path: '/databases/(default)/documents/users/test-user', method: 'get' } },
    { expectation: 'DENY', request: { auth: { uid: 'test-user', token: {} }, path: '/databases/(default)/documents/users/another-user', method: 'get' }, functionMocks: [{ function: 'exists', args: [{ anyValue: {} }], result: { value: false } }] },
    { expectation: 'DENY', request: { auth: { uid: 'test-user', token: { email: 'test@example.com', email_verified: true } }, path: '/databases/(default)/documents/admins/test-user', method: 'create', resource: { data: { uid: 'test-user', email: 'test@example.com', role: 'ADMIN', inviteId: 'invite' } } }, functionMocks: [{ function: 'exists', args: [{ exactValue: '/databases/(default)/documents/adminInvites/invite' }], result: { value: true } }, { function: 'exists', args: [{ anyValue: {} }], result: { value: false } }, { function: 'get', args: [{ anyValue: {} }], result: { value: { data: { status: 'revoked', role: 'ADMIN', email: 'test@example.com' } } } }] },
  ];
  const revoked = testCases[testCases.length - 1];
  const valid = structuredClone(revoked);
  valid.expectation = 'ALLOW';
  valid.request.time = '2026-01-01T00:00:00Z';
  valid.functionMocks[2].result.value.data.status = 'pending';
  valid.functionMocks[2].result.value.data.expiresAt = '2099-01-01T00:00:00Z';
  testCases.push(valid);
  const expired = structuredClone(valid);
  expired.expectation = 'DENY';
  expired.functionMocks[2].result.value.data.expiresAt = '2025-01-01T00:00:00Z';
  testCases.push(expired);
  const wrongRole = structuredClone(valid);
  wrongRole.expectation = 'DENY';
  wrongRole.request.resource.data.role = 'SUPER_ADMIN';
  testCases.push(wrongRole);
  const unverified = structuredClone(valid);
  unverified.expectation = 'DENY';
  unverified.request.auth.token.email_verified = false;
  testCases.push(unverified);
  const wrongEmail = structuredClone(valid);
  wrongEmail.expectation = 'DENY';
  wrongEmail.functionMocks[2].result.value.data.email = 'someone-else@example.com';
  testCases.push(wrongEmail);
  const wrongUid = structuredClone(valid);
  wrongUid.expectation = 'DENY';
  wrongUid.request.resource.data.uid = 'another-user';
  testCases.push(wrongUid);
  const ownBatch = { expectation: 'ALLOW', request: { auth: { uid: 'test-user', token: {} }, path: '/databases/(default)/documents/users/test-user/usageBatches/test-batch', method: 'create', resource: { data: { bytes: 100, files: 1 } } } };
  testCases.push(ownBatch);
  const otherBatch = structuredClone(ownBatch);
  otherBatch.expectation = 'DENY';
  otherBatch.request.path = '/databases/(default)/documents/users/another-user/usageBatches/test-batch';
  testCases.push(otherBatch);
  const negativeBatch = structuredClone(ownBatch);
  negativeBatch.expectation = 'DENY';
  negativeBatch.request.resource.data.bytes = -1;
  testCases.push(negativeBatch);
  const adminSettings = { expectation: 'ALLOW', request: { auth: { uid: 'admin-user', token: { email: 'admin@example.com', email_verified: true } }, path: '/databases/(default)/documents/settings/system', method: 'get' }, functionMocks: [{ function: 'exists', args: [{ anyValue: {} }], result: { value: true } }, { function: 'get', args: [{ anyValue: {} }], result: { value: { data: { role: 'ADMIN' } } } }] };
  testCases.push(adminSettings);
  const supportSettings = structuredClone(adminSettings);
  supportSettings.expectation = 'DENY';
  supportSettings.functionMocks[1].result.value.data.role = 'SUPPORT';
  testCases.push(supportSettings);
  testCases.push({ expectation: 'ALLOW', request: { auth: null, path: '/databases/(default)/documents/settings/faqs', method: 'get' } });
  testCases.push({ expectation: 'ALLOW', request: { auth: { uid: 'test-user', token: {} }, path: '/databases/(default)/documents/users/test-user', method: 'delete' } });
  const selfPhoto = { expectation: 'ALLOW', request: { auth: { uid: 'admin-user', token: { email: 'admin@example.com', email_verified: true } }, path: '/databases/(default)/documents/admins/admin-user', method: 'update', resource: { data: { role: 'ADMIN', photoURL: 'new' } } }, resource: { data: { role: 'ADMIN', photoURL: 'old' } }, functionMocks: [{ function: 'exists', args: [{ anyValue: {} }], result: { value: true } }] };
  selfPhoto.functionMocks.push({ function: 'get', args: [{ anyValue: {} }], result: { value: { data: { role: 'ADMIN' } } } });
  testCases.push(selfPhoto);
  const selfPromotion = structuredClone(selfPhoto);
  selfPromotion.expectation = 'DENY';
  selfPromotion.request.resource.data.role = 'SUPER_ADMIN';
  testCases.push(selfPromotion);
  const acceptInvite = { expectation: 'ALLOW', request: { auth: { uid: 'test-user', token: { email: 'test@example.com', email_verified: true } }, path: '/databases/(default)/documents/adminInvites/invite', method: 'update', time: '2026-01-01T00:00:00Z', resource: { data: { email: 'test@example.com', status: 'accepted', expiresAt: '2099-01-01T00:00:00Z', acceptedUid: 'test-user', acceptedAt: 1767225600000 } } }, resource: { data: { email: 'test@example.com', status: 'pending', expiresAt: '2099-01-01T00:00:00Z' } }, functionMocks: [{ function: 'exists', args: [{ anyValue: {} }], result: { value: false } }] };
  testCases.push(acceptInvite);
  const claimForOther = structuredClone(acceptInvite);
  claimForOther.expectation = 'DENY';
  claimForOther.request.resource.data.acceptedUid = 'another-user';
  testCases.push(claimForOther);
  const selectedCases = invitationOnly ? [testCases[4], ...testCases.slice(5, 11), ...testCases.slice(-2)] : testCases;
  const result = await client.post('/projects/takeout-fix:test', { source: { files: [{ name: 'firestore.rules', content: source }] }, testSuite: { testCases: selectedCases } }, { skipLog: { body: true } });
  const tests = result.body.testResults || [];
  console.log(JSON.stringify(tests.map(({ state, debugMessages }) => ({ state, debugMessages }))));
  if (tests.length !== selectedCases.length || tests.some(test => test.state !== 'SUCCESS')) process.exitCode = 1;
}
main().catch(error => { console.error(error.message); process.exitCode = 1; });
