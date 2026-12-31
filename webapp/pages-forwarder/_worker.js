// Pages service binding preserves the original request URL and streams its body.
export default {
  async fetch(request, env) {
    const { pathname, searchParams } = new URL(request.url);
    // Keep the deployed Astro site intact while its source and the repository differ.
    if (request.method === 'GET' && /^\/download\/?$/.test(pathname)) {
      const fresh = new Request(request);
      fresh.headers.delete('If-None-Match');
      fresh.headers.delete('If-Modified-Since');
      const response = await env.WEBSITE.fetch(fresh);
      if (response.status !== 200 || !/^text\/html\b/i.test(response.headers.get('Content-Type'))) return response;
      const linux = 'section[aria-label="TakeoutFix for Linux"]';
      const release = 'https://github.com/Rahul-Jena-2002/GooglePhotosTakeout/releases/download/v3.0.3';
      const replace = value => ({ element(el) { el.setInnerContent(value); } });
      const result = new HTMLRewriter()
        .on('main header > p.mt-4', replace('Restore dates and locations on Windows or Linux. Linux downloads are in beta. The macOS build is still being tested.'))
        .on(linux + ' > div > p', replace('Beta · 64-bit Intel or AMD'))
        .on(linux + ' > p.mt-2', replace('Choose DEB for Debian or Ubuntu, RPM for Fedora, or the portable archive for other compatible Linux distributions. Perl is required for ExifTool.'))
        .on(linux + ' > a[href="/tool"]', { element(el) {
          el.setAttribute('href', '/api/download?target=linux');
          el.setInnerContent('Download DEB for Debian / Ubuntu');
          el.after(`<p class="mt-3 text-center text-sm"><a class="underline underline-offset-4" href="${release}/TakeoutFix.rpm">Download RPM for Fedora (DNF)</a> · <a class="underline underline-offset-4" href="${release}/TakeoutFix-linux-x86_64.tar.gz">Download portable TAR.GZ</a></p>`, { html: true });
        } })
        .on(linux + ' a[href="/support?tab=feedback"]', replace('Share your Linux version and feedback'))
        .on('section[aria-labelledby="os-install-guides"] > div.grid > div:nth-child(3) > p', replace('From your download folder, run sudo apt install ./TakeoutFix.deb or sudo dnf install ./TakeoutFix.rpm. For the portable version, extract TakeoutFix-linux-x86_64.tar.gz and run ./TakeoutFix/bin/TakeoutFix.'))
        .on('.download-card > p.mt-4', { text(chunk) {
          if (chunk.text.includes('Verify the Windows installer')) chunk.replace(chunk.text.replace('Verify the Windows installer', 'Verify your download'));
        } })
        .transform(response);
      for (const name of ['ETag', 'Last-Modified', 'Content-Length']) result.headers.delete(name);
      return result;
    }
    // Serve Firebase's OAuth popup and iframe at the site's own origin.
    if (pathname.startsWith('/__/auth/')) {
      if (!['GET', 'HEAD', 'POST'].includes(request.method)) return new Response(null, { status: 405 });
      const target = new URL('https://takeout-fix.firebaseapp.com');
      target.pathname = pathname;
      target.search = new URL(request.url).search;
      const headers = new Headers();
      for (const name of ['Accept', 'Content-Type', 'Accept-Language']) {
        if (request.headers.has(name)) headers.set(name, request.headers.get(name));
      }
      const upstream = await fetch(target, {
        method: request.method, headers, body: request.body, redirect: 'manual',
      });
      const result = new Response(upstream.body, upstream);
      result.headers.delete('Set-Cookie');
      result.headers.set('Cache-Control', 'private, no-store');
      result.headers.set('Referrer-Policy', 'no-referrer');
      return result;
    }
    if (request.method !== 'GET' || !/^\/login\/?$/.test(pathname)) return env.WEBSITE.fetch(request);

    // This standalone Pages worker cannot import the browser's desktopAuth.ts.
    const ports = [...searchParams.getAll('desktop_port'), ...searchParams.getAll('port')];
    const port = ports[0];
    const states = searchParams.getAll('state');
    if (!/^[1-9]\d{0,4}$/.test(port) || Number(port) > 65535 || ports.some(p => p !== port) ||
        states.length !== 1 || !/^[A-Za-z0-9_-]{43}$/.test(states[0])) return env.WEBSITE.fetch(request);

    // A cached 304 could reuse a policy for a previous desktop session.
    const fresh = new Request(request);
    fresh.headers.delete('If-None-Match');
    fresh.headers.delete('If-Modified-Since');
    const response = await env.WEBSITE.fetch(fresh);
    if (response.status !== 200 || !/^text\/html\b/i.test(response.headers.get('Content-Type'))) return response;
    const headers = new Headers(response.headers);
    const policy = headers.get('Content-Security-Policy');
    if (policy) headers.set('Content-Security-Policy', policy.replace(
      /(^|;\s*)connect-src\s/i, `$1connect-src http://127.0.0.1:${port}/callback `
    ));
    headers.set('Cache-Control', 'private, no-store');
    headers.set('Referrer-Policy', 'no-referrer');
    return new Response(response.body, { headers });
  },
};
