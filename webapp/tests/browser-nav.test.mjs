import { test } from 'node:test';
import assert from 'node:assert/strict';
import { initMobileMenu, setupNavDropdowns } from '../src/lib/browserNav.ts';
import { getBrowserTheme, initTheme, setupThemeEvents } from '../src/lib/browserTheme.ts';

function classList(...initial) {
  const values = new Set(initial);
  return {
    add: value => values.add(value),
    contains: value => values.has(value),
    remove: value => values.delete(value),
    toggle(value, enabled) {
      if (enabled) values.add(value);
      else values.delete(value);
    }
  };
}

test('header controls keep the selected theme when storage is blocked', () => {
  const original = Object.getOwnPropertyDescriptors(globalThis);
  const controls = {
    'theme-toggle-btn': {},
    'mobile-theme-toggle-btn': {},
    'mobile-theme-text': {},
    'theme-sun-icon': { classList: classList('hidden') },
    'theme-moon-icon': { classList: classList() },
  };
  const root = { classList: classList('light') };
  const events = [];
  const writes = [];
  const storage = { setItem: (...args) => { writes.push(args); throw new Error('Storage blocked'); } };
  for (const [key, value] of Object.entries({
    document: { documentElement: root, getElementById: id => controls[id], querySelector: () => null },
    localStorage: storage,
    window: { dispatchEvent: event => events.push([event.type, event.detail]) },
  })) {
    Object.defineProperty(globalThis, key, { value, configurable: true, writable: true });
  }
  try {
    initTheme();
    setupThemeEvents();
    controls['theme-toggle-btn'].onclick();
    assert.equal(getBrowserTheme(), 'dark');
    assert.equal(root.classList.contains('light'), false);
    assert.equal(controls['theme-moon-icon'].classList.contains('hidden'), false);
    assert.equal(controls['theme-sun-icon'].classList.contains('hidden'), true);
    assert.equal(controls['mobile-theme-text'].textContent, 'Dark Mode');
    initTheme();
    assert.equal(getBrowserTheme(), 'dark');
    controls['mobile-theme-toggle-btn'].onclick();
    assert.equal(getBrowserTheme(), 'light');
    assert.deepEqual(writes, [['takeoutfix_theme', 'dark'], ['takeoutfix_theme', 'light']]);
    assert.deepEqual(events, [['takeoutfix-theme-changed', 'dark'], ['takeoutfix-theme-changed', 'light']]);
  } finally {
    for (const key of ['document', 'localStorage', 'window']) {
      if (original[key]) Object.defineProperty(globalThis, key, original[key]);
      else delete globalThis[key];
    }
  }
});

test('mobile menu updates the visible icons and accessibility state', () => {
  const oldDocument = globalThis.document;
  const menu = { classList: classList('hidden') };
  const openIcon = { classList: classList() };
  const closeIcon = { classList: classList('hidden') };
  const attributes = {};
  let click;
  let focused = false;
  const button = {
    querySelector: selector => selector === '#hamburger-icon' ? openIcon : closeIcon,
    setAttribute: (name, value) => { attributes[name] = value; },
    addEventListener: (type, listener) => { if (type === 'click') click = listener; },
    focus: () => { focused = true; }
  };
  const original = { cloneNode: () => button, parentNode: { replaceChild() {} } };
  globalThis.document = { getElementById: id => id === 'hamburger-btn' ? original : menu };
  try {
    initMobileMenu();
    click();
    assert.equal(attributes['aria-expanded'], 'true');
    assert.equal(menu.classList.contains('hidden'), false);
    assert.equal(openIcon.classList.contains('hidden'), true);
    assert.equal(closeIcon.classList.contains('hidden'), false);
    menu.onkeydown({ key: 'Escape' });
    assert.equal(attributes['aria-expanded'], 'false');
    assert.equal(menu.classList.contains('hidden'), true);
    assert.equal(focused, true);
  } finally {
    globalThis.document = oldDocument;
  }
});

test('account dropdowns stay synchronized and Escape returns focus after reinitialization', () => {
  const oldDocument = globalThis.document;
  let focused;
  const makeElement = (...classes) => Object.assign(new EventTarget(), {
    classList: classList(...classes),
    attributes: new Map(),
    setAttribute(name, value) { this.attributes.set(name, value); },
    focus() { focused = this; },
  });
  const profile = makeElement();
  const profilePanel = makeElement('hidden');
  const notification = makeElement();
  const notificationPanel = makeElement('hidden');
  const elements = {
    'profile-trigger-btn': profile,
    'profile-dropdown': profilePanel,
    'notification-btn': notification,
    'notification-dropdown': notificationPanel,
  };
  globalThis.document = Object.assign(new EventTarget(), { getElementById: id => elements[id] });
  try {
    setupNavDropdowns();
    setupNavDropdowns();
    profile.dispatchEvent(new Event('click'));
    assert.equal(profile.attributes.get('aria-expanded'), 'true');
    notification.dispatchEvent(new Event('click'));
    assert.equal(profile.attributes.get('aria-expanded'), 'false');
    assert.equal(profilePanel.classList.contains('hidden'), true);
    assert.equal(notification.attributes.get('aria-expanded'), 'true');
    notificationPanel.dispatchEvent(Object.assign(new Event('keydown'), { key: 'Escape' }));
    assert.equal(notification.attributes.get('aria-expanded'), 'false');
    assert.equal(notificationPanel.classList.contains('hidden'), true);
    assert.equal(focused, notification);
    profile.dispatchEvent(new Event('click'));
    document.dispatchEvent(Object.assign(new Event('click'), { composedPath: () => [profilePanel, document] }));
    assert.equal(profile.attributes.get('aria-expanded'), 'true');
    document.dispatchEvent(new Event('click'));
    assert.equal(profile.attributes.get('aria-expanded'), 'false');
  } finally {
    globalThis.document = oldDocument;
  }
});
