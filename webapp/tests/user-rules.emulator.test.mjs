import { test } from 'node:test';
import assert from 'node:assert/strict';
import { initializeApp, deleteApp } from 'firebase/app';
import { createMockUserToken } from '@firebase/util';
import { getAuth, connectAuthEmulator, createUserWithEmailAndPassword, getIdToken } from 'firebase/auth';
import { getFirestore, connectFirestoreEmulator, disableNetwork, enableNetwork, doc, getDoc, getDocsFromServer, collection, query, where, limit, setDoc, updateDoc, deleteDoc, arrayUnion, increment, serverTimestamp } from 'firebase/firestore';
import { initializeApp as initializeAdminApp, deleteApp as deleteAdminApp } from 'firebase-admin/app';
import { getFirestore as getAdminFirestore } from 'firebase-admin/firestore';
import { getAuth as getAdminAuth } from 'firebase-admin/auth';
import { ensureUserProfile, ensureUserSession } from '../src/lib/firebase/ensureUserProfile.ts';
import { applyUsageBatch } from '../src/tool-workspace/usageBatch.ts';
import { reserveUpgradeAttempt } from '../functions/lib/upgradeDiscount.js';
import { limitGatewayActions } from '../functions/lib/gatewayAuth.js';

// Force both SDKs to use loopback, including when a caller supplies an alternate port.
const authPort = Number(process.env.FIREBASE_AUTH_EMULATOR_HOST?.split(':').at(-1) ?? 9099);
const firestorePort = Number(process.env.FIRESTORE_EMULATOR_HOST?.split(':').at(-1) ?? 8080);
process.env.FIREBASE_AUTH_EMULATOR_HOST = `127.0.0.1:${authPort}`;
process.env.FIRESTORE_EMULATOR_HOST = `127.0.0.1:${firestorePort}`;
const authOrigin = `http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}`;

// Run only against the local Auth and Firestore emulators with firebase/firestore.rules loaded.
test('new users cannot create a paid or privileged account', async () => {
  const app = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `rules-${Date.now()}`);
  const auth = getAuth(app);
  connectAuthEmulator(auth, authOrigin, { disableWarnings: true });
  const db = getFirestore(app);
  connectFirestoreEmulator(db, '127.0.0.1', firestorePort);
  try {
    const denied = error => error?.code === 'permission-denied';
    const feedback = doc(db, 'feedback', `feedback-${Date.now()}`);
    const anonymousFeedback = { uid: 'anonymous', email: 'anonymous', displayName: 'Anonymous User', rating: 5, category: 'general', message: 'Helpful', createdAt: Date.now() };
    await assert.rejects(setDoc(feedback, anonymousFeedback), denied);
    const { user } = await createUserWithEmailAndPassword(auth, `rules-${Date.now()}@example.test`, 'dummy-password');
    const userRef = doc(db, 'users', user.uid);
    await assert.rejects(setDoc(doc(db, 'feedback', `signed-${user.uid}`), { ...anonymousFeedback, uid: user.uid, email: user.email }), denied);
    await assert.rejects(setDoc(userRef, { uid: user.uid, plan: 'super' }), denied);
    await assert.rejects(setDoc(userRef, { uid: user.uid, plan: 'free', isAdmin: true }), denied);
    await assert.rejects(setDoc(userRef, { uid: user.uid, plan: 'free', usedBytes: -1 }), denied);
    await assert.rejects(setDoc(userRef, { uid: user.uid, email: 'other@example.test', plan: 'free' }), denied);
    const initial = { uid: user.uid, email: user.email, plan: 'free', usedBytes: 0, sessionIds: ['session-a'] };
    await Promise.all([ensureUserProfile(db, user), ensureUserSession(db, user.uid, initial, 'session-a')]);
    assert.equal((await getDoc(userRef)).data().plan, 'free');
    await disableNetwork(db);
    try {
      await assert.rejects(getDocsFromServer(query(collection(db, 'recoveries'), where('uid', '==', user.uid), limit(1))));
    } finally {
      await enableNetwork(db);
    }
    await updateDoc(userRef, { usedBytes: 42 });
    await Promise.all([ensureUserProfile(db, user), ensureUserSession(db, user.uid, initial, 'session-b')]);
    const existing = (await getDoc(userRef)).data();
    assert.equal(existing.usedBytes, 42);
    const batchId = 'a2222222-2222-4222-8222-222222222222';
    await Promise.all([applyUsageBatch(db, user.uid, batchId, 100, 2), applyUsageBatch(db, user.uid, batchId, 100, 2)]);
    await applyUsageBatch(db, user.uid, batchId, 100, 2);
    assert.equal((await getDoc(userRef)).data().usedBytes, 142);
    assert.equal((await getDoc(userRef)).data().usedFiles, 2);
    await assert.rejects(applyUsageBatch(db, user.uid, batchId, 101, 2), /does not match/);
    const batchRef = doc(db, 'users', user.uid, 'usageBatches', batchId);
    await assert.rejects(updateDoc(batchRef, { bytes: 200 }), denied);
    await assert.rejects(getDoc(doc(db, 'users', 'another-user', 'usageBatches', batchId)), denied);
    await assert.rejects(setDoc(doc(db, 'users', user.uid, 'usageBatches', 'invalid'), { bytes: -1, files: 1 }), denied);
    await deleteDoc(batchRef);
    assert.ok(existing.sessionIds.includes('session-a'));
    assert.ok(existing.sessionIds.includes('session-b'));
    await updateDoc(userRef, { displayName: 'Example User', photoURL: 'https://example.test/photo.jpg' });
    await assert.rejects(updateDoc(userRef, { email: 'other@example.test' }), denied);
    await assert.rejects(updateDoc(userRef, { plan: 'super' }), denied);
    await assert.rejects(setDoc(doc(db, 'transactions', `fake-${user.uid}`), { uid: user.uid, plan: 'pro', status: 'succeeded', amount: 999999 }), denied);
    const ticket = doc(db, 'tickets', `ticket-${user.uid}`);
    await assert.rejects(setDoc(ticket, { uid: user.uid, status: 'RESOLVED', replies: [], adminReply: 'Forged' }), denied);
    await assert.rejects(setDoc(ticket, { uid: user.uid, status: 'OPEN', replies: [{ sender: 'admin', message: 'Forged' }] }), denied);
    await assert.rejects(setDoc(ticket, { uid: user.uid, status: 'OPEN', subject: 'Test', message: 'x'.repeat(4001), createdAt: 1, replies: [] }), denied);
    const ticketData = { uid: user.uid, status: 'OPEN', subject: 'Test', message: 'Help needed', createdAt: 1, replies: [] };
    await assert.rejects(setDoc(ticket, ticketData), denied);
    await assert.rejects(setDoc(ticket, { ...ticketData, email: 'other@example.test' }), denied);
    await setDoc(ticket, { ...ticketData, email: user.email });
    const reply = { sender: 'user', message: 'Follow-up', timestamp: 1, senderName: 'User' };
    await updateDoc(ticket, { status: 'IN_PROGRESS', replies: arrayUnion(reply) });
    await assert.rejects(updateDoc(ticket, { message: 'Edited after submission' }), denied);
    await assert.rejects(updateDoc(ticket, { status: 'IN_PROGRESS', replies: [{ ...reply, sender: 'admin' }] }), denied);
    await assert.rejects(updateDoc(ticket, { status: 'IN_PROGRESS', replies: [] }), denied);
    await assert.rejects(updateDoc(ticket, { status: 'CLOSED', subject: 'Changed' }), denied);
    await updateDoc(ticket, { status: 'CLOSED' });
    assert.equal((await getDoc(ticket)).data().status, 'CLOSED');
    await assert.rejects(updateDoc(ticket, { status: 'IN_PROGRESS', replies: arrayUnion({ ...reply, timestamp: 2 }) }), denied);
    const history = doc(db, 'recoveryHistory', user.uid, 'sessions', 'test-session');
    await setDoc(history, { archiveName: 'Google Takeout export', timestamp: 1, status: 'processing' });
    await setDoc(history, { filesProcessed: 2, matched: 1, bytesProcessed: 42, status: 'completed' }, { merge: true });
    assert.equal((await getDoc(history)).data().status, 'completed');
    const recovery = doc(db, 'recoveries', `restore-${user.uid}`);
    const summary = { uid: user.uid, timestamp: 1, scanned: 2, matched: 1, unmatched: 1, errors: 0, bytesProcessed: 42, duration: 10 };
    await setDoc(recovery, summary);
    assert.deepEqual((await getDoc(recovery)).data(), summary);
    const legacyRecovery = doc(db, 'recoveries', `legacy-restore-${user.uid}`);
    await assert.rejects(setDoc(legacyRecovery, { ...summary, email: 'other@example.test' }), denied);
    await setDoc(legacyRecovery, { ...summary, email: user.email });
    await assert.rejects(getDoc(doc(db, 'recoveryHistory', 'another-user', 'sessions', 'test-session')), denied);
    await deleteDoc(history);
    const active = doc(db, 'active_sessions', `restore-${user.uid}`);
    await setDoc(active, { uid: user.uid, email: user.email, status: 'initializing', startedAt: 1, lastUpdated: 1, totalFiles: 0, scanned: 0, matched: 0, bytesProcessed: 0, currentFile: 'Scanning' });
    await updateDoc(active, { status: 'completed', scanned: 2, bytesProcessed: 42 });
    await assert.rejects(updateDoc(active, { uid: 'another-user' }), denied);
    await assert.rejects(updateDoc(active, { unexpected: true }), denied);
    await deleteDoc(active);
  } finally {
    await deleteApp(app);
  }
});

test('review submissions use one pending record per account and owners can remove their reviews', async () => {
  const started = Date.now();
  const adminApp = initializeAdminApp({ projectId: 'demo-takeoutfix' }, `review-admin-${started}`);
  const app = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `review-rules-${started}`);
  const auth = getAuth(app);
  connectAuthEmulator(auth, authOrigin, { disableWarnings: true });
  const db = getFirestore(app);
  connectFirestoreEmulator(db, '127.0.0.1', firestorePort);
  try {
    const { user } = await createUserWithEmailAndPassword(auth, `review-rules-${started}@example.test`, 'dummy-password');
    const denied = error => error?.code === 'permission-denied';
    const review = doc(db, 'reviews', user.uid);
    const reviewData = { uid: user.uid, displayName: 'Example', photoURL: null, status: 'PENDING', rating: 5, message: 'Example review', createdAt: serverTimestamp() };
    await assert.rejects(setDoc(review, { ...reviewData, adminReply: 'Forged staff reply' }), denied);
    await assert.rejects(setDoc(review, { ...reviewData, featured: true }), denied);
    await assert.rejects(setDoc(review, { ...reviewData, status: 'APPROVED' }), denied);
    await assert.rejects(setDoc(review, { ...reviewData, photoURL: 'https://example.test/avatar.jpg' }), denied);
    await assert.rejects(setDoc(doc(db, 'reviews', `extra-${user.uid}`), reviewData), denied);
    await setDoc(review, reviewData);
    await assert.rejects(setDoc(review, { ...reviewData, message: 'Replacement' }), denied);
    const adminDb = getAdminFirestore(adminApp);
    const legacyId = `legacy-${user.uid}`;
    await adminDb.collection('reviews').doc(legacyId).set({ uid: user.uid, status: 'APPROVED' });
    const otherId = `other-${user.uid}`;
    await adminDb.collection('reviews').doc(otherId).set({ uid: 'another-user', status: 'PENDING' });
    const ownReviews = query(collection(db, 'reviews'), where('uid', '==', user.uid));
    const owned = await getDocsFromServer(ownReviews);
    assert.deepEqual(owned.docs.map(item => item.id).sort(), [legacyId, user.uid].sort());
    await assert.rejects(getDoc(doc(db, 'reviews', otherId)), denied);
    await assert.rejects(deleteDoc(doc(db, 'reviews', otherId)), denied);
    await Promise.all(owned.docs.map(item => deleteDoc(item.ref)));
    assert.equal((await getDocsFromServer(ownReviews)).size, 0);
  } finally {
    await deleteApp(app);
    await deleteAdminApp(adminApp);
  }
});

test('checkout and gateway limits survive concurrent requests and stay private', async () => {
  const started = Date.now();
  const adminApp = initializeAdminApp({ projectId: 'demo-takeoutfix' }, `rate-admin-${started}`);
  const app = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `rate-client-${started}`);
  const auth = getAuth(app);
  connectAuthEmulator(auth, authOrigin, { disableWarnings: true });
  const db = getFirestore(app);
  connectFirestoreEmulator(db, '127.0.0.1', firestorePort);
  try {
    const { user } = await createUserWithEmailAndPassword(auth, `rate-client-${started}@example.test`, 'dummy-password');
    const adminDb = getAdminFirestore(adminApp);
    const now = () => started;
    const results = await Promise.all([
      reserveUpgradeAttempt(adminDb, user.uid, now),
      reserveUpgradeAttempt(adminDb, user.uid, now),
    ]);
    assert.deepEqual(results.sort((first, second) => first - second), [0, 10]);
    assert.equal(await reserveUpgradeAttempt(adminDb, `other-${user.uid}`, now), 0);
    assert.equal(await reserveUpgradeAttempt(adminDb, user.uid, () => started + 10_000), 0);

    const cooldown = doc(db, 'checkoutUpgradeLimits', user.uid);
    const denied = error => error?.code === 'permission-denied';
    await assert.rejects(getDoc(cooldown), denied);
    await assert.rejects(setDoc(cooldown, { nextAllowedAt: 0 }), denied);
    await assert.rejects(deleteDoc(cooldown), denied);

    const counter = adminDb.doc('gatewayActionLimits/execute');
    const minute = Math.floor(started / 60_000);
    await counter.set({ minute, count: 59 });
    const requestGateway = async (timestamp) => {
      let status;
      let retryAfter;
      const response = {
        set: (_name, value) => { retryAfter = value; return response; },
        status: code => { status = code; return response; },
        json: () => {},
      };
      await limitGatewayActions(adminDb, () => timestamp)({}, response, () => { status = 200; });
      return { status, retryAfter };
    };
    const calls = await Promise.all([requestGateway(minute * 60_000), requestGateway(minute * 60_000)]);
    assert.deepEqual(calls.sort((a, b) => a.status - b.status), [
      { status: 200, retryAfter: undefined }, { status: 429, retryAfter: '60' },
    ]);
    assert.equal((await requestGateway((minute + 1) * 60_000)).status, 200);
    const privateLimit = doc(db, 'gatewayActionLimits', 'execute');
    await assert.rejects(getDoc(privateLimit), denied);
    await assert.rejects(setDoc(privateLimit, { minute, count: 0 }), denied);
  } finally {
    await deleteApp(app);
    await deleteAdminApp(adminApp);
  }
});

test('one account cannot overwrite another account’s active restore', async () => {
  const ownerApp = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `owner-${Date.now()}`);
  const otherApp = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `other-${Date.now()}`);
  const ownerAuth = getAuth(ownerApp);
  const otherAuth = getAuth(otherApp);
  connectAuthEmulator(ownerAuth, authOrigin, { disableWarnings: true });
  connectAuthEmulator(otherAuth, authOrigin, { disableWarnings: true });
  const ownerDb = getFirestore(ownerApp);
  const otherDb = getFirestore(otherApp);
  connectFirestoreEmulator(ownerDb, '127.0.0.1', firestorePort);
  connectFirestoreEmulator(otherDb, '127.0.0.1', firestorePort);
  try {
    const { user: owner } = await createUserWithEmailAndPassword(ownerAuth, `owner-${Date.now()}@example.test`, 'dummy-password');
    const { user: other } = await createUserWithEmailAndPassword(otherAuth, `other-${Date.now()}@example.test`, 'dummy-password');
    await ensureUserProfile(ownerDb, owner);
    await ensureUserProfile(otherDb, other);
    const batchId = 'b2222222-2222-4222-8222-222222222222';
    await assert.rejects(applyUsageBatch(otherDb, owner.uid, batchId, 100, 1), error => error?.code === 'permission-denied');
    assert.equal((await getDoc(doc(ownerDb, 'users', owner.uid))).data().usedBytes, 0);
    assert.equal((await getDoc(doc(otherDb, 'users', other.uid))).data().usedBytes, 0);
    await applyUsageBatch(ownerDb, owner.uid, batchId, 100, 1);
    assert.equal((await getDoc(doc(ownerDb, 'users', owner.uid))).data().usedBytes, 100);
    const sessionId = `restore-${owner.uid}`;
    await setDoc(doc(ownerDb, 'active_sessions', sessionId), { uid: owner.uid, status: 'processing' });
    await assert.rejects(setDoc(doc(otherDb, 'active_sessions', sessionId), { uid: other.uid, status: 'completed' }), error => error?.code === 'permission-denied');
    assert.equal((await getDoc(doc(ownerDb, 'active_sessions', sessionId))).data().uid, owner.uid);
  } finally {
    await deleteApp(ownerApp);
    await deleteApp(otherApp);
  }
});

test('super-admin email requires a verified email claim', async () => {
  const adminApp = initializeAdminApp({ projectId: 'demo-takeoutfix' }, `verify-admin-${Date.now()}`);
  const app = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `verify-client-${Date.now()}`);
  const auth = getAuth(app);
  connectAuthEmulator(auth, authOrigin, { disableWarnings: true });
  const db = getFirestore(app);
  connectFirestoreEmulator(db, '127.0.0.1', firestorePort);
  let uid;
  try {
    const { user } = await createUserWithEmailAndPassword(auth, 'rahuljena.dev@gmail.com', 'dummy-password');
    uid = user.uid;
    await assert.rejects(getDoc(doc(db, 'settings', 'secure')), error => error?.code === 'permission-denied');
    await getAdminAuth(adminApp).updateUser(uid, { emailVerified: true });
    await getIdToken(user, true);
    await getDoc(doc(db, 'settings', 'secure'));
  } finally {
    if (uid) await getAdminAuth(adminApp).deleteUser(uid);
    await deleteApp(app);
    await deleteAdminApp(adminApp);
  }
});

test('staff TOTP policy gates role-based access without blocking account self-service', async () => {
  const suffix = Date.now();
  const adminApp = initializeAdminApp({ projectId: 'demo-takeoutfix' }, `staff-totp-admin-${suffix}`);
  const adminDb = getAdminFirestore(adminApp);
  const clients = [];
  const tokens = new WeakMap();
  const policy = adminDb.doc('securityPolicies/staff');
  function client(label, uid, email, factor, verified = true) {
    const app = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `staff-totp-${label}-${suffix}`);
    clients.push(app);
    const db = getFirestore(app);
    const firebase = { identities: {}, sign_in_provider: 'password', ...(factor ? { sign_in_second_factor: factor } : {}) };
    const claims = { sub: uid, email, email_verified: verified, firebase };
    connectFirestoreEmulator(db, '127.0.0.1', firestorePort, { mockUserToken: claims });
    tokens.set(db, createMockUserToken(claims, 'demo-takeoutfix'));
    return db;
  }
  async function assertAdminApiAccess(db, status) {
    const response = await fetch(`http://127.0.0.1:${firestorePort}/v1/projects/demo-takeoutfix/databases/(default)/documents/adminApiAccess?pageSize=1`, {
      headers: { Authorization: `Bearer ${tokens.get(db)}` },
    });
    assert.equal(response.status, status);
    if (status === 200) assert.deepEqual((await response.json()).documents ?? [], []);
  }
  const uid = `staff-totp-${suffix}`;
  const root = client('root', 'fixture-root', 'rahuljena.dev@gmail.com');
  const rootTotp = client('root-totp', 'fixture-root', 'rahuljena.dev@gmail.com', 'totp');
  const staff = client('staff', uid, 'staff@example.test');
  const staffTotp = client('staff-totp', uid, 'staff@example.test', 'totp');
  const staffSms = client('staff-sms', uid, 'staff@example.test', 'phone');
  const unverified = client('unverified', uid, 'staff@example.test', 'totp', false);
  const member = client('member', 'fixture-member', 'member@example.test', 'totp');
  const supportUid = `support-totp-${suffix}`;
  const support = client('support', supportUid, 'support@example.test', 'totp');
  const denied = error => error?.code === 'permission-denied';
  try {
    await adminDb.doc(`admins/${uid}`).set({ role: 'ADMIN' });
    await adminDb.doc(`admins/${supportUid}`).set({ role: 'SUPPORT' });
    await getDoc(doc(root, 'settings', 'secure'));
    await getDoc(doc(staff, 'settings', 'secure'));
    await assertAdminApiAccess(root, 200);
    await assertAdminApiAccess(staff, 200);
    await assert.rejects(setDoc(doc(root, 'securityPolicies', 'staff'), { requireTotp: true }), denied);
    await policy.set({ requireTotp: true });
    for (const db of [root, staff, staffSms, unverified, member, support]) {
      await assert.rejects(getDoc(doc(db, 'settings', 'secure')), denied);
      await assertAdminApiAccess(db, 403);
    }
    await assert.rejects(updateDoc(doc(root, 'admins', uid), { status: 'offline' }), denied);
    await getDoc(doc(staff, 'users', uid));
    await getDoc(doc(staff, 'admins', uid));
    await getDoc(doc(rootTotp, 'settings', 'secure'));
    await getDoc(doc(staffTotp, 'settings', 'secure'));
    await assertAdminApiAccess(rootTotp, 200);
    await assertAdminApiAccess(staffTotp, 200);
    await updateDoc(doc(rootTotp, 'admins', uid), { status: 'online' });
    await assert.rejects(setDoc(doc(rootTotp, 'securityPolicies', 'staff'), { requireTotp: false }), denied);
    await policy.set({ requireTotp: false });
    await getDoc(doc(staff, 'settings', 'secure'));
  } finally {
    await policy.delete();
    await adminDb.doc(`admins/${uid}`).delete();
    await adminDb.doc(`admins/${supportUid}`).delete();
    await Promise.all(clients.map(app => deleteApp(app)));
    await deleteAdminApp(adminApp);
  }
});

test('support roles cannot read or write secret settings', async () => {
  const adminApp = initializeAdminApp({ projectId: 'demo-takeoutfix' }, `admin-${Date.now()}`);
  const app = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `support-${Date.now()}`);
  const auth = getAuth(app);
  connectAuthEmulator(auth, authOrigin, { disableWarnings: true });
  const db = getFirestore(app);
  connectFirestoreEmulator(db, '127.0.0.1', firestorePort);
  try {
    const { user } = await createUserWithEmailAndPassword(auth, `support-${Date.now()}@example.test`, 'dummy-password');
    const adminDb = getAdminFirestore(adminApp);
    await adminDb.doc(`admins/${user.uid}`).set({ role: 'SUPPORT' });
    await adminDb.doc('settings/system').set({ gateway_api_key: 'dummy-test-key' });
    const denied = error => error?.code === 'permission-denied';
    const ownUser = doc(db, 'users', user.uid);
    const globalStats = doc(db, 'platform_stats', 'global');
    const otherUser = doc(db, 'users', `customer-${user.uid}`);
    const supportFeedback = doc(db, 'feedback', `staff-fixture-${user.uid}`);
    const otherRecovery = doc(db, 'recoveryHistory', otherUser.id, 'sessions', 'fixture');
    const otherPurchase = doc(db, 'purchase_logs', otherUser.id);
    const otherSession = doc(db, 'active_sessions', otherUser.id);
    await adminDb.doc(otherUser.path).set({ plan: 'free', suspended: false });
    await adminDb.doc(supportFeedback.path).set({ message: 'Feedback for support' });
    await adminDb.doc(otherRecovery.path).set({ status: 'completed' });
    await adminDb.doc(otherPurchase.path).set({ userId: otherUser.id });
    await adminDb.doc(otherSession.path).set({ uid: otherUser.id, status: 'processing' });
    await adminDb.doc(globalStats.path).set({ filesRestored: 2, filesScanned: 3, bytesProcessed: 1024, usersCount: 2 });
    await assert.rejects(getDoc(otherUser), denied);
    await assert.rejects(getDoc(supportFeedback), denied);
    await getAdminAuth(adminApp).updateUser(user.uid, { emailVerified: true });
    await user.getIdToken(true);
    assert.ok((await getDoc(otherUser)).exists());
    const staffProfile = { uid: user.uid, email: user.email, plan: 'free', isAdmin: true };
    await assert.rejects(setDoc(ownUser, { ...staffProfile, plan: 'super' }), denied);
    await setDoc(ownUser, staffProfile);
    await updateDoc(ownUser, { sessionIds: ['staff-session'] });
    assert.ok((await getDoc(supportFeedback)).exists());
    await assert.rejects(updateDoc(ownUser, { plan: 'super' }), denied);
    await assert.rejects(updateDoc(globalStats, { usersCount: 1000 }), denied);
    await assert.rejects(updateDoc(globalStats, { ticketsResolved: 10 }), denied);
    await assert.rejects(updateDoc(globalStats, { bytesProcessed: '100000' }), denied);
    await assert.rejects(updateDoc(globalStats, { filesRestored: 1 }), denied);
    await setDoc(globalStats, { filesRestored: increment(1), filesScanned: increment(2), bytesProcessed: increment(1024), ticketsResolved: increment(0) }, { merge: true });
    assert.equal((await getDoc(globalStats)).data().bytesProcessed, 2048);
    await assert.rejects(updateDoc(otherUser, { suspended: true }), denied);
    await assert.rejects(getDoc(otherRecovery), denied);
    await assert.rejects(getDoc(otherPurchase), denied);
    await assert.rejects(getDoc(otherSession), denied);
    await assert.rejects(deleteDoc(otherSession), denied);
    await assert.rejects(getDoc(doc(db, 'settings', 'system')), denied);
    await assert.rejects(setDoc(doc(db, 'settings', 'system'), { gateway_api_key: 'changed' }), denied);
    await assert.rejects(setDoc(doc(db, 'purchase_logs', 'support-test'), { userId: user.uid, amount: 999999 }), denied);
    await assert.rejects(setDoc(doc(db, 'ad_units', 'support-test'), { embedCode: '<script></script>' }), denied);
    for (const name of ['monetization_placements', 'monetization_configs', 'ad_providers', 'affiliate_providers', 'affiliate_links']) {
      await assert.rejects(setDoc(doc(db, name, 'support-test'), { name: 'test' }), denied);
    }
    await assert.rejects(setDoc(doc(db, 'settings', 'monetization'), { adsEnabled: true }), denied);
    await assert.rejects(setDoc(doc(db, 'settings', 'global'), { dodo_products_live: {} }), denied);
    for (const name of ['pricing_tiers', 'campaigns', 'coupons']) {
      await assert.rejects(setDoc(doc(db, name, 'support-test'), { name: 'test' }), denied);
    }
    await assert.rejects(setDoc(doc(db, 'campaigns', 'test', 'discounts', 'plan'), { value: 100 }), denied);
    await assert.rejects(setDoc(doc(db, 'coupons', 'test', 'targets', 'plan'), { value: 100 }), denied);
    await assert.rejects(setDoc(doc(db, 'coupons', 'test', 'sync_log', 'entry'), { status: 'test' }), denied);
    await adminDb.doc(`admins/${user.uid}`).set({ role: 'MODERATOR' });
    await assert.rejects(getDoc(supportFeedback), denied);
    await assert.rejects(updateDoc(otherUser, { plan: 'super' }), denied);
    await assert.rejects(getDoc(otherRecovery), denied);
    await assert.rejects(getDoc(otherPurchase), denied);
    await assert.rejects(setDoc(doc(db, 'ad_units', 'moderator-test'), { embedCode: '<script></script>' }), denied);
    await adminDb.doc(`admins/${user.uid}`).set({ role: 'ADMIN' });
    await updateDoc(otherUser, { plan: 'pro' });
    await updateDoc(globalStats, { usersCount: 3 });
    assert.ok((await getDoc(otherRecovery)).exists());
    assert.ok((await getDoc(otherPurchase)).exists());
    await assert.rejects(getDoc(otherSession), denied);
    await assert.rejects(setDoc(doc(db, 'purchase_logs', 'admin-test'), { userId: user.uid, amount: 999999 }), denied);
    await setDoc(doc(db, 'ad_units', 'admin-test'), { embedCode: '<div>test</div>' });
    await setDoc(doc(db, 'pricing_tiers', 'admin-test'), { name: 'test' });
    await setDoc(doc(db, 'transactions', 'admin-test'), { uid: user.uid, status: 'succeeded', amount: 0 });
    await assert.rejects(setDoc(doc(db, 'transactions', 'admin-verified-test'), {
      uid: user.uid, status: 'succeeded', amount: 250, verifiedPaymentEnvironment: 'live',
    }), denied);
    await adminDb.doc('transactions/provider-verified-test').set({
      uid: user.uid, status: 'succeeded', amount: 250, verifiedPaymentEnvironment: 'live',
    });
    await adminDb.doc(`admins/${user.uid}`).set({ role: 'SUPER_ADMIN' });
    await assert.rejects(updateDoc(doc(db, 'transactions', 'provider-verified-test'), { amount: 999 }), denied);
    await assert.rejects(updateDoc(doc(db, 'transactions', 'admin-test'), { verifiedPaymentEnvironment: 'live' }), denied);
    await adminDb.doc(`admins/${user.uid}`).set({ role: 'DEVELOPER' });
    assert.ok((await getDoc(otherSession)).exists());
    await deleteDoc(otherSession);
  } finally {
    await deleteApp(app);
    await deleteAdminApp(adminApp);
  }
});

test('notification recipients can only mark their own notices as read', async () => {
  const adminApp = initializeAdminApp({ projectId: 'demo-takeoutfix' }, `notif-admin-${Date.now()}`);
  const app = initializeApp({ apiKey: 'dummy', projectId: 'demo-takeoutfix' }, `notif-client-${Date.now()}`);
  const auth = getAuth(app);
  connectAuthEmulator(auth, authOrigin, { disableWarnings: true });
  const db = getFirestore(app);
  connectFirestoreEmulator(db, '127.0.0.1', firestorePort);
  try {
    const { user } = await createUserWithEmailAndPassword(auth, `notif-${Date.now()}@example.test`, 'dummy-password');
    const adminDb = getAdminFirestore(adminApp);
    await adminDb.doc('notifications/own-test').set({ recipientEmail: user.email, title: 'Notice', read: false });
    await adminDb.doc('notifications/global-test').set({ recipientEmail: 'all', title: 'Global', read: false });
    const own = doc(db, 'notifications', 'own-test');
    await assert.rejects(getDoc(own), error => error?.code === 'permission-denied');
    await getDoc(doc(db, 'notifications', 'global-test'));
    await getAdminAuth(adminApp).updateUser(user.uid, { emailVerified: true });
    await getIdToken(user, true);
    await getDoc(own);
    await updateDoc(own, { read: true });
    await assert.rejects(updateDoc(own, { title: 'Altered' }), error => error?.code === 'permission-denied');
    await assert.rejects(updateDoc(doc(db, 'notifications', 'global-test'), { read: true }), error => error?.code === 'permission-denied');
  } finally {
    await deleteApp(app);
    await deleteAdminApp(adminApp);
  }
});
