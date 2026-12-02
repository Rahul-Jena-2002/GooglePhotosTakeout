import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import ts from 'typescript';
import { escapeHtml } from '../src/lib/escapeHtml.ts';

test('escapes text and attribute delimiters in notification values', () => {
  assert.equal(escapeHtml(`<img src="x" onerror='alert(1)'>&`),
    '&lt;img src=&quot;x&quot; onerror=&#39;alert(1)&#39;&gt;&amp;');
  assert.equal(escapeHtml(null), '');
});

test('account changes remove visible notifications and ignore late snapshots', () => {
  const node = () => ({
    textContent: '',
    classList: { add() {}, remove() {} },
    children: [],
    append(...children) { this.children.push(...children); },
    replaceChildren() { this.children = []; },
    setAttribute() {},
    addEventListener() {},
  });
  const list = node();
  const snapshots = [];
  const auth = { currentUser: { uid: 'first' } };
  const modules = {
    '../firebase': { auth, db: {} },
    'firebase/auth': {},
    'firebase/firestore': {
      collection() {}, query() {}, where() {}, Timestamp: class {},
      onSnapshot(_query, callback) { snapshots.push(callback); return () => {}; },
    },
  };
  const document = {
    getElementById: id => id === 'notification-list' ? list : null,
    createElement: node,
  };
  const source = readFileSync(new URL('../src/lib/browserNotifications.ts', import.meta.url), 'utf8');
  const code = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText;
  const exports = {};
  new Function('exports', 'require', 'document', code)(exports, name => modules[name], document);
  const snapshot = title => ({ docs: [{ id: 'fixture', data: () => ({ title }) }] });
  const displayed = () => list.children.flatMap(item => item.children.flatMap(child => child.children))
    .map(child => child.textContent);

  exports.startNotificationListeners('first', 'first@example.test', true);
  snapshots[1](snapshot('First account notice'));
  assert.ok(displayed().includes('First account notice'));
  auth.currentUser = { uid: 'second' };
  exports.startNotificationListeners('second', 'second@example.test', true);
  assert.equal(list.children[0].textContent, 'No notifications');
  snapshots[1](snapshot('Late first account notice'));
  assert.equal(list.children[0].textContent, 'No notifications');
  snapshots[3](snapshot('Second account notice'));
  assert.ok(displayed().includes('Second account notice'));
  auth.currentUser = null;
  exports.stopNotificationListeners();
  snapshots[3](snapshot('Late second account notice'));
  assert.equal(list.children[0].textContent, 'No notifications');
});
