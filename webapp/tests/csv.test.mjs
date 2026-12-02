import { test } from 'node:test'
import assert from 'node:assert/strict'
import { serializeCsv } from '../src/lib/csv.ts'

test('quotes every spreadsheet cell and preserves punctuation', () => {
  assert.equal(serializeCsv([['Name', 'Notes'], ['Doe, Jo', '"Sample" #1\nNext line']]),
    '"Name","Notes"\r\n"Doe, Jo","""Sample"" #1\nNext line"')
})

test('keeps operator-prefixed text literal and decimal amounts numeric', () => {
  assert.equal(serializeCsv([['+ Sample', '  = Sample', '19.99', '－Sample']]),
    `"'+ Sample","'  = Sample","19.99","'－Sample"`)
})
