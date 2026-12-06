import { test } from 'node:test';
import assert from 'node:assert/strict';
import { keys } from '../db.js';
import { loadProviderKey, listConfiguredProviders, saveProviderKey } from '../ai/key-storage.js';
test('Old vendor keys are neither selected nor decrypted for Bailian', async t => {
  t.mock.method(keys, 'all', async () => [
    {id:'provider:gemini',provider:'gemini'},
    {id:'provider:openai_compatible',provider:'openai_compatible'},
    {id:'provider:bailian',provider:'bailian'},
  ]);
  t.mock.method(keys, 'get', async () => { throw new Error('must not decrypt legacy keys'); });
  assert.deepEqual(await listConfiguredProviders(), ['bailian']);
  assert.equal(await loadProviderKey('gemini'), null);
  assert.equal(await loadProviderKey('openai_compatible'), null);
  await assert.rejects(saveProviderKey('gemini', 'test'), /Only Bailian/);
});
