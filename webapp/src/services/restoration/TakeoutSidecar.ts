/** Safe JSON parser – blocks prototype pollution attacks */
export function safeParseJson(raw: string): Record<string, unknown> | null {
  try {
    const parsed = JSON.parse(raw, (key, value) => {
      if (key === '__proto__' || key === 'constructor' || key === 'prototype') {
        return undefined;
      }
      return value;
    });
    return typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

/** Return usable Takeout coordinates; zero/zero is commonly a missing-location placeholder. */
export function extractCoordinates(json: Record<string, unknown>): { lat: number; lng: number } | null {
  const number = (value: unknown) => typeof value === 'number' ? value :
    typeof value === 'string' && value.trim() ? Number(value) : NaN;
  for (const geo of [json.geoData, json.geoDataExif]) {
    if (!geo || typeof geo !== 'object') continue;
    const { latitude, longitude } = geo as Record<string, unknown>;
    const lat = number(latitude);
    const lng = number(longitude);
    if (Number.isFinite(lat) && Number.isFinite(lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180 &&
        (Math.abs(lat) > 0.0001 || Math.abs(lng) > 0.0001)) return { lat, lng };
  }
  return null;
}

/** Extract the best available timestamp (epoch seconds) from a parsed Takeout JSON */
export function extractTimestamp(json: Record<string, unknown> | null | undefined): number | null {
  if (!json || typeof json !== 'object') return null;

  const validSeconds = (seconds: number): number | null =>
    seconds > 0 && seconds <= 253402300799 ? seconds : null;
  const normalizeTimestamp = (value: number): number | null => {
    if (!Number.isFinite(value) || value <= 0) return null;
    const seconds = Math.floor(value > 100000000000 ? value / 1000 : value);
    return validSeconds(seconds);
  };
  const parseTsValue = (val: unknown): number | null => {
    if (typeof val === 'number') return normalizeTimestamp(val);
    if (typeof val === 'string') {
      const trimmed = val.trim();
      if (!trimmed || trimmed === '0') return null;
      const n = Number(trimmed);
      if (Number.isFinite(n) && n > 0) {
        return normalizeTimestamp(n);
      }
      const parsed = Date.parse(trimmed);
      if (!isNaN(parsed) && parsed > 0) {
        return validSeconds(Math.floor(parsed / 1000));
      }
    }
    return null;
  };

  for (const key of ['photoTakenTime', 'creationTime', 'modificationTime']) {
    const block = json[key];
    if (block && typeof block === 'object') {
      const tsVal = (block as Record<string, unknown>)['timestamp'];
      const parsed = parseTsValue(tsVal);
      if (parsed) return parsed;

      const formatted = (block as Record<string, unknown>)['formatted'];
      const parsedFormatted = parseTsValue(formatted);
      if (parsedFormatted) return parsedFormatted;
    }
  }

  for (const key of ['timestamp', 'photoTakenTime', 'creationTime', 'date']) {
    const parsed = parseTsValue(json[key]);
    if (parsed) return parsed;
  }

  return null;
}
// Takeout sidecars hold metadata only. Bound reads before allocating strings.
export const MAX_RESTORE_SIDECAR_BYTES = 1024 * 1024;

export function parseMediaSidecar(raw: string) {
  const metadata = safeParseJson(raw);
  if (!metadata) return null;

  const coordinates = extractCoordinates(metadata);
  const description = typeof metadata.description === 'string' ? metadata.description.trim() || undefined : undefined;
  let people: string[] | undefined;
  if (Array.isArray(metadata.people)) {
    people = [];
    for (const person of metadata.people as unknown[]) {
      const name = person && typeof person === 'object' && 'name' in person ? person.name : person;
      if (typeof name === 'string' && name.trim()) people.push(name.trim());
    }
  }
  return {
    epochSec: extractTimestamp(metadata),
    lat: coordinates?.lat ?? null,
    lng: coordinates?.lng ?? null,
    description,
    people,
  };
}
