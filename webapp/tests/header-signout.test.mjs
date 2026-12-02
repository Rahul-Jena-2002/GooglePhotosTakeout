import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import * as cachedUserProfile from '../src/lib/cachedUserProfile.ts';

test('Firebase auth initializes without local storage persistence and removes only its legacy record', () => {
  const source = readFileSync(new URL('../src/lib/firebase/client.ts', import.meta.url), 'utf8');
  const code = ts.transpileModule(source.replaceAll('import.meta.env', 'testEnv'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText;
  const indexedDB = Symbol('IndexedDB');
  const session = Symbol('sessionStorage');
  const popupRedirectResolver = Symbol('popup and redirect');
  const removed = [];
  const modules = {
    'firebase/app': { initializeApp: options => ({ options, name: '[DEFAULT]' }) },
    'firebase/auth': {
      indexedDBLocalPersistence: indexedDB,
      browserSessionPersistence: session,
      browserPopupRedirectResolver: popupRedirectResolver,
      initializeAuth: (_app, options) => {
        assert.deepEqual(Array.from(options.persistence), [indexedDB, session]);
        assert.equal(options.popupRedirectResolver, popupRedirectResolver);
        return {};
      },
      GoogleAuthProvider: class { setCustomParameters() {} },
    },
    'firebase/firestore': { initializeFirestore: () => ({}) },
  };
  const exports = {};
  runInNewContext(code, {
    exports,
    require: name => modules[name],
    testEnv: { PUBLIC_FIREBASE_API_KEY: 'demo-key' },
    window: { localStorage: { removeItem: key => removed.push(key) } },
  });
  assert.ok(exports.auth);
  assert.deepEqual(removed, ['firebase:authUser:demo-key:[DEFAULT]']);
});

test('header sign-out respects the restore lock and handles duplicate clicks', async () => {
  const source = readFileSync(new URL('../src/lib/browserAuth.ts', import.meta.url), 'utf8');
  const code = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText;
  const handlers = [];
  const removed = [];
  let completeSignOut;
  let failSignOut;
  let signOutCalls = 0;
  let releases = 0;
  let locked = true;
  const messages = [];
  const auth = {};
  const modules = {
    '../firebase': { auth, db: {}, signOut: () => { signOutCalls++; return new Promise((resolve, reject) => { completeSignOut = resolve; failSignOut = reject; }); } },
    './restoreLock': { acquireRestoreLock: async () => {
      if (locked) throw new Error('A restore is already open in another tab.');
      return () => { releases++; };
    } },
  };
  const exports = {};
  const button = { addEventListener: (_event, handler) => handlers.push(handler) };
  const location = { href: '' };
  runInNewContext(code, {
    exports, require: name => modules[name] || {},
    document: { querySelectorAll: () => [button] },
    navigator: { locks: {} },
    localStorage: { removeItem: key => removed.push(key) },
    sessionStorage: { removeItem: key => removed.push(key) },
    window: { location, showVanillaToast: message => messages.push(message) },
    console: { error() {} }, Error,
  });

  exports.setupAuthEvents();
  exports.setupAuthEvents();
  assert.equal(handlers.length, 1);
  await handlers[0]();
  assert.equal(signOutCalls, 0);
  assert.deepEqual(removed, []);
  assert.match(messages[0], /Finish or cancel/);
  locked = false;
  const failed = handlers[0]();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(signOutCalls, 1);
  failSignOut(new Error('Firebase unavailable'));
  await failed;
  assert.equal(signOutCalls, 1);
  assert.deepEqual(removed, []);
  assert.equal(location.href, '');
  assert.equal(releases, 1);
  const first = handlers[0]();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(signOutCalls, 2);
  await handlers[0]();
  assert.equal(signOutCalls, 2);
  assert.deepEqual(removed, []);
  completeSignOut();
  await first;
  assert.ok(removed.includes('takeoutfix_user_data'));
  assert.equal(location.href, '/');
  assert.equal(releases, 2);
});

test('the header waits for Firebase and renders the current account when local storage is blocked', async () => {
  const source = readFileSync(new URL('../src/lib/browserAuth.ts', import.meta.url), 'utf8');
  const code = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText;
  const blocked = () => { throw new Error('Storage unavailable'); };
  const account = { uid: 'fixture-id', displayName: 'Current Account', emailVerified: true };
  let updateAuth;
  const auth = { currentUser: null, onAuthStateChanged: callback => { updateAuth = callback; } };
  const element = (...initialClasses) => {
    const classes = new Set(initialClasses);
    return { classList: {
      add: (...values) => values.forEach(value => classes.add(value)),
      remove: (...values) => values.forEach(value => classes.delete(value)),
      contains: value => classes.has(value),
    } };
  };
  const loading = element();
  const login = element('hidden');
  const profile = element('hidden');
  const name = element();
  const elements = { 'auth-loading': loading, 'login-btn': login, 'profile-container': profile, 'profile-name-span': name };
  const listeners = new Map();
  const modules = {
    '../firebase': { auth, db: {} },
    './browserNotifications': { bindNotificationFetch() {}, stopNotificationListeners() {} },
    './cachedUserProfile': cachedUserProfile,
    './adminAuth': { isVerifiedAdmin: () => false },
    'firebase/firestore': { doc: (_db, collection) => collection, onSnapshot: (path, callback) => {
      listeners.set(path, callback);
      return () => listeners.delete(path);
    } },
  };
  const exports = {};
  runInNewContext(code, {
    exports, require: name => modules[name] || {},
    document: { getElementById: id => elements[id] },
    localStorage: { getItem: () => JSON.stringify({ uid: 'stale', displayName: 'Previous Account' }), setItem: blocked, removeItem: blocked },
    sessionStorage: { removeItem: blocked },
    window: { addEventListener() {} }, navigator: { onLine: false },
    console: { warn() {}, error() {} },
  });
  exports.setupAuthListeners();
  exports.syncUserUI();
  assert.equal(loading.classList.contains('hidden'), false);
  assert.equal(profile.classList.contains('hidden'), true);
  auth.currentUser = account;
  updateAuth(account);
  assert.equal(name.innerText, 'Hi, Current');
  assert.equal(profile.classList.contains('hidden'), false);
  await new Promise(resolve => setImmediate(resolve));
  const outdatedSnapshot = listeners.get('users');
  assert.ok(outdatedSnapshot);
  outdatedSnapshot({ exists: () => true, data: () => ({ displayName: 'Updated Account' }) });
  exports.syncUserUI();
  assert.equal(name.innerText, 'Hi, Updated');
  auth.currentUser = null;
  updateAuth(null);
  outdatedSnapshot({ exists: () => true, data: () => ({ displayName: 'Outdated' }) });
  assert.equal(profile.classList.contains('hidden'), true);
  assert.equal(login.classList.contains('hidden'), false);
  assert.equal(listeners.size, 0);
});
