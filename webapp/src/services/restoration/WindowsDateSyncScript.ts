/**
 * WindowsDateSyncScript.ts (Cross-Platform Date Sync Engine)
 * Generates self-contained scripts to synchronize OS File Explorer / Finder
 * modification time (and Windows creation time) with restored media timestamps.
 */

export function generateSyncBatContent(): string {
  return `@echo off
setlocal DisableDelayedExpansion
set "TAKEOUTFIX_SCRIPT_DIR=%~dp0"
title TakeoutFix - Windows Timestamp Synchronizer
color 0b
echo ======================================================================
echo           TakeoutFix - Windows File Timestamp Synchronizer
echo ======================================================================
echo.
echo Syncing File Explorer 'Date Modified' and 'Date Created' to match
echo the photo and video taken times...
echo.

powershell.exe -NoProfile -Command ^
  "$scriptDir = $env:TAKEOUTFIX_SCRIPT_DIR; " ^
  "$jsonPath = Join-Path $scriptDir 'file_timestamps.json'; " ^
  "if (Test-Path -LiteralPath $jsonPath) { " ^
  "  Write-Host 'Loading timestamp catalog...' -ForegroundColor Cyan; " ^
  "  $items = Get-Content -LiteralPath $jsonPath -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop; " ^
  "  $synced = 0; $total = 0; " ^
  "  foreach ($item in $items) { " ^
  "    $total++; $relative = $item.path; $epoch = $item.epoch; " ^
  "    if ($relative -isnot [string] -or $relative.Contains([char]92) -or $relative.Contains(':')) { continue }; " ^
  "    if (($epoch -isnot [int] -and $epoch -isnot [long]) -or $epoch -le 0 -or $epoch -gt 253402300799) { continue }; " ^
  "    try { " ^
  "      $target = $scriptDir; $f = $null; " ^
  "      foreach ($part in $relative.Split('/')) { " ^
  "        if (!$part -or $part.EndsWith('.') -or $part.EndsWith(' ')) { throw 'Invalid file path' }; " ^
  "        $target = Join-Path $target $part; " ^
  "        $f = Get-Item -LiteralPath $target -Force -ErrorAction Stop; " ^
  "        if ($f.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Linked file or folder' }; " ^
  "      }; " ^
  "      if ($f -isnot [IO.FileInfo] -or $f.LinkType) { continue }; " ^
  "      $dt = [DateTimeOffset]::FromUnixTimeSeconds([Math]::Max([long]315532800, $epoch)).UtcDateTime; " ^
  "      $f.CreationTimeUtc = $dt; $f.LastWriteTimeUtc = $dt; $synced++; " ^
  "    } catch { continue }; " ^
  "  }; " ^
  "  Write-Host ('Updated ' + $synced + ' files. Skipped ' + ($total - $synced) + '.'); " ^
  "} else { " ^
  "  Write-Error 'file_timestamps.json was not found next to this script. No files were changed.'; " ^
  "}"

echo.
echo ======================================================================
echo Review the result above. Press any key to exit.
pause >nul
`;
}

export function generateSyncShContent(): string {
  return `#!/bin/bash
# ======================================================================
# TakeoutFix - macOS & Linux File Timestamp Synchronizer
# ======================================================================
DIR="$(cd -- "$(dirname "\${BASH_SOURCE[0]}")" >/dev/null 2>&1 && pwd -P)" || exit 1
JSON_PATH="$DIR/file_timestamps.json"
export TAKEOUTFIX_SCRIPT_DIR="$DIR" TAKEOUTFIX_JSON_PATH="$JSON_PATH"

echo "======================================================================"
echo "          TakeoutFix - macOS & Linux Timestamp Synchronizer"
echo "======================================================================"
echo ""
echo "Syncing Finder / File Manager timestamps to match photo taken times..."
echo ""

if [ -f "$JSON_PATH" ]; then
  if command -v python3 >/dev/null 2>&1; then
    python3 - <<'PYTHON' || exit 1
import json, os, stat
with open(os.environ['TAKEOUTFIX_JSON_PATH'], encoding='utf-8') as f:
    items = json.load(f)
if not isinstance(items, list):
    raise SystemExit('Invalid timestamp catalog.')
root = os.environ['TAKEOUTFIX_SCRIPT_DIR']
synced = 0
for item in items:
    if not isinstance(item, dict):
        continue
    name, epoch = item.get('path'), item.get('epoch')
    if not isinstance(name, str) or chr(92) in name or ':' in name:
        continue
    parts = name.split('/')
    if any(part in ('', '.', '..') for part in parts) or type(epoch) is not int or not 0 < epoch <= 253402300799:
        continue
    if os.name == 'nt' and any(part.endswith(('.', ' ')) for part in parts):
        continue
    try:
        target = root
        for part in parts:
            target = os.path.join(target, part)
            info = os.lstat(target)
            if stat.S_ISLNK(info.st_mode) or getattr(info, 'st_file_attributes', 0) & getattr(stat, 'FILE_ATTRIBUTE_REPARSE_POINT', 0):
                raise ValueError('Linked file or folder')
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
            continue
        os.utime(target, ns=(info.st_atime_ns, epoch * 1000000000),
                 follow_symlinks=os.utime not in os.supports_follow_symlinks)
        synced += 1
    except (OSError, ValueError, OverflowError):
        continue
print(f'Updated {synced} files. Skipped {len(items) - synced}.')
PYTHON
  elif command -v node >/dev/null 2>&1; then
    node --input-type=commonjs - <<'NODE' || exit 1
const fs = require('fs');
const path = require('path');
const items = JSON.parse(fs.readFileSync(process.env.TAKEOUTFIX_JSON_PATH, 'utf8'));
if (!Array.isArray(items)) throw new Error('Invalid timestamp catalog.');
const root = process.env.TAKEOUTFIX_SCRIPT_DIR;
let synced = 0;
for (const item of items) {
  const { path: name, epoch } = item ?? {};
  if (typeof name !== 'string' || name.includes(String.fromCharCode(92)) || name.includes(':')) continue;
  const parts = name.split('/');
  if (parts.some(part => !part || part === '.' || part === '..') ||
      !Number.isSafeInteger(epoch) || epoch <= 0 || epoch > 253402300799) continue;
  if (process.platform === 'win32' && parts.some(part => part.endsWith('.') || part.endsWith(' '))) continue;
  try {
    let target = root;
    for (const part of parts) {
      target = path.join(target, part);
      if (fs.lstatSync(target).isSymbolicLink()) throw new Error('Linked file or folder');
    }
    const descriptor = fs.openSync(target, fs.constants.O_RDWR | (fs.constants.O_NOFOLLOW ?? 0) | fs.constants.O_NONBLOCK);
    try {
      const info = fs.fstatSync(descriptor);
      if (!info.isFile() || info.nlink !== 1) continue;
      fs.futimesSync(descriptor, info.atimeMs / 1000, epoch);
      synced++;
    } finally {
      fs.closeSync(descriptor);
    }
  } catch {
    continue;
  }
}
console.log('Updated ' + synced + ' files. Skipped ' + (items.length - synced) + '.');
NODE
  else
    echo "Python 3 or Node.js is required. No files were changed."
    exit 1
  fi
else
  echo "Notice: file_timestamps.json not found in $DIR."
fi

echo ""
echo "======================================================================"
echo "Review the result above."
`;
}

export function isWindowsPlatform(): boolean {
  if (typeof window === "undefined" || !window.navigator) return true;
  const p = window.navigator.platform || "";
  const ua = window.navigator.userAgent || "";
  return p.startsWith("Win") || ua.includes("Windows");
}

export function downloadSyncScript(): void {
  const isWin = isWindowsPlatform();
  const content = isWin ? generateSyncBatContent() : generateSyncShContent();
  const mimeType = isWin ? "application/x-bat" : "application/x-sh";
  const filename = isWin ? "sync_windows_dates.bat" : "sync_macos_linux.sh";

  const blob = new Blob([content], { type: mimeType });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  URL.revokeObjectURL(url);
}

// Backwards-compatible alias for existing callers
export const downloadSyncBat = downloadSyncScript;

