const profileFields = [
  'uid', 'email', 'displayName', 'photoURL', 'firstName', 'lastName', 'username',
  'plan', 'licenseType', 'startedAt', 'expiresAt', 'passExpiredAt', 'createdAt',
  'usedBytes', 'usedFiles', 'totalBytesProcessed', 'totalFilesProcessed',
  'lifetimeFiles', 'lifetimeBytes', 'suspended', 'supportWithAds',
] as const;

export function serializeCachedUserProfile(profile: Partial<Record<(typeof profileFields)[number], unknown>>): string {
  const cached: Record<string, string | number | boolean | null> = {};
  for (const field of profileFields) {
    const value = profile[field];
    if (value === null || typeof value === 'string' || typeof value === 'boolean'
      || (typeof value === 'number' && Number.isFinite(value))) {
      cached[field] = value;
    }
  }
  return JSON.stringify(cached);
}

export function readCachedUserProfile(storage?: Storage) {
  let cached = null;
  try {
    storage ??= globalThis.localStorage;
    const saved = storage.getItem('takeoutfix_user_data');
    if (!saved) return null;
    const profile = JSON.parse(saved);
    if (!profile || typeof profile !== 'object' || Array.isArray(profile)) return null;
    const sanitized = serializeCachedUserProfile(profile);
    cached = JSON.parse(sanitized);
    if (sanitized !== saved) storage.setItem('takeoutfix_user_data', sanitized);
  } catch {
    // The sanitized profile can still be used if storage only fails on write.
    return cached;
  }
  return cached;
}
