/**
 * Guest Quota Tracker
 * Tracks a cumulative 100-file guest allowance locally.
 * Signed-in use has no product quota. Browser storage can be cleared or changed.
 */

import { indexedDbService } from "../lib/indexedDbService.ts";

export const GUEST_MAX_FILES = 100;

export function guestQuotaDecision(usedFiles: number, reservedFiles: number): 'fit' | 'wait' | 'limit' {
  if (usedFiles >= GUEST_MAX_FILES) return 'limit';
  return usedFiles + reservedFiles >= GUEST_MAX_FILES ? 'wait' : 'fit';
}

const STORAGE_KEY = "takeoutfix_guest_usage_v1";
const COOKIE_NAME = "takeoutfix_gq_v1";

export interface GuestUsage {
  files: number;
  bytes: number;
  updatedAt: number;
}

let memoryUsage: GuestUsage = { files: 0, bytes: 0, updatedAt: 0 };
let idbSync: Promise<void> | null = null;

function readCookie(): { files: number; bytes: number } | null {
  if (typeof document === "undefined") return null;
  try {
    const match = document.cookie.match(new RegExp(`(?:^|; )${COOKIE_NAME}=([^;]*)`));
    if (match && match[1]) {
      const parts = decodeURIComponent(match[1]).split(":");
      const files = parseInt(parts[0], 10);
      const bytes = parseInt(parts[1], 10);
      if (!isNaN(files) && !isNaN(bytes)) {
        return { files: Math.max(0, files), bytes: Math.max(0, bytes) };
      }
    }
  } catch (_) {}
  return null;
}

function writeCookie(files: number, bytes: number) {
  if (typeof document === "undefined") return;
  try {
    const val = encodeURIComponent(`${files}:${bytes}`);
    document.cookie = `${COOKIE_NAME}=${val}; path=/; max-age=31536000; SameSite=Lax`;
  } catch (_) {}
}

export function getGuestUsage(): GuestUsage {
  if (typeof window === "undefined") {
    return { files: 0, bytes: 0, updatedAt: 0 };
  }

  let localFiles = 0;
  let localBytes = 0;
  let updatedAt = Date.now();

  // 1. Read from localStorage
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (raw) {
      const parsed = JSON.parse(raw);
      localFiles = typeof parsed.files === "number" && !isNaN(parsed.files) ? Math.max(0, parsed.files) : 0;
      localBytes = typeof parsed.bytes === "number" && !isNaN(parsed.bytes) ? Math.max(0, parsed.bytes) : 0;
      updatedAt = parsed.updatedAt || Date.now();
    }
  } catch (_) {}

  // 2. Read from Cookie (resurrects if localStorage was wiped)
  const cookieVal = readCookie();
  if (cookieVal) {
    localFiles = Math.max(localFiles, cookieVal.files);
    localBytes = Math.max(localBytes, cookieVal.bytes);
  }

  // 3. Compare with in-memory usage
  localFiles = Math.max(localFiles, memoryUsage.files);
  localBytes = Math.max(localBytes, memoryUsage.bytes);

  memoryUsage = { files: localFiles, bytes: localBytes, updatedAt };

  // Re-persist so cleared vault is immediately self-healed
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(memoryUsage));
    writeCookie(localFiles, localBytes);
  } catch (_) {}

  // 4. Background sync with IndexedDB
  if (!idbSync) {
    idbSync = indexedDbService.get('telemetry', 'guest_quota').then(async (idbVal: any) => {
      if (idbVal && typeof idbVal.files === 'number') {
        const idbFiles = Math.max(0, idbVal.files);
        const idbBytes = Math.max(0, idbVal.bytes || 0);
        if (idbFiles > memoryUsage.files || idbBytes > memoryUsage.bytes) {
          recordGuestUsage(idbFiles - memoryUsage.files, idbBytes - memoryUsage.bytes);
        }
      } else {
        await indexedDbService.set('telemetry', 'guest_quota', memoryUsage);
      }
    }).catch(error => {
      idbSync = null;
      throw error;
    });
    void idbSync.catch(() => console.warn('Could not load saved guest usage.'));
  }

  return memoryUsage;
}

export async function ensureGuestUsageLoaded(): Promise<GuestUsage> {
  getGuestUsage();
  if (idbSync) await idbSync;
  return getGuestUsage();
}

export function recordGuestUsage(files: number, bytes: number): GuestUsage {
  const current = getGuestUsage();
  const next: GuestUsage = {
    files: current.files + Math.max(0, files),
    bytes: current.bytes + Math.max(0, bytes),
    updatedAt: Date.now(),
  };

  memoryUsage = next;

  if (typeof window !== "undefined") {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
    } catch (_) {}
    writeCookie(next.files, next.bytes);
    try {
      indexedDbService.set('telemetry', 'guest_quota', next).catch(() => {});
    } catch (_) {}
  }
  return next;
}
