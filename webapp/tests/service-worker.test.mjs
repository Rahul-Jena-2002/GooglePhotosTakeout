import { readFile } from 'node:fs/promises';
import { runInNewContext } from 'node:vm';
import { test } from 'node:test';
import assert from 'node:assert/strict';

test('notification clicks reuse the matching tab and fall back to the restore tool for external destinations', async () => {
  const origin = 'https://takeoutfix.pages.dev';
  const listeners = new Map();
  const navigations = [];
  const notifications = [];
  const self = {
    location: { origin },
    addEventListener(type, listener) { listeners.set(type, listener); },
    registration: { showNotification: async (title, options) => notifications.push([title, options.data.url]) },
    clients: {
      matchAll: async () => ['/profile', '/support#tickets'].map(path => ({
        url: origin + path,
        focus: async () => navigations.push(['focus', origin + path]),
      })),
      openWindow: async url => navigations.push(['open', url]),
    },
  };
  const script = await readFile(new URL('../public/sw.js', import.meta.url), 'utf8');
  runInNewContext(script, { self, URL });

  async function dispatch(type, fields) {
    let completion;
    listeners.get(type)({ ...fields, waitUntil(promise) { completion = promise; } });
    assert.ok(completion);
    await completion;
  }

  await dispatch('push', { data: { json: () => ({ title: 'Support update', url: '/support#tickets' }) } });
  await dispatch('push', { data: { json: () => { throw new SyntaxError('Unreadable notification'); } } });
  assert.deepEqual(notifications, [['Support update', `${origin}/support#tickets`], ['TakeoutFix', `${origin}/tool`]]);

  for (const url of ['/support#tickets', `${origin}/guides`, 'https://example.test/help']) {
    await dispatch('notificationclick', { notification: { close() {}, data: { url } } });
  }
  assert.deepEqual(navigations, [
    ['focus', `${origin}/support#tickets`],
    ['open', `${origin}/guides`],
    ['open', `${origin}/tool`],
  ]);
});

test('unversioned public assets refresh while Astro assets use their cache', async () => {
  const listeners = new Map();
  const fetched = [];
  const self = {
    location: { hostname: 'takeoutfix.pages.dev', origin: 'https://takeoutfix.pages.dev' },
    addEventListener(type, listener) { listeners.set(type, listener); },
  };
  const script = await readFile(new URL('../public/sw.js', import.meta.url), 'utf8');
  runInNewContext(script, {
    self, URL, Response,
    caches: { open: async () => ({ match: async () => new Response('old'), put: async () => {} }) },
    fetch: async request => { fetched.push(request.url); return new Response('new'); },
  });
  for (const [path, expected] of [['/hero-graphic-light.webp', 'new'], ['/_astro/app.hash.js', 'old']]) {
    let response;
    listeners.get('fetch')({
      request: { method: 'GET', url: `https://takeoutfix.pages.dev${path}`, headers: new Headers() },
      respondWith(value) { response = value; },
    });
    assert.equal(await (await response).text(), expected);
  }
  assert.deepEqual(fetched, ['https://takeoutfix.pages.dev/hero-graphic-light.webp']);
});

test('service worker does not store responses marked private or no-store', async () => {
  const listeners = new Map();
  const stored = [];
  const self = {
    location: { hostname: 'takeoutfix.pages.dev', origin: 'https://takeoutfix.pages.dev' },
    addEventListener(type, listener) { listeners.set(type, listener); },
  };
  const script = await readFile(new URL('../public/sw.js', import.meta.url), 'utf8');
  runInNewContext(script, {
    self, URL, Response,
    caches: { open: async () => ({ match: async () => undefined, delete: async () => true, put: async request => { stored.push(request.url); } }) },
    fetch: async request => new Response('online', { headers: { 'Cache-Control': request.url.endsWith('.js') ? 'private' : 'no-store' } }),
  });
  for (const path of ['/guides', '/assets/example.js']) {
    let response;
    listeners.get('fetch')({
      request: { method: 'GET', url: `https://takeoutfix.pages.dev${path}`, headers: new Headers({ accept: 'text/html' }) },
      respondWith(value) { response = value; },
    });
    assert.equal((await response).status, 200);
  }
  await new Promise(resolve => setTimeout(resolve, 0));
  assert.deepEqual(stored, []);
});

test('network-first removes an old cached copy when a response becomes private', async () => {
  const listeners = new Map();
  let cached = new Response('old public copy');
  let offline = false;
  const self = {
    location: { hostname: 'takeoutfix.pages.dev', origin: 'https://takeoutfix.pages.dev' },
    addEventListener(type, listener) { listeners.set(type, listener); },
  };
  const script = await readFile(new URL('../public/sw.js', import.meta.url), 'utf8');
  runInNewContext(script, {
    self, URL, Response,
    caches: { open: async () => ({ match: async () => cached, delete: async () => { cached = undefined; } }) },
    fetch: async () => {
      if (offline) throw new Error('offline');
      return new Response('private', { headers: { 'Cache-Control': 'private, no-store' } });
    },
  });
  const request = { method: 'GET', url: 'https://takeoutfix.pages.dev/guides', headers: new Headers({ accept: 'text/html' }) };
  let response;
  listeners.get('fetch')({ request, respondWith(value) { response = value; } });
  assert.equal(await (await response).text(), 'private');
  offline = true;
  listeners.get('fetch')({ request, respondWith(value) { response = value; } });
  assert.equal((await response).status, 503);
});

test('service worker does not cache private or third-party requests', async () => {
  const listeners = new Map();
  const deletedCaches = [];
  const self = {
    location: { hostname: 'takeoutfix.pages.dev', origin: 'https://takeoutfix.pages.dev' },
    clients: { claim: async () => {} },
    addEventListener(type, listener) { listeners.set(type, listener); },
  };
  const script = await readFile(new URL('../public/sw.js', import.meta.url), 'utf8');
  runInNewContext(script, {
    self, URL, Response,
    caches: {
      open: async () => ({ match: async () => undefined, put: async () => {} }),
      keys: async () => ['takeoutfix-v7', 'takeoutfix-static-v7', 'takeoutfix-v8', 'takeoutfix-v9', 'another-app'],
      delete: async name => { deletedCaches.push(name); },
    },
    fetch: async () => new Response('', { status: 200 }),
  });

  for (const url of [
    'https://takeoutfix.pages.dev/api/private',
    'https://takeoutfix.pages.dev/api',
    'https://takeoutfix.pages.dev/dashboard',
    'https://takeoutfix.pages.dev/admin/users',
    'https://takeoutfix.pages.dev/profile',
    'https://takeoutfix.pages.dev/auth/callback',
    'https://takeoutfix.pages.dev/login',
    'https://takeoutfix.pages.dev/signup',
    'https://takeoutfix.pages.dev/profile.html',
    'https://takeoutfix.pages.dev/dashboard.html',
    'https://takeoutfix.pages.dev/admin.html',
    'https://takeoutfix.pages.dev/login.html',
    'https://takeoutfix.pages.dev/signup.html',
    'https://takeoutfix.pages.dev/auth.html',
    'https://takeoutfix.pages.dev/user/profile',
    'https://takeoutfix.pages.dev/user/dashboard.html',
    'https://example.com/private.json',
  ]) {
    let intercepted = false;
    listeners.get('fetch')({
      request: { method: 'GET', url, headers: new Headers({ accept: 'text/html' }) },
      respondWith() { intercepted = true; },
    });
    assert.equal(intercepted, false, url);
  }

  let publicResponse;
  listeners.get('fetch')({
    request: {
      method: 'GET',
      url: 'https://takeoutfix.pages.dev/guides',
      headers: new Headers({ accept: 'text/html' }),
    },
    respondWith(response) { publicResponse = response; },
  });
  assert.ok(publicResponse, 'public pages should retain their offline fallback');
  assert.equal((await publicResponse).status, 200);

  let activation;
  listeners.get('activate')({ waitUntil(promise) { activation = promise; } });
  await activation;
  assert.deepEqual(deletedCaches, ['takeoutfix-v7', 'takeoutfix-static-v7', 'takeoutfix-v8']);
});

test('uncached public pages receive an offline explanation', async () => {
  const listeners = new Map();
  const self = {
    location: { hostname: 'takeoutfix.pages.dev', origin: 'https://takeoutfix.pages.dev' },
    addEventListener(type, listener) { listeners.set(type, listener); },
  };
  const script = await readFile(new URL('../public/sw.js', import.meta.url), 'utf8');
  runInNewContext(script, {
    self, URL, Response,
    caches: { open: async () => ({ match: async () => undefined }) },
    fetch: async () => { throw new Error('offline'); },
  });
  let response;
  listeners.get('fetch')({
    request: { method: 'GET', url: 'https://takeoutfix.pages.dev/guides', headers: new Headers({ accept: 'text/html' }) },
    respondWith(value) { response = value; },
  });
  const result = await response;
  assert.equal(result.status, 503);
  assert.match(await result.text(), /You're offline/);
});

test('online responses still work when browser cache storage fails', async () => {
  const listeners = new Map();
  const self = {
    location: { hostname: 'takeoutfix.pages.dev', origin: 'https://takeoutfix.pages.dev' },
    addEventListener(type, listener) { listeners.set(type, listener); },
  };
  const script = await readFile(new URL('../public/sw.js', import.meta.url), 'utf8');
  runInNewContext(script, {
    self, URL, Response,
    caches: { open: async () => { throw new Error('cache unavailable'); } },
    fetch: async () => new Response('online', { status: 200 }),
  });
  for (const path of ['/guides', '/assets/example.js']) {
    let response;
    listeners.get('fetch')({
      request: { method: 'GET', url: `https://takeoutfix.pages.dev${path}`, headers: new Headers({ accept: 'text/html' }) },
      respondWith(value) { response = value; },
    });
    const result = await response;
    assert.equal(result.status, 200);
    assert.equal(await result.text(), 'online');
  }
});

test('offline requests get a 503 when cache storage is unavailable', async () => {
  const listeners = new Map();
  const self = {
    location: { hostname: 'takeoutfix.pages.dev', origin: 'https://takeoutfix.pages.dev' },
    addEventListener(type, listener) { listeners.set(type, listener); },
  };
  const script = await readFile(new URL('../public/sw.js', import.meta.url), 'utf8');
  runInNewContext(script, {
    self, URL, Response,
    caches: { open: async () => { throw new Error('cache unavailable'); } },
    fetch: async () => { throw new Error('offline'); },
  });
  for (const [path, accept] of [['/guides', 'text/html'], ['/assets/example.js', 'application/javascript']]) {
    let response;
    listeners.get('fetch')({
      request: { method: 'GET', url: `https://takeoutfix.pages.dev${path}`, headers: new Headers({ accept }) },
      respondWith(value) { response = value; },
    });
    assert.equal((await response).status, 503);
  }
});
