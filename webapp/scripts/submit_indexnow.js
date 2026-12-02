import { readFileSync } from 'node:fs';

// The generated sitemap contains the canonical, indexable pages.
const sitemap = readFileSync(new URL('../public/sitemap.xml', import.meta.url), 'utf8');
const canonicalUrls = [...sitemap.matchAll(/<loc>(https:\/\/[^<]+)<\/loc>/g)].map(([, loc]) => new URL(loc));
if (!canonicalUrls.length) throw new Error('No canonical URLs found in the sitemap.');

const site = new URL(process.env.SITE_URL || canonicalUrls[0].origin);
if (site.protocol !== 'https:' || site.href !== site.origin + '/') {
  throw new Error('SITE_URL must be an HTTPS origin.');
}
const urlList = [...new Set(canonicalUrls.map(url => new URL(url.pathname, site).href))];

if (process.argv.includes('--dry-run')) {
  console.log(urlList.join('\n'));
} else {
  const key = process.env.INDEXNOW_KEY;
  if (!key || !/^[A-Za-z0-9-]{8,128}$/.test(key)) {
    throw new Error('Set INDEXNOW_KEY to the published IndexNow verification key.');
  }

  const response = await fetch('https://api.indexnow.org/indexnow', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
    body: JSON.stringify({ host: site.host, key, keyLocation: new URL(key + '.txt', site).href, urlList }),
    redirect: 'error',
    signal: AbortSignal.timeout(15000),
  });

  if (response.status === 200) {
    console.log(`IndexNow received ${urlList.length} URLs.`);
  } else if (response.status === 202) {
    console.log(`IndexNow received ${urlList.length} URLs and is verifying ownership.`);
  } else {
    throw new Error(`IndexNow submission failed with HTTP ${response.status}.`);
  }
}

