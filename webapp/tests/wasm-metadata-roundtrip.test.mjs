import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { TextWriter, Uint8ArrayReader, Uint8ArrayWriter, ZipReader } from '@zip.js/zip.js';
import { exifDateTags } from '../src/services/restoration/DeepExifRestorer.ts';
import { extractTimestamp } from '../src/services/restoration/TakeoutSidecar.ts';
import { findMatchingJsonNameForZip } from '../src/services/restoration/ZipMetadataMatcher.ts';

test('WebAssembly ExifTool writes and reads metadata without changing the original', async (t) => {
  const originalWindow = globalThis.window;
  const originalDocument = globalThis.document;
  globalThis.window = globalThis;
  globalThis.document = {};
  try {
    const { writeMetadata, parseMetadata } = await import('@uswriting/exiftool');
    const image = await readFile(new URL('../public/favicon-96x96.png', import.meta.url));
    const original = Buffer.from(image);
    const wasm = await readFile(new URL('../public/zeroperl.wasm', import.meta.url));
    const options = { fetch: async () => new Response(wasm), args: ['-m'] };
    const written = await writeMetadata({ name: 'test.png', data: image },
      { Description: 'TakeoutFix verification' }, options);
    assert.equal(written.success, true, written.error);
    assert.deepEqual(image, original);
    const parsed = await parseMetadata({ name: 'test.png', data: new Uint8Array(written.data) },
      { ...options, args: ['-j', '-m'] });
    assert.equal(parsed.success, true, parsed.error);
    assert.match(parsed.data, /TakeoutFix verification/);

    await t.test('the walkthrough ZIP matches the documented capture date and sample image', async () => {
      const archive = await readFile(new URL('../public/samples/takeout-sample.zip', import.meta.url));
      const zip = new ZipReader(new Uint8ArrayReader(archive));
      try {
        const entries = (await zip.getEntries()).filter(entry => !entry.directory);
        const byName = new Map(entries.map(entry => [entry.filename.split('/').at(-1), entry]));
        const matchedPhoto = 'IMG_0427.jpg';
        const unmatchedPhoto = 'IMG_0428.jpg';
        const sidecarName = `${matchedPhoto}.json`;
        assert.equal(entries.length, 3);
        assert.deepEqual([...byName.keys()].sort(), [matchedPhoto, sidecarName, unmatchedPhoto]);
        const sidecars = new Set([sidecarName]);
        assert.equal(findMatchingJsonNameForZip(matchedPhoto, sidecars), sidecarName);
        assert.equal(findMatchingJsonNameForZip(unmatchedPhoto, sidecars), null);

        const sourceImage = await byName.get(matchedPhoto).getData(new Uint8ArrayWriter());
        const unmatchedImage = await byName.get(unmatchedPhoto).getData(new Uint8ArrayWriter());
        const homepageImage = await readFile(new URL('../public/samples/takeout-sample.jpg', import.meta.url));
        assert.deepEqual(Buffer.from(sourceImage), homepageImage);
        const sidecar = await byName.get(sidecarName).getData(new TextWriter());
        const timestamp = extractTimestamp(JSON.parse(sidecar));
        assert.equal(timestamp, 1609459200);

        const captureDate = async (name, data) => {
          const result = await parseMetadata({ name, data }, { ...options, args: ['-j', '-DateTimeOriginal'] });
          assert.equal(result.success, true, result.error);
          return JSON.parse(result.data)[0].DateTimeOriginal;
        };
        assert.equal(await captureDate(matchedPhoto, sourceImage), undefined);
        assert.equal(await captureDate(unmatchedPhoto, unmatchedImage), undefined);
        const tags = exifDateTags(timestamp);
        const restored = await writeMetadata({ name: matchedPhoto, data: sourceImage }, tags, options);
        assert.equal(restored.success, true, restored.error);
        assert.equal(await captureDate(matchedPhoto, new Uint8Array(restored.data)), tags.DateTimeOriginal);
        assert.deepEqual(Buffer.from(sourceImage), homepageImage);
      } finally {
        await zip.close();
      }
    });

    await t.test('the homepage downloads agree with the squirrel comparison', async () => {
      const samples = new URL('../public/samples/', import.meta.url);
      const photo = 'red-squirrel.jpg';
      const sidecarName = `${photo}.supplemental-metadata.json`;
      const archivePhoto = async (filename, folder) => {
        const archive = new ZipReader(new Uint8ArrayReader(await readFile(new URL(filename, samples))));
        try {
          const entries = new Map((await archive.getEntries()).map(entry => [entry.filename, entry]));
          const photoEntry = entries.get(`${folder}/${photo}`);
          const sidecar = entries.get(`${folder}/${sidecarName}`);
          assert.ok(photoEntry && sidecar, 'The photo and sidecar share an archive folder');
          const metadata = JSON.parse(await sidecar.getData(new TextWriter()));
          assert.equal(metadata.title, photo);
          assert.equal(extractTimestamp(metadata), 1686506481);
          return await photoEntry.getData(new Uint8ArrayWriter());
        } finally {
          await archive.close();
        }
      };
      const practice = await archivePhoto('red-squirrel-takeout.zip', 'Takeout/Google Photos/Practice');
      assert.deepEqual(await archivePhoto('split-takeout-001.zip', 'Takeout/Google Photos/Trip samples'), practice);

      const inspect = async (name, data) => {
        const result = await parseMetadata({ name, data }, {
          ...options, args: ['-j', '-DateTimeOriginal', '-Model', '-LensModel', '-GPSLatitude', '-GPSLongitude'],
        });
        assert.equal(result.success, true, result.error);
        const [metadata] = JSON.parse(result.data);
        const { DateTimeOriginal, Model, LensModel, GPSLatitude, GPSLongitude } = metadata;
        assert.equal(GPSLatitude, undefined);
        assert.equal(GPSLongitude, undefined);
        return { DateTimeOriginal, Model, LensModel };
      };

      const before = 'red-squirrel-before.jpg';
      const after = 'red-squirrel-after.jpg';
      assert.deepEqual(await inspect(before, await readFile(new URL(before, samples))), {
        DateTimeOriginal: undefined, Model: undefined, LensModel: undefined,
      });
      const originalTags = await inspect(photo, practice);
      assert.equal(originalTags.DateTimeOriginal, undefined);
      assert.equal(originalTags.Model, 'Canon EOS 5D Mark IV');
      assert.match(originalTags.LensModel, /^150-600mm/);
      assert.deepEqual(await inspect(after, await readFile(new URL(after, samples))), {
        ...originalTags, DateTimeOriginal: '2023:06:11 18:01:21',
      });
    });
  } finally {
    if (originalWindow === undefined) delete globalThis.window;
    else globalThis.window = originalWindow;
    if (originalDocument === undefined) delete globalThis.document;
    else globalThis.document = originalDocument;
  }
});
