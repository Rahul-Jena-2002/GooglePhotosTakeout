export function isSafeExternalUrl(value: unknown): boolean {
  if (typeof value !== 'string' || !value || value !== value.trim()) return false;
  try {
    const url = new URL(value);
    return url.protocol === 'https:' && !!url.hostname && !url.username && !url.password && !url.hostname.toLowerCase().includes('takeoutfix');
  } catch {
    return false;
  }
}

export function isSafeAdImageUrl(value: unknown): value is string {
  if (typeof value !== 'string' || !value || value !== value.trim() || /[\u0000-\u001f\u007f]/.test(value)) return false;
  if (value.includes('\\')) return false;
  if (value.startsWith('/')) return !value.startsWith('//');
  if (!/^https:\/\//i.test(value)) return false;
  try {
    const url = new URL(value);
    return url.protocol === 'https:' && !!url.hostname && !url.username && !url.password;
  } catch {
    return false;
  }
}
