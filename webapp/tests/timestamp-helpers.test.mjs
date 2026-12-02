import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { generateSyncBatContent, generateSyncShContent } from '../src/services/restoration/WindowsDateSyncScript.ts';

for (const platform of ['Windows', 'Node fallback']) {
  test(`the ${platform} timestamp helper updates only eligible regular files`, {
    skip: platform === 'Windows' && process.platform !== 'win32',
  }, (t) => {
    const root = mkdtempSync(join(tmpdir(), 'takeoutfix-timestamp-test-'));
    t.after(() => rmSync(root, { recursive: true, force: true }));

    const albumName = 'Album [sample]';
    const filename = 'café.jpg';
    const album = join(root, albumName);
    const media = join(album, filename);
    const untouched = join(album, 'untouched.jpg');
    mkdirSync(album);
    writeFileSync(media, 'photo fixture');
    writeFileSync(untouched, 'unchanged fixture');
    const original = 1500000000;
    const restored = 1609459200;
    for (const entry of [media, untouched, album]) utimesSync(entry, original, original);
    const catalog = join(root, 'file_timestamps.json');
    writeFileSync(catalog, JSON.stringify([
      { path: `${albumName}/${filename}`, epoch: restored },
      { path: albumName, epoch: restored },
      { path: `${albumName}/missing.jpg`, epoch: restored },
      { path: `${albumName}/untouched.jpg`, epoch: 'invalid' },
    ]));

    let result;
    if (platform === 'Windows') {
      writeFileSync(join(root, 'sync_windows_dates.bat'), generateSyncBatContent());
      result = spawnSync('cmd.exe', ['/d', '/c', 'sync_windows_dates.bat <nul'], { cwd: root, encoding: 'utf8', timeout: 15000 });
    } else {
      const input = generateSyncShContent().match(/<<'NODE' \|\| exit 1\n([\s\S]+?)\nNODE\n/)?.[1];
      assert.ok(input);
      result = spawnSync(process.execPath, ['--input-type=commonjs', '-'], {
        cwd: root, input, encoding: 'utf8', timeout: 15000,
        env: { ...process.env, TAKEOUTFIX_SCRIPT_DIR: root, TAKEOUTFIX_JSON_PATH: catalog },
      });
    }

    assert.equal(result.status, 0, result.error?.message ?? result.stderr);
    assert.match(result.stdout, /Updated 1 files\. Skipped 3\./);
    assert.equal(statSync(media).mtimeMs, restored * 1000);
    if (platform === 'Windows') assert.equal(statSync(media).birthtimeMs, restored * 1000);
    assert.equal(statSync(album).mtimeMs, original * 1000);
    assert.equal(statSync(untouched).mtimeMs, original * 1000);
  });
}
