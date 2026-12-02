import test from 'node:test';
import assert from 'node:assert/strict';
import { minimizeBrowserError } from '../src/lib/browserErrorReport.ts';

test('browser diagnostics retain app stack locations and omit user data', () => {
  const previousWindow = globalThis.window;
  globalThis.window = { location: { origin: 'https://takeoutfix.example' } };
  try {
    const privateText = 'private-fixture-data';
    const report = minimizeBrowserError({
      event_id: 'fixture',
      message: privateText,
      user: { email: privateText },
      extra: { nested: privateText },
      request: { url: `https://takeoutfix.example/tool?file=${privateText}` },
      breadcrumbs: [{ message: privateText }],
      exception: { values: [{ type: 'TypeError', value: privateText, stacktrace: { frames: [
        { filename: `https://takeoutfix.example/_astro/tool.abc.js?file=${privateText}`, lineno: 42, colno: 8, vars: { file: privateText } },
        { filename: `https://other.example/_astro/${privateText}.js` },
        { filename: `blob:https://takeoutfix.example/${privateText}` },
      ] } }, { type: privateText, value: privateText }] },
    });
    assert.doesNotMatch(JSON.stringify(report), new RegExp(privateText));
    assert.equal(report.event_id, 'fixture');
    assert.deepEqual(report.exception.values[0], {
      type: 'TypeError', value: 'Browser error', stacktrace: { frames: [
        { filename: 'https://takeoutfix.example/_astro/tool.abc.js', lineno: 42, colno: 8, in_app: true },
      ] },
    });
    assert.equal(report.exception.values[1].type, 'Error');
  } finally {
    if (previousWindow === undefined) delete globalThis.window;
    else globalThis.window = previousWindow;
  }
});
