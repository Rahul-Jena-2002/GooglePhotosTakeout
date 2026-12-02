const PRODUCTION_GATEWAY = 'https://us-central1-takeout-fix.cloudfunctions.net/geminiToolGateway';

export function resolveGatewayBase(configured: string | undefined, isDev: boolean): string {
  if (isDev && !configured) throw new Error('Configure a local gateway URL for development.');
  const url = new URL(configured || PRODUCTION_GATEWAY);
  if (url.username || url.password || url.search || url.hash) {
    throw new Error('Gateway URL cannot contain credentials, a query or a fragment.');
  }
  if (isDev && (!['http:', 'https:'].includes(url.protocol) || !['localhost', '127.0.0.1', '[::1]'].includes(url.hostname))) {
    throw new Error('Development gateway must use a local address.');
  }
  if (!isDev && url.protocol !== 'https:') throw new Error('Production gateway must use HTTPS.');
  return url.toString().replace(/\/$/, '');
}
