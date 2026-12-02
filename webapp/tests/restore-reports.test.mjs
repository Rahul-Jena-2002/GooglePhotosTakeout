import { test } from 'node:test';
import assert from 'node:assert/strict';
import { RestoreReportBuffer } from '../src/tool-workspace/useRestoreReports.ts';

test('report snapshots retain every line across batch boundaries', async () => {
  const report = new RestoreReportBuffer();
  const lines = Array.from({ length: 1025 }, (_, i) => `Entry ${i + 1} — café.jpg`);
  for (const line of lines) report.append(line);
  const snapshot = report.toBlob('Header\r\n', 'No entries');
  assert.equal(snapshot.type, 'text/plain');
  assert.equal(await snapshot.text(), `Header\r\n\r\n${lines.join('\r\n')}`);

  report.append('Later entry');
  report.clear();
  report.append('Next run');
  assert.equal(await report.toBlob('', '').text(), 'Next run');
  assert.equal(await snapshot.text(), `Header\r\n\r\n${lines.join('\r\n')}`);
});

test('empty reports preserve the header and fallback text', async () => {
  const report = new RestoreReportBuffer();
  assert.equal(await report.toBlob('', 'No logs recorded.').text(), 'No logs recorded.');
  assert.equal(await report.toBlob('Header\r\n', '').text(), 'Header\r\n');
  assert.equal(await report.toBlob('Header\r\n', 'No issues recorded.').text(), 'Header\r\n\r\nNo issues recorded.');
});
