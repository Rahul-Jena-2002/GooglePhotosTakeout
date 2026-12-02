import { test } from 'node:test';
import assert from 'node:assert/strict';
import { isSafeAdImageUrl, isSafeExternalUrl } from '../src/lib/safeExternalUrl.ts';

test('advertising destinations require an external HTTPS URL without credentials', () => {
  assert.equal(isSafeExternalUrl('https://example.com/product'), true);
  for (const url of ['javascript:alert(1)', 'data:text/html,hello', '//example.com', '/local', 'http://example.com', 'https://user:pass@example.com', 'https://takeoutfix.pages.dev', ' https://example.com']) {
    assert.equal(isSafeExternalUrl(url), false, url);
  }
});

test('sponsor images allow HTTPS and local asset paths without credentials', () => {
  for (const url of ['https://example.com/image.jpg', '/images/sponsor.webp', 'https://takeoutfix.pages.dev/logo.png']) {
    assert.equal(isSafeAdImageUrl(url), true, url);
  }
  for (const url of ['//example.com/banner', '/\\example.com/banner', '/\nexample.com/banner', 'http://example.com/image.jpg',
    'https://user:pass@example.com/banner', 'https:example.com/banner', 'data:image/png;base64,AA==', ' relative.jpg']) {
    assert.equal(isSafeAdImageUrl(url), false, url);
  }
});
