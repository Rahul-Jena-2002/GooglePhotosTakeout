export const prerender = false;
import type { APIRoute } from 'astro';
import { jsonResponse } from '../../lib/api/apiResponse';

const UPSTREAM_BASE = 'https://github.com/Rahul-Jena-2002/GooglePhotosTakeout/releases/latest/download';

const TARGET_FILES: Record<string, { file: string; contentType: string; attachment: boolean }> = {
  windows: { file: 'TakeoutFix-Setup.exe', contentType: 'application/vnd.microsoft.portable-executable', attachment: true },
  'windows-msi': { file: 'TakeoutFix-Setup.msi', contentType: 'application/x-msi', attachment: true },
  macos: { file: 'TakeoutFix.dmg', contentType: 'application/x-apple-diskimage', attachment: true },
  linux: { file: 'TakeoutFix.deb', contentType: 'application/vnd.debian.binary-package', attachment: true },
  checksums: { file: 'SHA256SUMS.txt', contentType: 'text/plain; charset=utf-8', attachment: false },
  update: { file: 'update.json', contentType: 'application/json; charset=utf-8', attachment: false },
};

export const GET: APIRoute = async ({ request, url }) => {
  const target = (url.searchParams.get('target') || '').toLowerCase();
  const entry = TARGET_FILES[target];
  if (!entry) {
    return jsonResponse(400, { error: 'Unsupported download target.' });
  }

  try {
    const upstream = await fetch(`${UPSTREAM_BASE}/${entry.file}`, {
      method: request.method === 'HEAD' ? 'HEAD' : 'GET',
      redirect: 'follow',
      headers: { 'User-Agent': 'TakeoutFix-Download-Proxy/3.0' },
    });

    if (!upstream.ok) {
      return jsonResponse(502, { error: `Release package temporarily unavailable (HTTP ${upstream.status}).` });
    }

    if (target === 'update' && request.method !== 'HEAD') {
      const data = (await upstream.json()) as Record<string, any>;
      const siteOrigin = 'https://takeoutfix.pages.dev/api/download?target=';
      const platforms = data?.platforms || {};
      if (platforms['windows-x64']) platforms['windows-x64'].url = `${siteOrigin}windows-msi`;
      if (platforms['macos-x64']) platforms['macos-x64'].url = `${siteOrigin}macos`;
      if (platforms['macos-arm64']) platforms['macos-arm64'].url = `${siteOrigin}macos`;
      if (platforms['linux-x64']) platforms['linux-x64'].url = `${siteOrigin}linux`;
      return new Response(JSON.stringify(data, null, 2), {
        status: 200,
        headers: {
          'Content-Type': entry.contentType,
          'Cache-Control': 'public, max-age=300',
        },
      });
    }

    const headers = new Headers();
    headers.set('Content-Type', entry.contentType);
    headers.set('X-Content-Type-Options', 'nosniff');
    if (entry.attachment) {
      headers.set('Content-Disposition', `attachment; filename="${entry.file}"`);
    }
    const contentLength = upstream.headers.get('content-length');
    if (contentLength) headers.set('Content-Length', contentLength);
    headers.set('Cache-Control', 'public, max-age=300');

    return new Response(request.method === 'HEAD' ? null : upstream.body, {
      status: 200,
      headers,
    });
  } catch {
    return jsonResponse(502, { error: 'Could not reach release server.' });
  }
};
