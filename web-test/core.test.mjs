// Run with: node --test web-test/*.mjs
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { GestureRecorder, openTicket, parseToken, scrollGesture, seal, unseal, wrap } from '../docs/core.js';

const TOKEN = 'AAECAwQFBgcICQoLDA0ODw';

test('finds the token in links and messages', () => {
  const link = `https://example.com/FamilySupport/#${TOKEN}`;
  for (const text of [TOKEN, link, `familysupport://join/${TOKEN}`, `Hilf mir:\n${link}\nDanke!`, ` ${TOKEN}\n`])
    assert.equal(parseToken(text), TOKEN);
  for (const text of [null, '', 'hello world', 'https://example.com/#tooshort', 'https://example.com/#' + 'A'.repeat(32)])
    assert.equal(parseToken(text), null);
});

test('derives the same address as the app', async () => {
  // Same reference value as in TicketTest.kt.
  assert.equal((await openTicket(TOKEN)).hostPeerId, 'fs-6f71a6fb365d658e38ea55fb27291dab');
});

test('opens only messages of the other side', async () => {
  const { key } = await openTicket(TOKEN);
  const packet = await seal(key, { kind: 'Join' }, 'host>supporter');
  assert.deepEqual(await unseal(key, packet), { kind: 'Join' });
  assert.equal(await unseal(key, await seal(key, { kind: 'Join' })), null);
  assert.equal(await unseal((await openTicket('B' + TOKEN.slice(1))).key, packet), null);
  assert.equal(await unseal(key, undefined), null);
  assert.equal(JSON.parse(wrap('fs-1', packet)).payload.metadata.c, packet);
});

test('records gestures until the last finger is lifted', () => {
  const recorder = new GestureRecorder();
  recorder.down(1, 0.1, 0.2, 1000);
  recorder.down(2, 0.5, 0.5, 1010);
  recorder.move(1, 0.1001, 0.2, 1020); // too small a movement
  recorder.move(1, 0.2, 0.2, 1030);
  assert.equal(recorder.up(2, 0.5, 0.5, 1040), null);
  assert.deepEqual(recorder.up(1, 0.2, 0.2, 1050), [[0.1, 0.2, 0, 0.2, 0.2, 30, 0.2, 0.2, 50], [0.5, 0.5, 10, 0.5, 0.5, 40]]);
  assert.equal(recorder.up(1, 0, 0, 1060), null);
});

test('scroll gestures avoid the edges reserved for navigation', () => {
  for (const delta of [-5, 5]) for (const at of [0, 1]) {
    const [[x1, y1, , x2, y2]] = scrollGesture(at, at, delta, delta);
    for (const value of [x1, y1, x2, y2]) assert.ok(value > 0.04 && value < 0.96);
  }
});
