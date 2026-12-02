/**
 * audit_cloudflare_security.js
 *
 * Automated Cloudflare security & configuration audit run during the build process.
 * Verifies:
 * 1. Cloudflare Pages _headers has all critical security headers (CSP, HSTS, X-Content-Type-Options, etc.).
 * 2. Cloudflare Pages _redirects has no open redirects or unvalidated external protocols.
 * 3. Client build directory (dist/client/) has no detected secrets, private keys, environment files, or source maps.
 * 4. Checks generated static assets against Cloudflare's per-file size limit.
 * 5. Checks that downloadable demo files referenced on the homepage are present.
 */

import fs from 'fs';
import path from 'path';
import { isSafeRedirectTarget } from './redirect_policy.js';

const DIST_DIR = path.resolve('dist/client');
const HEADERS_FILE = path.join(DIST_DIR, '_headers');
const REDIRECTS_FILE = path.join(DIST_DIR, '_redirects');

let errorCount = 0;
let warningCount = 0;

function logPass(msg) {
  console.log(`\x1b[32m✔ [PASS]\x1b[0m ${msg}`);
}

function logWarn(msg) {
  warningCount++;
  console.log(`\x1b[33m▲ [WARN]\x1b[0m ${msg}`);
}

function logFail(msg) {
  errorCount++;
  console.log(`\x1b[31m✖ [FAIL]\x1b[0m ${msg}`);
}

console.log('\n======================================================');
console.log('   CLOUDFLARE SECURITY & ASSET AUDIT (BUILD GATE)   ');
console.log('======================================================\n');

// 1. Audit Cloudflare _headers
if (!fs.existsSync(HEADERS_FILE)) {
  logFail('dist/client/_headers file not found! Cloudflare security headers missing.');
} else {
  const headersContent = fs.readFileSync(HEADERS_FILE, 'utf-8');
  const siteWideHeaders = new Map();
  const duplicateSiteWideHeaders = new Set();
  const detachedHeaders = new Set();
  let siteWideRule = false;
  for (const [index, line] of headersContent.split(/\r?\n/).entries()) {
    if (line.length > 2000) logFail(`Cloudflare _headers line ${index + 1} exceeds 2,000 characters.`);
    const rule = line.trim();
    if (!rule || rule.startsWith('#')) continue;
    if (!/^\s/.test(line)) {
      siteWideRule = rule === '/*';
      continue;
    }
    const detach = /^!\s+([\w-]+)$/.exec(rule);
    if (detach) detachedHeaders.add(detach[1].toLowerCase());
    const setting = /^([\w-]+):\s*(.*)$/.exec(rule);
    if (!setting) continue;
    const name = setting[1].toLowerCase();
    if (name === 'sourcemap' || name === 'x-sourcemap') {
      logFail(`Source map header found at _headers line ${index + 1}.`);
    }
    if (!siteWideRule) continue;
    if (siteWideHeaders.has(name)) duplicateSiteWideHeaders.add(name);
    siteWideHeaders.set(name, setting[2]);
  }

  const requiredHeaders = [
    { name: 'X-Content-Type-Options', pattern: /^nosniff$/i },
    { name: 'X-Frame-Options', pattern: /^(DENY|SAMEORIGIN)$/i },
    { name: 'Referrer-Policy', pattern: /^strict-origin-when-cross-origin$/i },
    { name: 'Permissions-Policy', pattern: /\S/ },
    { name: 'Strict-Transport-Security', pattern: /(?:^|;)\s*max-age\s*=\s*0*[1-9]\d*\s*(?:$|;)/i },
    { name: 'Cross-Origin-Opener-Policy', pattern: /^same-origin(?:-allow-popups)?$/i },
    { name: 'Content-Security-Policy', pattern: /\S/ }
  ];

  for (const { name, pattern } of requiredHeaders) {
    const key = name.toLowerCase();
    if (detachedHeaders.has(key)) {
      logFail(`A rule in _headers detaches required security header '${name}'.`);
    } else if (duplicateSiteWideHeaders.has(key) || !pattern.test(siteWideHeaders.get(key) ?? '')) {
      logFail(`Missing, duplicate, or misconfigured site-wide security header in _headers: '${name}'`);
    } else {
      logPass(`Cloudflare _headers defines site-wide '${name}'`);
    }
  }

  const baseUri = siteWideHeaders.get('content-security-policy')?.split(';')
    .map(directive => directive.trim())
    .find(directive => /^base-uri(?:\s|$)/i.test(directive));
  if (!/^base-uri\s+'none'$/i.test(baseUri ?? '')) {
    logFail("Site-wide Content-Security-Policy must set base-uri to 'none'.");
  }
}

// 2. Audit Cloudflare _redirects
if (fs.existsSync(REDIRECTS_FILE)) {
  const redirectsContent = fs.readFileSync(REDIRECTS_FILE, 'utf-8');
  const lines = redirectsContent.split('\n');
  let openRedirectFound = false;

  for (const [index, line] of lines.entries()) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;
    const parts = trimmed.split(/\s+/);
    if (parts.length >= 2) {
      const target = parts[1];
      if (!isSafeRedirectTarget(target)) {
        logFail(`Potentially unsafe redirect at _redirects line ${index + 1}.`);
        openRedirectFound = true;
      }
    }
  }
  if (!openRedirectFound) {
    logPass('Cloudflare _redirects has no open or insecure external redirects.');
  }
}

// 3. Scan public client assets for sensitive files and leaked secrets.
const FORBIDDEN_FILE_PATTERNS = [
  /^\.env/i,
  /^\.dev\.vars(?:\.|$)/i,
  /\.pem$/i,
  /\.(?:key|p12|pfx)$/i,
  /serviceAccountKey.*\.json$/i,
  /credentials\.properties$/i,
  /\.map$/i,
  /\.git/i
];

const SECRET_CONTENT_PATTERNS = [
  { name: 'Private Key Block', regex: /-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----\s*[A-Za-z0-9+/=]{40,}/ },
  { name: 'AWS Access Key Secret', regex: /(aws_secret_access_key|aws_session_token)\s*=\s*[A-Za-z0-9\/+=]{40}/i },
  { name: 'Stripe Secret Key', regex: /sk_live_(?!x{6,})[0-9a-zA-Z]{24,}/ },
  { name: 'Google Private Key JSON', regex: /"private_key":\s*"-----BEGIN PRIVATE KEY[^\"]{40,}/ }
];

const BINARY_EXTENSIONS = new Set([
  '.png', '.jpg', '.jpeg', '.webp', '.ico', '.woff', '.woff2', '.ttf', '.eot', '.wasm', '.mp4', '.webm'
]);
const MAX_STATIC_ASSET_BYTES = 25 * 1024 * 1024;

function scanDirectory(dir) {
  if (!fs.existsSync(dir)) return;
  const entries = fs.readdirSync(dir, { withFileTypes: true });

  for (const entry of entries) {
    const fullPath = path.join(dir, entry.name);
    const relPath = path.relative(DIST_DIR, fullPath);
    if (FORBIDDEN_FILE_PATTERNS.some(pattern => pattern.test(entry.name))) {
      logFail(`Forbidden sensitive ${entry.isDirectory() ? 'directory' : 'file'} found in public dist output: ${relPath}`);
      continue;
    }
    if (!entry.isDirectory() && !entry.isFile()) {
      logFail(`Unsupported filesystem entry in public dist output: ${relPath}`);
      continue;
    }

    if (entry.isDirectory()) {
      scanDirectory(fullPath);
    } else {
      try {
        if (fs.statSync(fullPath).size > MAX_STATIC_ASSET_BYTES) {
          logFail(`Static asset exceeds the 25 MiB Cloudflare Workers limit: ${relPath}`);
          continue;
        }
      } catch {
        logFail(`Could not check static asset size: ${relPath}`);
      }
      const ext = path.extname(entry.name).toLowerCase();
      if (ext === '.wasm') {
        try {
          const module = new WebAssembly.Module(fs.readFileSync(fullPath));
          if (['sourceMappingURL', 'external_debug_info', '.debug_info', '.debug_line']
            .some(section => WebAssembly.Module.customSections(module, section).length > 0)) {
            logFail(`WebAssembly source map or debug information found in public dist output: ${relPath}`);
          }
        } catch {
          logFail(`Could not inspect WebAssembly client asset: ${relPath}`);
        }
        continue;
      }
      if (!BINARY_EXTENSIONS.has(ext)) {
        try {
          const content = fs.readFileSync(fullPath, 'utf-8');
          if (['.js', '.mjs', '.cjs', '.css', '.html', '.htm'].includes(ext)) {
            const reference = /(?:\/\/|\/\*)[#@]\s*sourceMappingURL\s*=\s*(\S+)/i.exec(content);
            if (reference) {
              const kind = /^data:/i.test(reference[1]) ? 'Inline source map' : 'Source map reference';
              logFail(`${kind} found in public dist output: ${relPath}`);
            }
          }
          for (const { name, regex } of SECRET_CONTENT_PATTERNS) {
            if (regex.test(content)) {
              logFail(`Secret pattern (${name}) detected in built client bundle: ${relPath}`);
            }
          }
        } catch {
          logFail(`Could not inspect client output: ${relPath}`);
        }
      }
    }
  }
}

if (fs.existsSync(DIST_DIR)) {
  const errorsBeforeScan = errorCount;
  scanDirectory(DIST_DIR);
  if (errorCount === errorsBeforeScan) {
    logPass('Scanned client output for known secret patterns and forbidden files.');
  }
} else {
  logFail('dist/client/ directory does not exist. Client build output missing.');
}

const homepage = path.join(DIST_DIR, 'index.html');
if (fs.existsSync(homepage)) {
  const markup = fs.readFileSync(homepage, 'utf8');
  const demoAssets = new Set(Array.from(
    markup.matchAll(/\s(?:href|src)="\/(samples\/[a-z0-9][a-z0-9._-]*)"/gi),
    match => match[1],
  ));
  const errorsBeforeDemo = errorCount;
  for (const asset of demoAssets) {
    const file = fs.statSync(path.join(DIST_DIR, asset), { throwIfNoEntry: false });
    if (!file?.isFile() || file.size === 0) logFail(`Homepage demo asset missing or empty: ${asset}`);
  }
  if (demoAssets.size && errorCount === errorsBeforeDemo) logPass('Homepage demo assets are present.');
}

console.log('\n------------------------------------------------------');
console.log(`Audit Finished: ${errorCount} error(s), ${warningCount} warning(s).`);
console.log('------------------------------------------------------\n');

if (errorCount > 0) {
  console.error('\x1b[31m[BUILD HALTED] Cloudflare Security Audit failed. Correct errors before deploying.\x1b[0m\n');
  process.exit(1);
} else {
  console.log('\x1b[32m[BUILD SUCCESS] Cloudflare Security Audit passed.\x1b[0m\n');
  process.exit(0);
}
