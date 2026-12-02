import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdtempSync, mkdirSync, readFileSync, rmSync, truncateSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

test('the build audit checks the homepage demo files in public output', () => {
  const dir = mkdtempSync(join(tmpdir(), 'takeoutfix-demo-assets-'));
  try {
    const client = join(dir, 'dist', 'client');
    mkdirSync(join(client, 'samples'), { recursive: true });
    copyFileSync(fileURLToPath(new URL('../public/_headers', import.meta.url)), join(client, '_headers'));
    writeFileSync(join(client, 'index.html'), '<img src="/samples/demo.jpg"><a href="/samples/demo.zip">Download sample</a>');
    writeFileSync(join(client, 'samples', 'demo.jpg'), '');
    const script = fileURLToPath(new URL('../scripts/audit_cloudflare_security.js', import.meta.url));
    const audit = () => spawnSync(process.execPath, [script], { cwd: dir, encoding: 'utf8' });
    const missing = audit();
    assert.equal(missing.status, 1);
    assert.match(missing.stdout, /missing or empty: samples\/demo\.jpg/);
    assert.match(missing.stdout, /missing or empty: samples\/demo\.zip/);
    writeFileSync(join(client, 'samples', 'demo.jpg'), 'fixture');
    writeFileSync(join(client, 'samples', 'demo.zip'), 'fixture');
    assert.equal(audit().status, 0);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('the build audit rejects assets above the Cloudflare size limit', () => {
  const dir = mkdtempSync(join(tmpdir(), 'takeoutfix-asset-limit-'));
  try {
    const client = join(dir, 'dist', 'client');
    mkdirSync(client, { recursive: true });
    copyFileSync(fileURLToPath(new URL('../public/_headers', import.meta.url)), join(client, '_headers'));
    const asset = join(client, 'example.mp4');
    writeFileSync(asset, '');
    const script = fileURLToPath(new URL('../scripts/audit_cloudflare_security.js', import.meta.url));
    const audit = () => spawnSync(process.execPath, [script], { cwd: dir, encoding: 'utf8' });
    truncateSync(asset, 25 * 1024 * 1024);
    assert.equal(audit().status, 0);
    truncateSync(asset, 25 * 1024 * 1024 + 1);
    const result = audit();
    assert.equal(result.status, 1);
    assert.match(result.stderr + result.stdout, /exceeds the 25 MiB Cloudflare Workers limit/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('the build audit rejects a public WebAssembly source map section', () => {
  const dir = mkdtempSync(join(tmpdir(), 'takeoutfix-wasm-map-'));
  try {
    const client = join(dir, 'dist', 'client');
    mkdirSync(client, { recursive: true });
    copyFileSync(fileURLToPath(new URL('../public/_headers', import.meta.url)), join(client, '_headers'));
    const script = fileURLToPath(new URL('../scripts/audit_cloudflare_security.js', import.meta.url));
    const audit = () => spawnSync(process.execPath, [script], { cwd: dir, encoding: 'utf8' });
    const file = join(client, 'example.wasm');
    const header = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
    writeFileSync(file, header);
    assert.equal(audit().status, 0);
    const name = Buffer.from('sourceMappingURL');
    const url = Buffer.from('example.debug');
    const customSection = Buffer.concat([Buffer.from([0, 2 + name.length + url.length, name.length]), name, Buffer.from([url.length]), url]);
    writeFileSync(file, Buffer.concat([header, customSection]));
    const result = audit();
    assert.equal(result.status, 1);
    assert.match(result.stdout, /WebAssembly source map or debug information.*example\.wasm/);
    assert.doesNotMatch(result.stdout, /example\.debug/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('the build audit rejects oversized Cloudflare header lines', () => {
  const dir = mkdtempSync(join(tmpdir(), 'takeoutfix-header-limit-'));
  try {
    const client = join(dir, 'dist', 'client');
    mkdirSync(client, { recursive: true });
    const original = fileURLToPath(new URL('../public/_headers', import.meta.url));
    const headers = join(client, '_headers');
    copyFileSync(original, headers);
    const script = fileURLToPath(new URL('../scripts/audit_cloudflare_security.js', import.meta.url));
    const audit = () => spawnSync(process.execPath, [script], { cwd: dir, encoding: 'utf8' });
    assert.equal(audit().status, 0);
    writeFileSync(headers, `/*\n  X-Long: ${'x'.repeat(2000)}\n`, { flag: 'a' });
    const result = audit();
    assert.equal(result.status, 1);
    assert.match(result.stdout + result.stderr, /exceeds 2,000 characters/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('the build audit requires active site-wide security headers', () => {
  const dir = mkdtempSync(join(tmpdir(), 'takeoutfix-header-rules-'));
  try {
    const client = join(dir, 'dist', 'client');
    mkdirSync(client, { recursive: true });
    const original = readFileSync(new URL('../public/_headers', import.meta.url), 'utf8');
    const headers = join(client, '_headers');
    const script = fileURLToPath(new URL('../scripts/audit_cloudflare_security.js', import.meta.url));
    const audit = () => spawnSync(process.execPath, [script], { cwd: dir, encoding: 'utf8' });
    writeFileSync(headers, original);
    assert.equal(audit().status, 0);
    const incomplete = original
      .replace('  X-Frame-Options: DENY', '  # X-Frame-Options: DENY')
      .replace('max-age=31536000; includeSubDomains', 'max-age=0; includeSubDomains');
    writeFileSync(headers, `${incomplete}\n/test-only\n  X-Frame-Options: DENY\n  ! X-Content-Type-Options\n`);
    const result = audit();
    assert.equal(result.status, 1);
    assert.match(result.stdout, /site-wide security header.*X-Frame-Options/);
    assert.match(result.stdout, /site-wide security header.*Strict-Transport-Security/);
    assert.match(result.stdout, /detaches.*X-Content-Type-Options/);
    writeFileSync(headers, original.replace("base-uri 'none'; ", ""));
    const missingPolicy = audit();
    assert.equal(missingPolicy.status, 1);
    assert.match(missingPolicy.stdout, /must set base-uri to 'none'/);
    writeFileSync(headers, original.replace("base-uri 'none';", "base-uri 'self'; base-uri 'none';"));
    const weakPolicy = audit();
    assert.equal(weakPolicy.status, 1);
    assert.match(weakPolicy.stdout, /must set base-uri to 'none'/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('the build audit rejects source maps and private client artifacts', () => {
  const dir = mkdtempSync(join(tmpdir(), 'takeoutfix-source-map-'));
  try {
    const client = join(dir, 'dist', 'client');
    mkdirSync(client, { recursive: true });
    const headers = readFileSync(new URL('../public/_headers', import.meta.url), 'utf8');
    writeFileSync(join(client, '_headers'), `${headers}\n/_astro/*\n  SourceMap: /generated.debug\n  x-SOURCEmap: /legacy.debug\n`);
    const script = fileURLToPath(new URL('../scripts/audit_cloudflare_security.js', import.meta.url));
    writeFileSync(join(client, 'example.js.map'), '{"version":3}');
    writeFileSync(join(client, 'example.js'), '//# sourceMappingURL=data:application/json;base64,e30=');
    writeFileSync(join(client, 'index.html'), '<style>/*# sourceMappingURL=data:application/json;base64,e30= */</style>');
    writeFileSync(join(client, 'external.js'), '//# sourceMappingURL=generated.debug');
    mkdirSync(join(client, '.git'));
    writeFileSync(join(client, 'identity.pfx'), 'fixture');
    const result = spawnSync(process.execPath, [script], { cwd: dir, encoding: 'utf8' });
    assert.equal(result.status, 1);
    assert.equal([...result.stdout.matchAll(/Source map header found at _headers line \d+/g)].length, 2);
    assert.doesNotMatch(result.stdout, /\/(?:generated|legacy)\.debug/);
    assert.match(result.stdout + result.stderr, /Forbidden sensitive file.*example\.js\.map/);
    assert.match(result.stdout + result.stderr, /Inline source map.*example\.js/);
    assert.match(result.stdout + result.stderr, /Inline source map.*index\.html/);
    assert.match(result.stdout + result.stderr, /Source map reference.*external\.js/);
    assert.match(result.stdout + result.stderr, /Forbidden sensitive directory.*\.git/);
    assert.match(result.stdout + result.stderr, /Forbidden sensitive file.*identity\.pfx/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
